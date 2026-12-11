package dk.kb.present.util;

import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dk.kb.present.model.v1.FormatDto;
import dk.kb.present.model.v1.OriginDto;
import dk.kb.util.webservice.Service2ServiceRequest;
import dk.kb.util.webservice.exception.InternalServiceException;
import dk.kb.util.webservice.exception.ServiceException;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.*;
import java.nio.channels.InterruptedByTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import org.apache.hc.core5.net.URIBuilder;

/**
 * Client for the service. Intended for use by other projects that calls this service.
 * See the {@code README.md} for details on usage.
 * This class is not used internally.
 * The client is Thread safe and handles parallel requests independently.
 * It is recommended to persist the client and to re-use it between calls.
 */
public class DsPresentClient {
    private static final Logger log = LoggerFactory.getLogger(DsPresentClient.class);
    private final static String CLIENT_URL_EXCEPTION="The client url was not constructed correct";
    private final String serviceURI;
    
    /**
     * Creates a client for the remote ds-present service.
     *
     * @param serviceURI the URI for the service, e.g. {@code https://example.com/ds-present/v1}.
     */
    @SuppressWarnings("JavadocLinkAsPlainText")
    public DsPresentClient(String serviceURI) {
        this.serviceURI = serviceURI;
        log.info("Created OpenAPI client for '{}'", serviceURI);
    }

    /**
     * Retrieve a formal description of a single origin.
     * 
     * @param id The ID of the origin (required)
     * @return OriginDto
     * @throws ServiceException if fails to make API call
     */
    public OriginDto getOrigin(String id) throws ServiceException {        
        try {
            URI uri = new URIBuilder(serviceURI)
                     .appendPathSegments("origin",id)                                                                                   
                     .build();            
            return Service2ServiceRequest.httpCallWithOAuthToken(uri,"GET", new OriginDto(),null);              
        }
        catch (URISyntaxException e) {
            log.error("Invalid url:"+e.getMessage());
            throw new InternalServiceException(CLIENT_URL_EXCEPTION);               
         }          
    }

    /**
    * Retrieve a formal description of all available origins.
    * 
    * @return List&lt;OriginDto&gt;
    * @throws ServiceException if fails to make API call
    */
    public List<OriginDto> getOrigins() throws ServiceException {
        try {
            URI uri = new URIBuilder(serviceURI)
                    .appendPathSegments("origins")                                                                                   
                    .build();            
            return Service2ServiceRequest.httpCallWithOAuthToken(uri,"GET", new ArrayList<OriginDto>(),null);              
        }
        catch (URISyntaxException e) {
            log.error("Invalid url:"+e.getMessage());
            throw new InternalServiceException(CLIENT_URL_EXCEPTION);               
        }
    }
    
    /**
     * Retrieve metadata for the record with the given ID and in the given format.
     * 
     * @param id The ID of the record (required)
     * @param format The delivery format for the record: * JSON-LD: [Linked Data in JSON](https://json-ld.org/) (default) * MODS: [Metadata Object Description Schema](http://www.loc.gov/standards/mods/) * SolrJSON: [Solr JSON Formatted Index Updates](https://solr.apache.org/guide/8_8/uploading-data-with-index-handlers.html#json-formatted-index-updates) * raw: Metadata unchanged from the source.  (optional, default to JSON-LD)
     * @return String
     * @throws ServiceException if fails to make API call
     */
    public String getRecord(String id, FormatDto format) throws ServiceException {
        try {
        URI uri = new URIBuilder(serviceURI)
                .appendPathSegments("record",id)                                                                                   
                .addParameter("format",""+format.toString())
                .build();           
        return Service2ServiceRequest.httpCallWithOAuthToken(uri,"GET", new String(),null);       
        }
        catch (URISyntaxException e) {
            log.error("Invalid url:"+e.getMessage());
            throw new InternalServiceException(CLIENT_URL_EXCEPTION);               
         }          
    }

    /**
     * Calls the transformsolrschema in ds-present to convert the schema.
     *
     * @param rawSchema the schema to convert.
     * @param format the format which it gets converted to.
     * @return the transformed solr schema in the specified format.
     */
    public String transformSolrSchema(String rawSchema, String format) {
       // TODO: move this to Service2ServiceRequest in kb-util ?
        URI uri;
        try {
            uri = new URIBuilder(serviceURI + "/transformsolrschema")
                    .addParameter("format",format)
                    .build();
            Map<String, String> requestHeaders = Map.of("content-type", "application/xml");
            String token = Service2ServiceRequest.getOAuth2Token();
            if (token != null) {
                requestHeaders.put("Authorization", "Bearer " + token);
            }
            HttpURLConnection con = (HttpURLConnection)uri.toURL().openConnection();
            con.setRequestMethod("POST");
            requestHeaders.forEach(con::setRequestProperty);
            con.setDoOutput(true);
            try (OutputStream os = con.getOutputStream()) {
                byte[] input = rawSchema.getBytes("utf-8");
                os.write(input, 0, input.length);
            }
            int status = con.getResponseCode();
            if (status >= 200 && status <= 299) {
                return IOUtils.toString(con.getInputStream(), StandardCharsets.UTF_8);
            } else {
                throw new InternalServiceException("transformation of schema failed. Got http status "+status);
            }
        } catch (URISyntaxException e) {
            log.error("Invalid url:"+e.getMessage());
            throw new InternalServiceException("Invalid url:"+e.getMessage(),e);
        } catch (IOException e) {
            log.error("Unable to connect to '{}': {}", serviceURI, e.getMessage());
            throw new InternalServiceException("Unable to connecot to service "+serviceURI,e);
        }
    }
}
