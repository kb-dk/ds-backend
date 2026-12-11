package dk.kb.datahandler.oai;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import dk.kb.datahandler.config.ServiceConfig;
import dk.kb.util.webservice.exception.InternalServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.DOMImplementation;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import dk.kb.datahandler.model.v1.JobDto;
import dk.kb.datahandler.model.v1.OaiTargetDto;
import dk.kb.datahandler.util.XmlUtils;
import dk.kb.util.xml.XMLEscapeSanitiser;

import org.w3c.dom.ls.*;
import org.xml.sax.SAXException;

public class OaiHarvestClient {
    private static final Logger log = LoggerFactory.getLogger(OaiHarvestClient.class);
    // Shared so the parallel GetRecord calls reuse connections instead of creating a client per record
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    // Without a timeout a request the server never answers blocks its thread, and with it the job, forever.
    // Generous because a ListRecords page from Preservica can take minutes to produce.
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(10);

    private OaiTargetDto oaiTarget = null;
    private boolean completed=false;
    private String resumptionToken=null;
    private String from;

    public OaiHarvestClient(OaiTargetDto oaiTarget, String from) {
        this.oaiTarget=oaiTarget;
        this.from=from;
    }

    /**
     * Fetch the next ListRecords page, continuing from the last resumption token.
     *
     * @return the records of the page. Empty when the harvest is complete, or marked as error if the OAI server
     *         returned an error.
     * @throws IOException              if the request fails.
     * @throws InternalServiceException if the response is not valid XML, the retries run out, or the thread is
     *                                  interrupted.
     */
    public OaiResponse next() throws IOException {
        OaiResponse oaiResponse = new OaiResponse();

        String baseURL=oaiTarget.getUrl();
        String uri= baseURL+"?verb=ListRecords";

        if (completed) {            
            //The caller should know not to ask for more since last batch had 0 entries.
            log.info("No more records to load for oai target:"+oaiTarget.getName());
            return new OaiResponse();
        }

        String set= oaiTarget.getSet();
        String metadataPrefix= oaiTarget.getMetadataprefix();

        uri=addQueryParamsToUri(uri, set, resumptionToken,metadataPrefix,from);
        log.info("calling uri:"+uri);
        //log.info("resumption token at:"+resumptionToken);
        String xmlResponse = null;
        try {
            xmlResponse = getHttpResponse(uri, oaiTarget.getUsername(), oaiTarget.getPassword());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InternalServiceException(e);
        }

        Document document = sanitizeXml(xmlResponse,uri);

        String errorMessage = getErrorMessage(document);
         if (errorMessage != null && errorMessage.trim().length() >1) {                       
            log.info("Error message from OAI server when harvesting set:"+set +" message:"+errorMessage);
            oaiResponse.setError(true);
            return oaiResponse;// will have no records
         }

        //More records or completed.
        String  resumptionToken=  getResumptionToken(document);
        oaiResponse.setTotalRecords(getResumptionTotalSize(document));        

        if (resumptionToken != null && !resumptionToken.isEmpty()) {
            this.resumptionToken = resumptionToken;  
            log.debug("next resumption token:"+resumptionToken);
            oaiResponse.setResumptionToken(resumptionToken);
        }
        else {
            this.resumptionToken=null;
            completed=true;
            log.info("No more records to load for set="+set);   
        }

        ArrayList<OaiRecord> records=extractRecordsFromXml(document);

        oaiResponse.setRecords(records);
        return oaiResponse;
    }

    /**
     * Will construct the uri for next http request. Resumption token will be set if not null.
     * Also special coding since  Cumulus/Cups API is not OAI-PMH compliant. 
     */
    private String addQueryParamsToUri(String uri, String set, String resumptionToken, String metadataPrefix, String from) {
        //For unknown reason cumulus/cups oai API failes if metaData+set parameter is repeated with resumptionToken! (bug)
        if (resumptionToken==null && set != null) { //COPS fails if set is still used with resumptiontoken
            uri += "&set="+set;                        
        }
        else {
            if (resumptionToken != null) {             
                uri +="&resumptionToken="+resumptionToken;
            }
        }      
        if (from != null && resumptionToken == null) {
            uri += "&from="+from;            
        }     
        
        if (metadataPrefix != null && resumptionToken == null) {
            uri +="&metadataPrefix="+metadataPrefix;            
        }
        return uri;
    }

