package dk.kb.datahandler.facade;

import dk.kb.datahandler.storage.SummaryStorage;
import dk.kb.storage.model.v1.CreatedDto;
import dk.kb.storage.model.v1.RerunClusterRequestDto;
import dk.kb.util.webservice.exception.NotFoundServiceException;

import dk.kb.storage.model.v1.SummaryRequestDto;
import dk.kb.util.webservice.exception.NotFoundServiceException;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.kaltura.client.types.APIException;
import dk.kb.datahandler.model.v1.*;
import dk.kb.datahandler.oai.OaiResponseFilterDrArchive;
import dk.kb.datahandler.oai.OaiResponseFilterPreservicaSeven;
import dk.kb.datahandler.solr.SolrIndexResponse;
import dk.kb.datahandler.storage.BaseModuleStorage;
import dk.kb.datahandler.storage.JobStorage;
import dk.kb.datahandler.storage.RerunClusterStorage;
import dk.kb.datahandler.transcriptions.TranscriptionJob;

import org.apache.commons.io.IOUtils;
import org.apache.solr.client.solrj.SolrServerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

import dk.kb.datahandler.api.v1.impl.DsDatahandlerApiServiceImpl;
import dk.kb.datahandler.config.ServiceConfig;

import dk.kb.datahandler.oai.OaiHarvestClient;
import dk.kb.datahandler.oai.OaiIdIngester;
import dk.kb.datahandler.preservica.PreservicaApiClient;
import dk.kb.datahandler.preservica.PreservicaSearchPager;
import dk.kb.datahandler.kaltura.KalturaDeltaUploadJob;
import dk.kb.datahandler.oai.OaiRecord;
import dk.kb.datahandler.oai.OaiResponse;
import dk.kb.datahandler.oai.OaiResponseFilter;
import dk.kb.datahandler.util.FullIngestProgress;
import dk.kb.datahandler.util.HarvestTimeUtil;
import dk.kb.datahandler.util.SolrUtils;
import dk.kb.kaltura.client.DsKalturaClient;
import dk.kb.storage.model.v1.DsRecordDto;
import dk.kb.storage.util.DsStorageClient;
import dk.kb.util.webservice.exception.InternalServiceException;
import dk.kb.util.webservice.exception.InvalidArgumentServiceException;
import dk.kb.util.webservice.exception.ServiceException;

public class DsDatahandlerFacade {
    private static final Logger log = LoggerFactory.getLogger(DsDatahandlerFacade.class);
    // How far the Preservica search index may lag behind changes; see HarvestTimeUtil.lowerDatestampAfterFullIngest
    private static final Duration SEARCH_INDEX_LAG_MARGIN = Duration.ofHours(1);

    private static DsStorageClient storageClient;

    /**
     * Ingest records directly into ds-storage from a zip-file containing multiple files that each is a xml-file with a single record
     *  
     * @param  origin The origin for collection documents. The origin must be defined in ds-storage. 
     * @param is InputStream. Must be a zip-file containing single files that each is an XML record.
     * @return List of strings containing the records that failed parsing.
     * @throws ServiceException
     */
    public static ArrayList<String> ingestFromZipfile(String origin, InputStream is) throws ServiceException {
        ZipInputStream zis = new ZipInputStream(new BufferedInputStream(is));

        DsStorageClient dsAPI = getDsStorageApiClient();
        ArrayList<String> errorRecords= new ArrayList<>();

        ZipEntry entry;
        String fileName = "";

        try {
            while ((entry = zis.getNextEntry()) != null) {
                fileName = entry.getName();

                String recordString = IOUtils.toString(zis, StandardCharsets.UTF_8);
                Document record = OaiHarvestClient.sanitizeXml(recordString, null);

                //There are several 'mods:identifier' identifier tags, but the first always contains the URI.
                Node item = record.getElementsByTagName("mods:identifier").item(0);
                String identifier = item.getTextContent();

                //Example: urn:uuid:096c9090-717f-11e0-82d7-002185371280
                identifier = identifier.replaceFirst("urn:uuid:", ""); // Clear this first part from the ID

                String recordId = origin + ":" + identifier;
                log.info("Ingesting record filename from zip: '{}' and id: '{}'", fileName, recordId);
                DsRecordDto dsRecord = new DsRecordDto();
                dsRecord.setId(recordId);
                dsRecord.setOrigin(origin);
                dsRecord.setData(recordString);
                dsAPI.recordPost(dsRecord);
            }
        } catch (IOException e) {
            errorRecords.add(fileName);
            String msg = "Error parsing xml record for file: " + fileName;
            log.error(msg, e);
            throw new InvalidArgumentServiceException(msg);
        } catch (ServiceException e){
            errorRecords.add(fileName);
            log.error("Error posting record with filename: '{}' to DsStorage.", fileName, e);
            throw e; 
        }

        IOUtils.closeQuietly(zis);        
        return errorRecords;         
    }

