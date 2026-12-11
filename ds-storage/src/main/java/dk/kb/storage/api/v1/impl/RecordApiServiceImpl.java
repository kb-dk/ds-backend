package dk.kb.storage.api.v1.impl;

import dk.kb.storage.api.v1.RecordApi;
import dk.kb.storage.config.ServiceConfig;
import dk.kb.storage.facade.RecordFacade;
import dk.kb.storage.model.v1.DsRecordDto;
import dk.kb.storage.model.v1.DsRecordMinimalDto;
import dk.kb.storage.model.v1.OriginCountDto;
import dk.kb.storage.model.v1.OriginDto;
import dk.kb.storage.model.v1.RecordsCountDto;
import dk.kb.util.webservice.ImplBase;
import org.apache.cxf.jaxrs.ext.MessageContext;
import org.apache.cxf.interceptor.InInterceptors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.validation.constraints.NotNull;
import javax.ws.rs.core.*;
import javax.ws.rs.ext.Providers;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * ds-storage
 */
@InInterceptors(interceptors = "dk.kb.storage.webservice.KBAuthorizationInterceptor")
public class RecordApiServiceImpl extends ImplBase implements RecordApi {
    private static final Logger log = LoggerFactory.getLogger(RecordApiServiceImpl.class);

    /**
     * How to access the various web contexts. See
     * https://cxf.apache.org/docs/jax-rs-basics.html#JAX-RSBasics-Contextannotations
     */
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

    // Disabled as it is always null? TODO: Investigate when it can be not-null,
    // then re-enable with type
    // @Context
    // private transient ContextResolver contextResolver;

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
    public List<OriginDto> getOriginConfiguration() {
        try {
            log.debug("getOriginConfiguration() called with call details: {}", getCallDetails());

            //TODO MOVE TO FACADE
            List<OriginDto> originList = new ArrayList<>();
            HashMap<String, OriginDto> allowedOrigins = ServiceConfig.getAllowedOrigins();
            for (String originName : allowedOrigins.keySet()) {
                originList.add(allowedOrigins.get(originName));
            }
            return originList;
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public void createOrUpdateRecord(DsRecordDto dsRecordDto) {
        try {
            log.debug("createOrUpdateRecord(Origin='{}', record.id='{}', ...) called with call details: {}",
                      dsRecordDto.getOrigin(), dsRecordDto.getId(), getCallDetails());
            RecordFacade.createOrUpdateRecord(dsRecordDto);
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public RecordsCountDto touchRecord(String recordId) {
        try {
            log.debug("touchRecord(id='{}') called with call details: {}", recordId, getCallDetails());
            return RecordFacade.touchRecord(recordId);
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public DsRecordDto getRecord(String id, Boolean includeLocalTree) {
        try {
            log.debug("getRecord(id='{}') called with call details: {}", id, getCallDetails());
            DsRecordDto record= RecordFacade.getRecord(id,includeLocalTree);
            return record;
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    //@Override Not overwrite. Method removed from openAPI due to cyclic loop
    /*
    public DsRecordDto getRecordTree(String id) {
        try {
            log.debug("getRecordTree(id='{}') called with call details: {}", id, getCallDetails());
            DsRecordDto record= DsStorageFacade.getRecordTree(id);       
            
            return record;
        } catch (Exception e) {
            throw handleException(e);
        }
    }
    */
     
    @Override
    public RecordsCountDto markRecordForDelete(String id) {
        try {
            log.debug("markRecordForDelete(id='{}') called with call details: {}", id, getCallDetails());
            return RecordFacade.markRecordForDelete(id);
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public RecordsCountDto deleteMarkedForDelete(String origin) {
        try {
            log.debug("deleteMarkedForDelete(origin'{}') called with call details: {}",
                      origin, getCallDetails());
            return RecordFacade.deleteMarkedForDelete(origin);
        } catch (Exception e) {
            throw handleException(e);
        }
    }
    
    @Override
    public  List<OriginCountDto> getOriginStatistics() {
        try {
            log.debug("getOriginStatistics() called with call details: {}", getCallDetails());
            return RecordFacade.getOriginStatistics();
        } catch (Exception e) {
            throw handleException(e);
        }
    }

    @Override
    public RecordsCountDto deleteRecordsForOrigin(String origin, Long mTimeFrom, Long mTimeTo) {
        try {
	    log.debug("deleteRecordsForOrigin() called with call details: {}", getCallDetails());
	    return RecordFacade.deleteRecordsForOrigin(origin,mTimeFrom,mTimeTo);
        } catch (Exception e) {
	    throw handleException(e);
        }
    }
    
    @Override
    public void updateKalturaIdForRecord(String referenceId, String kalturaId) {
        try {
            log.debug("updateKalturaId() called with call details: {}", getCallDetails());
            RecordFacade.updateKalturaIdForRecord(referenceId, kalturaId);
        } catch (Exception e) {
            throw handleException(e);
        }
    }
    
    @Override
    public void updateReferenceIdForRecord(String recordId, String referenceId) {
        try {
            log.debug("updateReferenceIdForRecord() called with call details: {}", getCallDetails());
            RecordFacade.updateReferenceIdForRecord(recordId,referenceId);
        } catch (Exception e) {
            throw handleException(e);
        }
    }
             
    @Override
    public List<DsRecordMinimalDto> getMinimalRecordsJson(@NotNull String origin, @NotNull Integer maxRecords, Long mTime, Boolean includeDeleted) {
        log.debug("getMinimalRecordsJson() called with call details: {}", getCallDetails());
        try {
            return RecordFacade.getReferenceIds(origin, mTime, maxRecords, includeDeleted);
        } catch (Exception e) {
            throw handleException(e);
        }
    }
}