    /**
     * Get the records from a ListRecords response.
     *
     * @param document the parsed ListRecords response.
     * @return the records, in document order.
     */
    public ArrayList<OaiRecord> extractRecordsFromXml( Document document ) {
        return extractRecordsFromXml(document, "ListRecords");
    }

    /**
     * Fetch a single record with GetRecord. Holds no harvest state, so it can be called from several threads at once.
     *
     * @param identifier OAI identifier, for Preservica {@code oai:io:<uuid>}.
     * @return the record, or null if the OAI server does not know the identifier.
     * @throws IOException              if the request fails.
     * @throws InternalServiceException if the response is not valid XML or holds another OAI error, the retries run
     *                                  out, or the thread is interrupted.
     */
    public OaiRecord getRecord(String identifier) throws IOException {
        String uri = oaiTarget.getUrl() + "?verb=GetRecord&metadataPrefix=" + oaiTarget.getMetadataprefix() +
                     "&identifier=" + identifier;
        try {
            return parseGetRecord(getHttpResponse(uri, oaiTarget.getUsername(), oaiTarget.getPassword()), uri);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InternalServiceException("Interrupted during OAI GetRecord: " + uri, e);
        }
    }

    /**
     * Parse a GetRecord response.
     *
     * @param xmlResponse the GetRecord response.
     * @param uri         the request URI, for error messages.
     * @return the record, or null if the response is the OAI error {@code idDoesNotExist}.
     * @throws InternalServiceException if the response is not valid XML or holds another OAI error.
     */
    public OaiRecord parseGetRecord(String xmlResponse, String uri) {
        Document document = sanitizeXml(xmlResponse, uri);
        String errorCode = getErrorCode(document);
        if ("idDoesNotExist".equals(errorCode)) {
            return null;
        }
        if (errorCode != null) {
            throw new InternalServiceException("OAI GetRecord failed with error '" + errorCode + "': " +
                                               getErrorMessage(document) + " for " + uri);
        }
        return extractRecordsFromXml(document, "GetRecord").get(0);
    }

    /**
     * Get the records below the element of an OAI verb.
     *
     * @param document the parsed OAI response.
     * @param verb     the response element holding the records: {@code ListRecords} or {@code GetRecord}.
     * @return the records, in document order.
     */
    private ArrayList<OaiRecord> extractRecordsFromXml(Document document, String verb) {
        NodeList nList = document.getElementsByTagName(verb); //This is the OAI tag, not part of preservica data.
        Element recordsElement = (Element) nList.item(0); //always one.
        List<Element> elementList = new ArrayList<Element>();
        elementList.add(recordsElement);

        List<Element> recordList = XmlUtils.getDirectChildrenByTag(elementList, "record");

        ArrayList<OaiRecord> records= new ArrayList<OaiRecord>();
        for (int i =0; i<recordList.size(); i++) {
            OaiRecord oaiRecord = new OaiRecord();
            records.add(oaiRecord);
            Element record =  (Element)recordList.get(i);
            String identifier =  record.getElementsByTagName("identifier").item(0).getTextContent();                        
            String datestamp =  record.getElementsByTagName("datestamp").item(0).getTextContent();
            String headerStatus = getHeaderStatus(record);            

            oaiRecord.setId(identifier);
            oaiRecord.setDateStamp(datestamp);

            if ("deleted".equals(headerStatus)) {
                oaiRecord.setDeleted(true);
            }
            else {// Get raw XML within the record tag                                    
                Element metadataElement=  (Element) record.getElementsByTagName("metadata").item(0);                            
                String metadataXml = serializeXmlElementToStringUTF8(document, metadataElement);            
                metadataXml = removeMetadataTag(metadataXml.trim());           
                //System.out.println("meta:"+metadataXml);
                oaiRecord.setMetadata(metadataXml);
            }
        }
        return records;
    }