    /**  
     *  Will start an index flow of records from ds-storage into solr.
     *  1) Call ds-present that will extract records from ds-storage and xslt transform them into solr-add documents json.
     *  2) Send the input stream with json documents directly to solr, so it is not kept in memory.
     *  
     * @param origin Origin must be defined on the ds-present server.
     * @exception InternalServiceException Will throw exception is the dsPresentCollectionName is not known, or if server communication fails.
     */    
    public static String indexSolrFull(String origin) throws InternalServiceException {
        SolrIndexResponse solrIndexResponse;
        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        JobDto jobDto = startJob(TypeDto.FULL, CategoryDto.SOLR_INDEX, origin, null, user);

        try {
            solrIndexResponse = SolrUtils.indexOrigin(origin, 0L);

            updateJob(jobDto, JobStatusDto.COMPLETED, null, OffsetDateTime.now(ZoneOffset.UTC), solrIndexResponse.getAllDocumentsIndexed().intValue(), null);
        } catch(Exception e) {
            updateJob(jobDto, JobStatusDto.FAILED, e.getMessage(), OffsetDateTime.now(ZoneOffset.UTC), null, null);

            throw e;
        }

        return SolrUtils.solrIndexObjectAsJSON(solrIndexResponse);
    }

    /**
     * Indexes ds-storage records that haven't been indexed in solr through the following workflow:
     * Get latest  ds-storage modification time for records in existing solr index.
     * Then fetch newer records from ds-storage, transform to solr documents in ds-present and index into solr.
     * @param origin to index records from.
     * @throws InternalServiceException
     * @throws SolrServerException
     * @throws IOException
     */
    public static String indexSolrDelta(String origin) throws InternalServiceException, SolrServerException, IOException {
        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        Long lastStorageModifiedTime = SolrUtils.getLatestMTimeForOrigin(origin);
        SolrIndexResponse solrIndexResponse;

        // lastStorageModifiedTime is in microseconds
        OffsetDateTime offsetDateTimeLastStorageModifiedTime = OffsetDateTime.ofInstant(Instant.EPOCH.plus(lastStorageModifiedTime, ChronoUnit.MICROS), ZoneOffset.UTC);

        JobDto jobDto = startJob(TypeDto.DELTA, CategoryDto.SOLR_INDEX, origin, offsetDateTimeLastStorageModifiedTime, user);

        try {
            solrIndexResponse = SolrUtils.indexOrigin(origin, lastStorageModifiedTime);

            updateJob(jobDto, JobStatusDto.COMPLETED, null, OffsetDateTime.now(ZoneOffset.UTC), solrIndexResponse.getAllDocumentsIndexed().intValue(), null);
        } catch (Exception e) {
            updateJob(jobDto, JobStatusDto.FAILED, e.getMessage(), OffsetDateTime.now(ZoneOffset.UTC), null, null);

            throw e;
        }

        return SolrUtils.solrIndexObjectAsJSON(solrIndexResponse);
    }

    /**  
     * Force build suggest index. This is only required if a large amount of new documents has been indexes.
     * Full index will automatic call suggest.
     * Method call will not wait for solr response since this can take 15 minutes.
     * 
     * @exception InternalServiceException Will throw exception if 
     */                   
     public static void buildSuggest() throws InternalServiceException {                    
         SolrUtils.buildSuggestIndex();         
     }
    
    /**
     * Start job that uploading streams to kaltura that does not have an kaltura_id.
     * Will only extract records from Solr with access_malfunction:false and production_code_allowed:true
     * Storage records will be updated with the kalturaid or error message. Errors are
     * <ul>
     * <li>File missing</li>
     * <li>File too short</li>
     * <li>Kaltura API error. Very rare this happens. Have not seen it yet.</li>
     * </ul>
     * It is important to mark the records as failed or a new delta upload job will start processing the same streams with errors every time.
     * A solr delta indexing job will be started if both the job completes succesfully or fails. 
     *  
     * @throws InternalServiceException
     * @throws SolrServerException
     * @throws IOException
     */
    public static void kalturaDeltaUpload() throws InternalServiceException, SolrServerException, IOException {
        // mTimeFrom is in microseconds
        
        OffsetDateTime offsetDateModifiedTimeFrom = OffsetDateTime.ofInstant(Instant.EPOCH.plus(0, ChronoUnit.MICROS), ZoneOffset.UTC);
        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        JobDto jobDto = startJob(TypeDto.DELTA, CategoryDto.KALTURA_UPLOAD, null, offsetDateModifiedTimeFrom,user);

        log.info("Starting kaltura delta upload");
        try {
            //upload streams
            int numberStreamsUploaded = KalturaDeltaUploadJob.uploadStreamsToKaltura();

            log.info("Kaltura delta uploaded completed successfully. #streams uploaded={}", numberStreamsUploaded);

            updateJob(jobDto, JobStatusDto.COMPLETED, null,  OffsetDateTime.now(ZoneOffset.UTC), numberStreamsUploaded, null);

            //Index the records that has mTime modified due to kalturaId was set on record.
            if (numberStreamsUploaded > 0) {
                log.info("Starting solr delta index job");
                indexSolrDelta("ds.tv");
                indexSolrDelta("ds.radio");
            }
        }
        catch (Exception e) {
            log.error("Kaltura delta upload/indexing stopped due to error", e);

            updateJob(jobDto, JobStatusDto.FAILED, e.getMessage(),  OffsetDateTime.now(ZoneOffset.UTC), null, null);

            throw e; 
        }
    }

