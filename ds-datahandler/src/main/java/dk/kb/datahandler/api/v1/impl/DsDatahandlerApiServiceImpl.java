package dk.kb.datahandler.api.v1.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import dk.kb.datahandler.api.v1.DsDatahandlerApi;
import dk.kb.datahandler.config.ServiceConfig;
import dk.kb.datahandler.facade.DsDatahandlerFacade;
import dk.kb.datahandler.model.v1.IndexTypeDto;
import dk.kb.datahandler.model.v1.RecordsCountDto;
import dk.kb.datahandler.model.v1.SearchIngestTypeDto;
import dk.kb.datahandler.model.v1.OaiTargetDto;
import dk.kb.datahandler.webservice.KBAuthorizationInterceptor;
import dk.kb.util.webservice.ImplBase;
import dk.kb.util.webservice.exception.InvalidArgumentServiceException;

import org.apache.cxf.interceptor.InInterceptors;
import org.apache.cxf.jaxrs.ext.MessageContext;
import org.apache.cxf.jaxrs.ext.multipart.Attachment;
import org.apache.cxf.jaxrs.utils.JAXRSUtils;
import org.apache.cxf.message.Message;
import org.keycloak.representations.AccessToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.validation.constraints.NotNull;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.HttpHeaders;
import javax.ws.rs.core.Request;
import javax.ws.rs.core.SecurityContext;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.Providers;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * ds-datahandler
 * ds-datahandler by the Royal Danish Library
 */