    /**
     * Will return the error message if response contains an error
     * Return null if no error message
     */
    private String getErrorMessage(Document document) {        
        try {
            String error = document.getElementsByTagName("error").item(0).getTextContent();                               
            return error;
        }
        catch(Exception e) {
            //Ignore, no error tag was found            
        }
       return null;        
    }

    /**
     * Get the code of the first OAI error in a response.
     *
     * @param document the parsed OAI response.
     * @return the error code, e.g. {@code idDoesNotExist}, or null if the response has no error.
     */
    private String getErrorCode(Document document) {
        NodeList errors = document.getElementsByTagName("error");
        return errors.getLength() == 0 ? null : ((Element) errors.item(0)).getAttribute("code");
    }

    /**
     * If the OAI does not return valid XML, then we can not parse it.
     * All records in this document is lost and also those after because we have no resumption token
     * Important to remove invalid XML encodings since they will be present in metadata.
     * If they are not replaced, the DOM parse will fail completely to read anything.
     */
    public static Document sanitizeXml(String xmlResponse, String uri) { //uri only for log

        //System.out.println(response);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();

        XMLEscapeSanitiser sanitiser = new XMLEscapeSanitiser(""); //Do not replace with anything
        String responseSanitized  =  sanitiser.apply(xmlResponse);
        Document document = null;

        try {
            DocumentBuilder builder = factory.newDocumentBuilder();
            document = builder.parse(new InputSource(new StringReader(responseSanitized)));
            document.getDocumentElement().normalize();
        } catch (IOException | SAXException | ParserConfigurationException e) {
            log.error("Invalid XML from OAI harvest from this URI: '{}'", uri, e);
            //throw new IOException()
            throw new InternalServiceException("Invalid XML from OAI harvest from this URI: '{}'", uri, e);
        }

        return document;
    }

    /**
     * GET with basic authentication, which Preservica 7 wants in every call. A non-200 response, an I/O error or a
     * timeout is retried {@code oaiSettings.retryTimes} times, {@code oaiSettings.retrySeconds} apart.
     *
     * @param uri      the full request URI.
     * @param user     the user for basic authentication.
     * @param password the password for basic authentication.
     * @return the response body.
     * @throws IOException              if the request fails.
     * @throws InterruptedException     if the thread is interrupted; it is not retried.
     * @throws InternalServiceException if the retries run out.
     */
    protected static String getHttpResponse(String uri, String user, String password) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()                          
                .uri(URI.create(uri))
                .header("User-Agent", "Java 11 HttpClient Bot")
                .header("Authorization", getBasicAuthenticationHeader(user, password))
                .timeout(REQUEST_TIMEOUT)
                .build();

        HttpResponse<String> response = null;
        int attempt = 0;
        int maxRetries = ServiceConfig.getOaiRetryTimes();
        int sleepSeconds = ServiceConfig.getOaiRetrySeconds();
        while (attempt < maxRetries){
            try {
                response = HTTP.send(request, BodyHandlers.ofString());

                //log.debug("http header:"+response.headers());
                //log.debug("http body:"+response.body());if

                if (200 != response.statusCode()) {
                    log.error("Response code was not 200, it was '{}' instead.", response.statusCode());
                    throw new IOException("Response code was not 200");
                }

                return response.body();
            } catch (IOException e) {
                // HttpTimeoutException is an IOException, so a timed out request is retried as well.
                // InterruptedException is not caught: it means the job was cancelled, so no further calls are made.
                attempt ++;
                log.error("An error occurred when sending OAI-PMH request: '{}'. Retrying '{}' times, this was the '{}' time an error occurred. Sleeps for 30 seconds before " +
                                "retrying. The exception thrown was: '{}'",
                        request.toString(), maxRetries, attempt, e.getMessage());
                Thread.sleep(sleepSeconds * 1000L);
            }
        }