    /**
     * Process all new transcription json files in the dropFolder and create the entries in the transcription table.
     * If a transcription is there already the new one will overwrite. Each processed transcription file will be
     * moved to the defined completion folder and the suffix .failed or .complete will be added to the filename.  
     *
     * @return Number of successful transcriptions loaded
     */        
    public static Integer transcriptionsLoad() throws Exception { 
        JobDto jobDto = startJob(TypeDto.DELTA, CategoryDto.TRANSCRIPTIONS, null, null,  DsDatahandlerApiServiceImpl.getCurrentUsername());        
        try {
          String dropFolder=ServiceConfig.getTranscriptionsDropFolder();
          String completedFolder=ServiceConfig.getTranscriptionsCompletedFolder();
          int success= TranscriptionJob.processTranscriptions(dropFolder,completedFolder);
          updateJob(jobDto, JobStatusDto.COMPLETED, null, OffsetDateTime.now(ZoneOffset.UTC), success, null);
          log.info("Successful load #transcriptions="+success);
          return success;
        
        }
        catch(Exception e) {
           updateJob(jobDto, JobStatusDto.FAILED, e.getMessage(), OffsetDateTime.now(ZoneOffset.UTC), null, null);
           throw e;
        }        
    }

    /**
     * Starts a full OAI harvest job for the target.
     * The job will harvest records from the OAI server and ingest them into DS-storage  
     * If OAI strategy for the target is dayOnly, the harvest process will be split into days instead of a single job. 
     *  
     * @param oaiTargetName the location of the image, relative to the url argument
     * @return Number of harvested records.
     */        
    public static Integer oaiIngestFull(String oaiTargetName) throws Exception {
        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        OaiTargetDto oaiTargetDto = ServiceConfig.getOaiTargets().get(oaiTargetName);

        String modifiedTimeFrom = HarvestTimeUtil.generateFrom(oaiTargetDto, null); // from == null, use default start day for OAI target instead
        Integer totalHarvested = oaiIngestJobScheduler(oaiTargetName, modifiedTimeFrom, user, TypeDto.FULL);

        log.info("Full ingest of target={} completed with records={}", oaiTargetName, totalHarvested);

        return totalHarvested;
    }

    /**
     * Full ingest of an OAI target where the records are listed with the Preservica Content API search, in
     * {@code xip.updated} order, and fetched with OAI GetRecord. Each search page is ingested completely before the
     * next is searched, and its last {@code xip.updated} is stored as the target's full ingest progress.
     * <p>
     * A successful run removes the progress and sets the OAI datestamp to one hour before the run started, or keeps
     * an earlier one. The search does not see deletions, so the delta import delivers them from there.
     * <p>
     * This discards any stored progress and starts from the start. Use {@link #preservicaIngestResume} to continue
     * from it.
     *
     * @param oaiTargetName the name of the OAI target in the configuration. It must have a preservicaSearch block.
     * @return the number of records processed by the filter.
     * @throws InvalidArgumentServiceException if the target is unknown or has no preservicaSearch block, or a run of
     *                                         the target is already going.
     * @throws InternalServiceException        if the run fails. The progress is kept for a resume.
     */
    public static Integer preservicaIngestFull(String oaiTargetName) {
        return preservicaIngest(oaiTargetName, false);
    }

    /**
     * Continue an unfinished {@link #preservicaIngestFull} from the stored progress, or start from the start if there
     * is none.
     *
     * @param oaiTargetName the name of the OAI target in the configuration. It must have a preservicaSearch block.
     * @return the number of records processed by the filter.
     * @throws InvalidArgumentServiceException if the target is unknown or has no preservicaSearch block, or a run of
     *                                         the target is already going.
     * @throws InternalServiceException        if the run fails. The progress is kept for a resume.
     */
    public static Integer preservicaIngestResume(String oaiTargetName) {
        return preservicaIngest(oaiTargetName, true);
    }