@InInterceptors(interceptors = "dk.kb.datahandler.webservice.KBAuthorizationInterceptor")
public class DsDatahandlerApiServiceImpl extends ImplBase implements DsDatahandlerApi {
    private static final Logger log = LoggerFactory.getLogger(DsDatahandlerApiServiceImpl.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    // How to access the various web contexts. See https://cxf.apache.org/docs/jax-rs-basics.html#JAX-RSBasics-Contextannotations
    @Context
    private transient UriInfo uriInfo;

    @Context
    private transient SecurityContext securityContext;

    @Context
    private transient HttpHeaders httpHeaders;

    @Context
    private transient Providers providers;

    @Context
    private transient Request request;

    // Disabled as it is always null? TODO: Investigate when it can be not-null, then re-enable with type
    //@Context
    //private transient ContextResolver contextResolver;

    @Context
    private transient HttpServletRequest httpServletRequest;

    @Context
    private transient HttpServletResponse httpServletResponse;

    @Context
    private transient ServletContext servletContext;

    @Context
    private transient ServletConfig servletConfig;

    @Context
    private transient MessageContext messageContext;

    @Override
    public Integer oaiIngestFull(String oaiTarget) {
        log.debug("oaiIngestFull(oaiTarget='{}') called with call details: {}", oaiTarget, getCallDetails());
        try {
            int numberIngested = DsDatahandlerFacade.oaiIngestFull(oaiTarget);
            return numberIngested;
        } catch (Exception e){
            throw handleException(e);
        }
    }
    
    /**
     * @return a copy of the target with passwords masked. The configured target is used for harvesting and is not changed.
     */
    public static OaiTargetDto withMaskedPasswords(OaiTargetDto target) {
        OaiTargetDto copy = JSON.convertValue(target, OaiTargetDto.class);
        copy.setPassword(mask(copy.getPassword()));
        if (copy.getPreservicaSearch() != null) {
            copy.getPreservicaSearch().setPassword(mask(copy.getPreservicaSearch().getPassword()));
        }
        return copy;
    }

    private static String mask(String password) {
        return password == null || password.isEmpty() ? password : "********";
    }

    @Override
    public Integer preservicaIngestFull(String oaiTarget, SearchIngestTypeDto type) {
        log.debug("preservicaIngestFull(oaiTarget='{}', type='{}') called with call details: {}",
                  oaiTarget, type, getCallDetails());
        try {
            if (type == null) {
                throw new InvalidArgumentServiceException("type must be 'full' or 'resume'");
            }
            return switch (type) {
                case FULL -> DsDatahandlerFacade.preservicaIngestFull(oaiTarget);
                case RESUME -> DsDatahandlerFacade.preservicaIngestResume(oaiTarget);
            };
        } catch (Exception e){
            throw handleException(e);
        }
    }

    @Override
    public Integer oaiIngestDelta(String oaiTarget) {
        log.debug("oaiIngestDelta(oaiTarget='{}') called with call details: {}", oaiTarget, getCallDetails());
        try {
            int numberIngested = DsDatahandlerFacade.oaiIngestDelta(oaiTarget);
            return numberIngested;
        } catch (Exception e){
            throw handleException(e);
        }
    }

    @Override
    public List<OaiTargetDto> getOaiTargetsConfiguration() {
        try {            
            log.debug("getOaiTargetsConfiguration() called with call details: {}", getCallDetails());
            //return as list. Internal they are saved in HashMap since they are retrieved by name when harvesting.
            List<OaiTargetDto> targets = new ArrayList<OaiTargetDto>();
            HashMap<String, OaiTargetDto> oaiTargets = ServiceConfig.getOaiTargets();            
            for (String target : oaiTargets.keySet()) {
                targets.add(withMaskedPasswords(oaiTargets.get(target)));
            }
            return targets;
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public ArrayList<String> importFromZip(String origin, Attachment fileNameDetail) {
        log.debug("importFromZip(origin='{}', ...) called with call details: {}", origin, getCallDetails());
        try {
            InputStream is = fileNameDetail.getDataHandler().getInputStream();
            return DsDatahandlerFacade.ingestFromZipfile(origin,is);
        }  catch (Exception e){
            throw handleException(e);
        }
    }

    @Override
    public String indexSolr(@NotNull String origin, IndexTypeDto typeDto) {
        log.debug("indexSolr(origin='{}', ...) called with call details: {}", origin, getCallDetails());
        try {
            switch (typeDto){
                case FULL:                                      
                    return DsDatahandlerFacade.indexSolrFull(origin);
                case DELTA:
                    return DsDatahandlerFacade.indexSolrDelta(origin);
                default:
                    log.error("No indexing type has been selected. Indexing cannot continue without knowing which records to index.");
                    return "No indexing type has been selected. Indexing cannot continue without knowing which records to index.";
            }
        }  catch (Exception e){
            throw handleException(e);
        }
    }

    @Override
    public void kalturaDeltaUpload() {    
        try {
           DsDatahandlerFacade.kalturaDeltaUpload();
        }
        catch(Exception e) {
            throw handleException(e);
        }                       
    }

    @Override
    public void transcriptionsLoad() {
        try {
            DsDatahandlerFacade.transcriptionsLoad();
         }
         catch(Exception e) {
             throw handleException(e);
         }                       
     }

    /**
     * Returns new rows from remote p3rerun database in clusters table, then calls ds-storage via DsStorageClient
     * that save the rows in our rerun_clusters table, update mtime in ds_records table and return number of rows
     * inserted or updated in rerun_clusters table in a RecordsCountDto object.
     *
     * @return RecordsCountDto number of rows inserted or updated
     */
    @Override
    public RecordsCountDto updateRerunClusters() {
        try {
            log.info("Starting updating reruns");
            return DsDatahandlerFacade.getRerunClusters();
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    /**
     * Returns new rows from remote p3summaries database in summaries table, then calls ds-storage via
     * DsStorageClient that save the rows in our summaries table, update mtime in ds_records table and
     * return number of rows inserted or updated in summaries table in a RecordsCountDto object.
     */
    @Override
    public RecordsCountDto updateSummaries() {
        try {
            log.info("Starting updating summaries");
            return DsDatahandlerFacade.getSummaries();
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public void buildSuggest() {
        DsDatahandlerFacade.buildSuggest();
    }

    /**
     * Gets the name of the current user from the OAuth token.
     * @return
     */
    public static String getCurrentUsername() {
        final String UNKNOWN = "Unknown";

        Message message = JAXRSUtils.getCurrentMessage();
        if (message == null) {
            return UNKNOWN;
        }
        AccessToken token = (AccessToken) message.get(KBAuthorizationInterceptor.ACCESS_TOKEN);
        if (token != null && token.getName() != null) {
            return token.getName();
        }
        return UNKNOWN;
    }
}