        if (attempt == maxRetries){
            log.error("Gave up harvesting records after three tries, from the following OAI-PMH request: '{}'. See exception thrown in earlier log message.", request);
            throw new InternalServiceException("Failed to harvest records after three tries, from the following OAI-PMH request: '" + request + "'.");
        }

        if (200 != response.statusCode()) {
            log.error("Not status code 200:" + response.statusCode());
        }

        return response.body();
    }

    //Dirty string hacking. But can not find a way to do this with the DOM parser       
    protected static String removeMetadataTag(String xml) {   
        xml = xml.replaceFirst("<metadata>", "");       
        xml = xml.substring(0,xml.length()-11); //End of string always </metadata>
        return xml;       
    }

    /**
     * Get the raw XML text from a node. Also make sure encoding is UTF-8.
     */
    private String serializeXmlElementToStringUTF8(Document document , Element element) { 
        DOMImplementation impl = document.getImplementation();
        DOMImplementationLS implLS = (DOMImplementationLS) impl.getFeature("LS", "3.0");
        LSSerializer lsSerializer = implLS.createLSSerializer();
        // lsSerializer.getDomConfig().setParameter("format-pretty-print", true); //         
        LSOutput lsOutput = implLS.createLSOutput();
        lsOutput.setEncoding("UTF-8");  //The reason we do all this stuff.
        Writer stringWriter = new StringWriter();
        lsOutput.setCharacterStream(stringWriter);
        lsSerializer.write(element, lsOutput);
        String xml_utf8= stringWriter.toString();
        
        xml_utf8=nameFixPvica(xml_utf8);                        
        return xml_utf8;
    }

    /**
     * Replaces malformed namespaces with correctly defined namespaces.
     * Records with the preservica namespace XIP are delivered without the namespace correctly defined.
     * The OAI-PMH resultset contains the namespace at the top of the set and is then inherited by records.
     * @param xml_utf8  XML file containing a single XIP record,
     *                  which is either a xip:Manifestation or xip:DeliverableUnit.
     * @return          the xip XML record, with the namespace updated.
     */
    public static String nameFixPvica(String xml_utf8) {
        xml_utf8=xml_utf8.replaceFirst("<xip:(DeliverableUnit|Manifestation|Collection)","<xip:$1 xmlns:xip=\"http://www.tessella.com/XIP/v4\"");
        xml_utf8=xml_utf8.replaceFirst("xmlns:PBCoreDescriptionDocument=\"http://www.pbcore.org/PBCore/PBCoreNamespace.html\" xsi:schemaLocation=\"http://www.pbcore.org/PBCore/PBCoreNamespace.html\">",  "xmlns:PBCoreDescriptionDocument=\"http://www.pbcore.org/PBCore/PBCoreNamespace.html\" xsi:schemaLocation=\"http://www.pbcore.org/PBCore/PBCoreNamespace.html\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">");
                                        
        return xml_utf8;
    }
    
    private String getHeaderStatus(Element record) {
        try {
            Element header =  (Element) record.getElementsByTagName("header").item(0);
            String status = header.getAttribute("status");
            return status;           
        }
        catch(Exception e)
        {
            return null;
        }        
    }

    private static final String getBasicAuthenticationHeader(String username, String password) {    	
    	String valueToEncode = username + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(valueToEncode.getBytes(StandardCharsets.UTF_8));
    }

    private String getResumptionToken( Document document) {
        try {
            String  resumptionToken=  document.getElementsByTagName("resumptionToken").item(0).getTextContent();
            return resumptionToken;                    
        }
        catch(NullPointerException e) { //no more records
            return null;
        }
    }

    /**
     * Not required by OAI standard. Cumulus returns it. Pvica does not
     */
    private String getResumptionTotalSize( Document document) {
        try {
            String totalListSize =  document.getElementsByTagName("resumptionToken").item(0).getAttributes().getNamedItem("completeListSize").getNodeValue();
            return totalListSize;                    
        }
        catch(NullPointerException e) { //no more records
            return "?";                    
        }
    }
}