    /**
     * Run a Preservica search ingest as a job. See {@link #preservicaIngestFull}.
     *
     * @param oaiTargetName the name of the OAI target in the configuration.
     * @param resume        true to continue from the stored progress, false to discard it and start from the start.
     * @return the number of records processed by the filter.
     * @throws InvalidArgumentServiceException if the target is unknown or has no preservicaSearch block, or a run of
     *                                         the target is already going.
     * @throws InternalServiceException        if the run fails.
     */
    private static Integer preservicaIngest(String oaiTargetName, boolean resume) {
        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        OaiTargetDto oaiTargetDto = ServiceConfig.getOaiTargets().get(oaiTargetName);
        if (oaiTargetDto == null) {
            throw new InvalidArgumentServiceException("No target found in configuration with name: '" + oaiTargetName +
                    "'. See the config method for list of configured targets.");
        }
        PreservicaSearchDto search = oaiTargetDto.getPreservicaSearch();
        if (search == null) {
            throw new InvalidArgumentServiceException("OAI target '" + oaiTargetName +
                                                      "' has no preservicaSearch configuration");
        }
        OffsetDateTime from = null;
        // A resumed run keeps the start of the run it continues, as objects changed before that may not have been seen
        OffsetDateTime runStart = OffsetDateTime.now(ZoneOffset.UTC);
        if (resume) {
            // Only read here: the job records where it starts, and startJob may still reject the call
            FullIngestProgress resumed = FullIngestProgress.load(oaiTargetDto);
            if (resumed != null) {
                from = resumed.updated();
                runStart = resumed.runStart();
            }
        }

        PreservicaApiClient searchClient = new PreservicaApiClient(search);
        PreservicaSearchPager pager = new PreservicaSearchPager(searchClient::search, search.getPageSize(), from);
        OaiHarvestClient oaiClient = new OaiHarvestClient(oaiTargetDto, null);
        OaiResponseFilter filter = createOaiFilter(oaiTargetDto, getDsStorageApiClient());
        // Before startJob, so invalid config fails the call instead of leaving a RUNNING job that blocks the target.
        // It starts no threads until the first ingest, so a call rejected by startJob leaks none.
        OaiIdIngester ingester = new OaiIdIngester(oaiClient, filter, oaiTargetDto.getParallel(),
                                                   oaiTargetDto.getMaxFailedRecords());

        JobDto jobDto = startJob(TypeDto.PRESERVICA_SEARCH, CategoryDto.OAI_HARVEST, oaiTargetName,
                                 from, user);
        log.info("Starting Preservica search ingest of target '{}' from xip.updated {}{}, jobId '{}'",
                 oaiTargetName, from == null ? "start" : from, from == null ? "" : " (resumed)", jobDto.getId());

        // The xip.updated everything up to has been ingested; the next page starts from it
        OffsetDateTime progress = from;
        long hits = 0;
        try (ingester) {
            if (!resume) {
                // Only after startJob, which rejects the call while a run of this target is going, so its progress
                // is kept
                FullIngestProgress.delete(oaiTargetDto);
            }
            while (true) {
                List<PreservicaApiClient.Hit> page = pager.next();
                if (page.isEmpty()) {
                    break;
                }
                ingester.ingest(page.stream().map(PreservicaApiClient.Hit::oaiIdentifier).toList());
                hits += page.size();
                progress = page.get(page.size() - 1).updated();
                FullIngestProgress.save(oaiTargetDto, new FullIngestProgress(progress, runStart));
                log.info("Ingested {}/{} search hits for target '{}', processed={}, notFound={}, failed={}, " +
                         "last xip.updated={}", hits, pager.getTotalHits(), oaiTargetName, ingester.getProcessed(),
                         ingester.getNotFound(), ingester.getFailed().size(), progress);
            }

            long objects = hits - pager.getDuplicates();
            StringBuilder message = new StringBuilder("hits=" + objects + ", duplicates=" + pager.getDuplicates() +
                                                      ", notFound=" + ingester.getNotFound() +
                                                      ", failed=" + ingester.getFailed().size());
            String datestamp = HarvestTimeUtil.lowerDatestampAfterFullIngest(oaiTargetDto, runStart,
                                                                             SEARCH_INDEX_LAG_MARGIN);
            message.append(", OAI datestamp set to ").append(datestamp);
            FullIngestProgress.delete(oaiTargetDto);
            message.append(", search=").append(searchClient.getSearchCalls())
                   .append(", getRecord=").append(ingester.getGetRecordCalls())
                   .append(", storage=").append(ingester.getStorageCalls())
                   .append(", logins/refreshes=").append(searchClient.getAuthCalls());
            message.append(failedIdentifiers(ingester));
            updateJob(jobDto, JobStatusDto.COMPLETED, message.toString(), OffsetDateTime.now(ZoneOffset.UTC),
                      ingester.getProcessed(), null);
            log.info("Preservica search ingest of target '{}' completed: {}", oaiTargetName, message);
            return ingester.getProcessed();
        } catch (Exception e) {
            String hint = "Call again with type=resume to continue from xip.updated " +
                          (progress == null ? "the start" : progress);
            log.error("Preservica search ingest of target '{}' failed, jobId '{}'. {}",
                      oaiTargetName, jobDto.getId(), hint, e);
            // A resume does not fetch the records skipped on pages before the failure again, so they are listed too
            updateJob(jobDto, JobStatusDto.FAILED, e.getMessage() + " " + hint + failedIdentifiers(ingester),
                      OffsetDateTime.now(ZoneOffset.UTC), filter.getProcessed(), progress);
            throw new InternalServiceException("Preservica search ingest of target '" + oaiTargetName +
                    "' failed, jobId: " + jobDto.getId() + ". " + hint, e);
        }
    }

    /**
     * The skipped identifiers for the job message, so they can be ingested again: the delta import only fetches them
     * if they change.
     *
     * @param ingester the ingester of the run.
     * @return {@code ". Failed identifiers: id1,id2,..."}, or empty if none failed.
     */
    private static String failedIdentifiers(OaiIdIngester ingester) {
        return ingester.getFailed().isEmpty() ? "" : ". Failed identifiers: " + String.join(",", ingester.getFailed());
    }

    /**
     * Starts a delta OAI harvest job for the target. The job will continue from last timestamp
     * saved on the file system for that target.
     * If OAI strategy for the target is dayOnly, the harvest process will be split into days instead of a single job.
     * The job will harvest records from the OAI server and ingest them into DS-storage  
     *  
     * @param oaiTargetName The name for the OAI target in the configuration
     * @return Number of harvested records.
     */
    public static Integer oaiIngestDelta(String oaiTargetName) throws Exception {
        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        OaiTargetDto oaiTargetDto = ServiceConfig.getOaiTargets().get(oaiTargetName);       
        String lastHarvestTime = HarvestTimeUtil.loadLastHarvestTime(oaiTargetDto);

        //Will be 1 interval for OAI targets that does not need to split into days
        String modifiedTimeFrom = HarvestTimeUtil.generateFrom(oaiTargetDto, lastHarvestTime);
        Integer totalHarvested = oaiIngestJobScheduler(oaiTargetName, modifiedTimeFrom, user, TypeDto.DELTA);

        log.info("Delta ingest of target={} completed with records={}", oaiTargetName, totalHarvested);

        return totalHarvested;
    }

    /**
     * This method has no specific code for the different OAI targets. Date formats must be set correct for the target when calling this method.
     * The list of date-intervals must be ascending in time.
     * The date intervals will be harvested in same order as in list. After each interval harvested they persistent last harvest time will be updated for that OAI target.
     * For each interval this method will start a new OAI job and call {@link #oaiIngestPerform(OaiTargetJob, String, String)}-method}
     *  
     * @param oaiTargetName the name of the configured oai-target
     * @param modifiedTimeFrom List of date intervals. When calling this method the date formats must be in format accepted by the target.
     * @return Total number of records harvest modifiedTimeFrom all intervals. Records that are discarded will not be counted.
     * @throws InternalServiceException
     */
    protected static Integer oaiIngestJobScheduler(String oaiTargetName, String modifiedTimeFrom, String user, TypeDto typeDto) throws InternalServiceException {
        log.info("Starting jobs modifiedTimeFrom: " + modifiedTimeFrom + " for target: " + oaiTargetName);
                       
        OaiTargetDto oaiTargetDto = ServiceConfig.getOaiTargets().get(oaiTargetName);
        if (oaiTargetDto == null) {
            throw new InvalidArgumentServiceException("No target found in configuration with name: '" + oaiTargetName +
                    "'. See the config method for list of configured targets.");
        }

        JobDto jobDto = startJob(typeDto, CategoryDto.OAI_HARVEST, oaiTargetName, HarvestTimeUtil.parseModifiedTimeFromToOffsetDatetime(modifiedTimeFrom), user);

        try {
            Integer numberOfRecords = oaiIngestPerform(oaiTargetDto, modifiedTimeFrom);

            updateJob(jobDto, JobStatusDto.COMPLETED, null,  OffsetDateTime.now(ZoneOffset.UTC), numberOfRecords, null);

            return numberOfRecords;
        } catch (Exception e) {
            log.error("Oai harvest did not complete successfully for target: oaiTarget:'{}' jobId:'{}'", oaiTargetName, jobDto.getId());

            updateJob(jobDto, JobStatusDto.FAILED, e.getMessage(),  OffsetDateTime.now(ZoneOffset.UTC), null, null);

            throw new InternalServiceException("Error harvesting oai target: oaiTarget: " + oaiTargetName + " jobId: " + jobDto.getId(), e);
        }
    }

    /**
     *  Gives a list of both completed and running jobs with status. Jobs still running will be first.
     *  The completed jobs will only contain last 10000 completed jobs
     *  
     * @return List of jobs with status
     */    
    public static List<JobDto> getJobs(CategoryDto categoryDto, JobStatusDto jobStatusDto) {
        return BaseModuleStorage.performStorageAction("Get all jobs", JobStorage.class, storage -> ((JobStorage) storage).getJobs(categoryDto, jobStatusDto));
    }

    /**
     * Returns new rows from remote p3rerun database in clusters table, then calls ds-storage via DsStorageClient
     * that save the rows in our rerun_clusters table, update mtime in ds_records table and return number of rows
     * inserted or updated in rerun_clusters table in a RecordsCountDto object.
     *
     * @return RecordsCountDto number of rows inserted or updated
     */
    public static RecordsCountDto getRerunClusters() {
        int limit = 1000;
        RecordsCountDto allRecordsCountDto = new RecordsCountDto();
        // Start the count at 0
        allRecordsCountDto.setCount(0);

        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        DsStorageClient dsStorageApiClient = getDsStorageApiClient();

        Optional<CreatedDto> latestCreatedRerunCluster = latestCreatedRerunCluster();
        UUID latestCreatedId = null;
        OffsetDateTime latestCreatedDateTime = null;

        if (latestCreatedRerunCluster.isPresent()) {
            latestCreatedId = latestCreatedRerunCluster.get().getId();
            latestCreatedDateTime = latestCreatedRerunCluster.get().getCreated();
        }
        JobDto jobDto = startJob(TypeDto.DELTA, CategoryDto.RERUN_CLUSTERS, null, latestCreatedDateTime, user);

        try {
            log.info("Fetching rows from p3reruns table");

            while (true) {
                // The lambda needs variables that never change, so copy the current cursor position
                final UUID afterId = latestCreatedId;
                final OffsetDateTime afterCreated = latestCreatedDateTime;

                List<RerunClusterRequestDto> rerunClusterRequestDtoList =
                    RerunClusterStorage.performStorageAction("getRerunClusters()", RerunClusterStorage.class,
                        storage -> {
                            return storage.getRerunClusters(afterId, afterCreated, limit);
                        });

                if (rerunClusterRequestDtoList.isEmpty()) {
                    break;
                }

                dk.kb.storage.model.v1.RecordsCountDto returnedRecordsCountDto =
                    dsStorageApiClient.updateRerunClusters(rerunClusterRequestDtoList);

                if (rerunClusterRequestDtoList.size() != returnedRecordsCountDto.getCount()) {
                    throw new InternalServiceException(
                        "Expected to save " + rerunClusterRequestDtoList.size() + " rerun clusters, but " +
                            returnedRecordsCountDto.getCount() + " were saved");
                }

                allRecordsCountDto.setCount(
                    allRecordsCountDto.getCount() + returnedRecordsCountDto.getCount());

                RerunClusterRequestDto latestRerunClusterRequestDto = rerunClusterRequestDtoList.get(rerunClusterRequestDtoList.size() - 1);
                latestCreatedId = latestRerunClusterRequestDto.getId();
                latestCreatedDateTime = latestRerunClusterRequestDto.getCreated();

                if (rerunClusterRequestDtoList.size() < limit) {
                    break;
                }
            }

            updateJob(jobDto, JobStatusDto.COMPLETED, null, OffsetDateTime.now(ZoneOffset.UTC),
                allRecordsCountDto.getCount(), null);

            log.info("Successfully updated ds-storage rerun_clusters table with '{}' rows", allRecordsCountDto.getCount());

            return allRecordsCountDto;
        } catch (Exception exception) {
            log.error("Inserting/updating rerun_clusters table failed with jobId='{}'. Exception: ",
                jobDto.getId(), exception);
            updateJob(jobDto, JobStatusDto.FAILED, exception.getMessage(),
                OffsetDateTime.now(ZoneOffset.UTC), null, latestCreatedDateTime);
            throw exception;
        }
    }

    /**
     * Calls ds-storage via DsStorageClient that return latest row from rerun_clusters
     * table. Can be null.
     *
     * @return CreatedDto latest created datetime
     */
    public static Optional<CreatedDto> latestCreatedRerunCluster() {
        try {
           CreatedDto createdDto = getDsStorageApiClient().latestCreatedRerunCluster();

            log.info("Latest rerun_cluster in ds-storage: id='{}', created='{}'", createdDto.getId(),
                createdDto.getCreated());

            return Optional.of(createdDto);
        } catch (NotFoundServiceException exception) {
            log.info("No rows in ds-storage yet, all rows will be fetched from p3reruns");
            return Optional.empty();
        } catch (Exception exception) {
            log.error("Failed fetching latest rerun_clusters from ds-storage. Exception: ", exception);
            throw exception;
        }
    }

    /**
     * Returns new rows from remote p3summaries database in summaries table, then calls ds-storage via
     * DsStorageClient that save the rows in our summaries table, update mtime in ds_records table and
     * return number of rows inserted or updated in summaries table in a RecordsCountDto object.
     *
     * @return RecordsCountDto number of rows inserted or updated
     */
    public static RecordsCountDto getSummaries() {
        int limit = 1000;
        RecordsCountDto allRecordsCountDto = new RecordsCountDto();
        // Start the count at 0
        allRecordsCountDto.setCount(0);

        String user = DsDatahandlerApiServiceImpl.getCurrentUsername();
        DsStorageClient dsStorageApiClient = getDsStorageApiClient();

        Optional<CreatedDto> latestCreatedSummary = latestCreatedSummary();
        UUID latestCreatedId = null;
        OffsetDateTime latestCreatedDateTime = null;

        if (latestCreatedSummary.isPresent()) {
            latestCreatedId = latestCreatedSummary.get().getId();
            latestCreatedDateTime = latestCreatedSummary.get().getCreated();
        }

        JobDto jobDto = startJob(TypeDto.DELTA, CategoryDto.SUMMARIES, null,
            latestCreatedDateTime, user);

        try {
            log.info("Fetching rows from p3summaries table");

            while (true) {
                // The lambda needs variables that never change, so copy the current cursor position
                final UUID afterId = latestCreatedId;
                final OffsetDateTime afterCreated = latestCreatedDateTime;

                List<SummaryRequestDto> summaryRequestDtoList =
                    SummaryStorage.performStorageAction("getSummaries()", SummaryStorage.class,
                        storage -> {
                            return storage.getSummaries(afterId, afterCreated, limit);
                        });

                if (summaryRequestDtoList.isEmpty()) {
                    break;
                }

                dk.kb.storage.model.v1.RecordsCountDto returnedRecordsCountDto =
                    dsStorageApiClient.updateSummaries(summaryRequestDtoList);

                if (summaryRequestDtoList.size() != returnedRecordsCountDto.getCount()) {
                    throw new InternalServiceException(
                        "Expected to save " + summaryRequestDtoList.size() + " summaries, but " +
                            returnedRecordsCountDto.getCount() + " were saved");
                }

                allRecordsCountDto.setCount(
                    allRecordsCountDto.getCount() + returnedRecordsCountDto.getCount());

                SummaryRequestDto latestSummaryRequestDto = summaryRequestDtoList.get(summaryRequestDtoList.size() - 1);
                latestCreatedId = latestSummaryRequestDto.getId();
                latestCreatedDateTime = latestSummaryRequestDto.getCreated();

                if (summaryRequestDtoList.size() < limit) {
                    break;
                }
            }

            updateJob(jobDto, JobStatusDto.COMPLETED, null, OffsetDateTime.now(ZoneOffset.UTC),
                allRecordsCountDto.getCount(), null);

            log.info("Successfully updated ds-storage summaries table with '{}' rows", allRecordsCountDto.getCount());

            return allRecordsCountDto;
        } catch (Exception exception) {
            log.error("Inserting/updating summaries table failed with jobId='{}'. Exception: ",
                jobDto.getId(), exception);
            updateJob(jobDto, JobStatusDto.FAILED, exception.getMessage(),
                OffsetDateTime.now(ZoneOffset.UTC), null, latestCreatedDateTime);
            throw exception;
        }
    }

    /**
     * Calls ds-storage via DsStorageClient that return latest row from summaries table.
     *
     * @return CreatedDto latest created row
     */
    public static Optional<CreatedDto> latestCreatedSummary() {
        try {
            CreatedDto createdDto = getDsStorageApiClient().latestCreatedSummary();

            log.info("Latest summary in ds-storage: id='{}', created='{}'", createdDto.getId(),
                createdDto.getCreated());

            return Optional.of(createdDto);
        } catch (NotFoundServiceException exception) {
            log.info("No rows in ds-storage yet, all rows will be fetched from p3summaries");
            return Optional.empty();
        } catch (Exception exception) {
            log.error("Failed fetching latest summary from ds-storage. Exception: ", exception);
            throw exception;
        }
    }

    /**
     * This method will be called by the {@link #oaiIngestJobScheduler(String, ArrayList)}-method}
     * The scheduler method will set up the job and responsible for status of the job.
     * The target will be harvest full for this interval using the resumptionToken from the response and call recursively.
     * For each successful response the persistent datestamp for the OAI target will be updated with datestamp from last parsed records.
     *
     * @param from Datestamp format that will be accepted for that OAI target
     * @return Number of harvested records for this date interval. Records discarded by filter etc. will not be counted.
     * @throws IOException If anything unexpected happens. OAI target does not respond, invalid xml, XSLT (filtering) failed etc.
     * @throws ServiceException
     */
    private static Integer oaiIngestPerform(OaiTargetDto oaiTargetDto, String from) throws IOException, ServiceException {
        //In the OAI spec, the from-parameter can be both yyyy-MM-dd or full UTC timestamp (2021-10-09T09:42:03Z)
        //But COP only supports the short version. So when this is called use short format
        //Preservica seems to only accept full UTC format
        //Dirty but quick solution fix. Best would be if COP could fix it

        // TODO: Change this to datasource in the OpenAPI specification
        String origin = oaiTargetDto.getDatasource();
        String targetName = oaiTargetDto.getName();

        DsStorageClient dsAPI = getDsStorageApiClient();
        OaiHarvestClient client = new OaiHarvestClient(oaiTargetDto, from);
        OaiResponse response = client.next();

        OaiResponseFilter oaiFilter = createOaiFilter(oaiTargetDto, dsAPI);

        while (response.getRecords().size() > 0) {
            OaiRecord lastRecord = response.getRecords().get(response.getRecords().size()-1);

            oaiFilter.addToStorage(response);

            log.info("Processed '{}' records from origin: '{}' out of a total of '{}' records.",
                    oaiFilter.getProcessed(), origin, response.getTotalRecords());

            //Update timestamp with timestamp from last OAI record.
            HarvestTimeUtil.updateDatestampForOaiTarget(oaiTargetDto,lastRecord.getDateStamp());

            response = client.next(); //load next (can be empty)
        }

        if (response.isError()) {
            throw new InternalServiceException("Error during harvest for target: " + oaiTargetDto.getName() +
                    " after harvesting: " + oaiFilter.getProcessed() + " records");
        }

        log.info("Completed ingesting origin '{}' successfully with {} records", origin, oaiFilter.getProcessed());
        return oaiFilter.getProcessed();
    }

    private static DsKalturaClient getKalturaClient() throws APIException {
        String kalturaUrl = ServiceConfig.getKalturaUrl();
        String adminSecret = ServiceConfig.getKalturaAdminSecret();
        Integer partnerId = ServiceConfig.getKalturaPartnerId();
        String userId = ServiceConfig.getKalturaUserId();
        String token = ServiceConfig.getKalturaToken();
        String tokenId = ServiceConfig.getKalturaTokenId();
        int sessionDurationSeconds = ServiceConfig.getKalturaSessionDurationSeconds();
        int sessionRefreshThreshold = ServiceConfig.getKalturaSessionRefreshThreshold();
        int conversionQueueThreshold = ServiceConfig.getConversionQueueThreshold();
        int conversionQueueDelaySeconds = ServiceConfig.getConversionQueueDelaySeconds();

        log.info("creating kaltura client for partnerID:" + partnerId);
        return new DsKalturaClient(kalturaUrl, userId, partnerId, token, tokenId, adminSecret,
                sessionDurationSeconds, sessionRefreshThreshold, conversionQueueThreshold, conversionQueueDelaySeconds);
    }

    /**
     * Create the filter configured for an OAI target.
     *
     * @param oaiTargetDto the OAI target.
     * @param dsAPI        the ds-storage client the filter stores records with.
     * @return the filter.
     * @throws IllegalStateException         if the target has no filter.
     * @throws UnsupportedOperationException if the filter is unknown.
     */
    private static OaiResponseFilter createOaiFilter(OaiTargetDto oaiTargetDto, DsStorageClient dsAPI) {
        String origin = oaiTargetDto.getDatasource();
        if (oaiTargetDto.getFilter() == null) {
            throw new IllegalStateException("The filter for OaiTargetDto '" + oaiTargetDto.getName() + "' was null");
        }
        switch (oaiTargetDto.getFilter()) {
            case DIRECT:
                return new OaiResponseFilter(origin, dsAPI);
            case DR:
                return new OaiResponseFilterDrArchive(origin, dsAPI);
            case PRESERVICA:
                return new OaiResponseFilterPreservicaSeven(origin, dsAPI);
            default: throw new UnsupportedOperationException(
                    "Unknown filter '" + oaiTargetDto.getFilter() + "' for target '" + oaiTargetDto.getName() + "'");
        }
    }

    public static DsStorageClient getDsStorageApiClient() {
        if (storageClient != null) {
            return storageClient;
        }

        String dsStorageUrl = ServiceConfig.getDsStorageUrl();
        storageClient = new DsStorageClient(dsStorageUrl);
        return storageClient;
    }

    /**
     * Creates new a new running job
     * @param typeDto
     * @param categoryDto
     * @param source
     * @param modifiedTimeFrom
     * @param user
     * @return jobDto JobDto that is running
     */
    public static JobDto startJob(TypeDto typeDto, CategoryDto categoryDto, String source, OffsetDateTime modifiedTimeFrom, String user) {
        JobDto jobDto = new JobDto();

        jobDto.setId(UUID.randomUUID());
        jobDto.setType(typeDto);
        jobDto.setCategory(categoryDto);
        jobDto.setSource(source);
        jobDto.setJobStatus(JobStatusDto.RUNNING);
        jobDto.setModifiedTimeFrom(modifiedTimeFrom);
        jobDto.setCreatedBy(user);
        jobDto.setStartTime(OffsetDateTime.now(ZoneOffset.UTC));

        String databaseMessage = jobDto.getJobStatus().getValue() + " " + jobDto.getType().getValue() + " " + jobDto.getCategory().getValue();

        UUID jobId = BaseModuleStorage.performStorageAction(databaseMessage, JobStorage.class, storage -> {
            if (((JobStorage) storage).hasRunningJob(categoryDto, source)) {
                throw new InvalidArgumentServiceException("There is already a/an " + categoryDto + " job running");
            }
            return ((JobStorage) storage).createJob(jobDto);
        });

        jobDto.setId(jobId);

        return jobDto;
    }

    /**
     * Updates an existing job
     *
     * @param jobDto the job to update
     * @param jobStatusDto the new status of the job
     * @param message error message if the job has failed
     * @param endTime if the job is set to FAILED, STOPPED or COMPLETED
     * @param numberOfRecords number of records created or updated by the job
     * @param restartValue where should a new job start from
     */
   public static void updateJob(JobDto jobDto, JobStatusDto jobStatusDto, String message, OffsetDateTime endTime, Integer numberOfRecords, OffsetDateTime restartValue) {
        jobDto.setJobStatus(jobStatusDto);
        jobDto.setMessage(message);
        jobDto.setEndTime(endTime);
        jobDto.setNumberOfRecords(numberOfRecords);
        jobDto.setRestartValue(restartValue);

        String databaseMessage = jobDto.getJobStatus().getValue() + " " + jobDto.getType().getValue() + " " + jobDto.getCategory().getValue();

        BaseModuleStorage.performStorageAction(databaseMessage, JobStorage.class, storage -> {
            ((JobStorage) storage).updateJob(jobDto);
            return null;
        });
    }
}
