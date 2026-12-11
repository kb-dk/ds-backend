package dk.kb.datahandler.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;

import dk.kb.datahandler.api.v1.impl.DsDatahandlerApiServiceImpl;
import dk.kb.datahandler.config.ServiceConfig;
import dk.kb.datahandler.facade.DsDatahandlerFacade;
import dk.kb.datahandler.model.v1.CategoryDto;
import dk.kb.datahandler.model.v1.JobDto;
import dk.kb.datahandler.model.v1.JobStatusDto;
import dk.kb.datahandler.model.v1.TypeDto;
import dk.kb.datahandler.solr.RecordIndexResult;
import dk.kb.datahandler.solr.SolrIndexResponse;
import dk.kb.datahandler.solr.SolrResponseHeader;
import dk.kb.present.model.v1.FormatDto;
import dk.kb.present.util.DsPresentClient;
import dk.kb.storage.model.v1.DsRecordMinimalDto;
import dk.kb.storage.util.DsStorageClient;
import dk.kb.util.webservice.Service2ServiceRequest;
import dk.kb.util.webservice.TokenHolder;
import dk.kb.util.webservice.exception.InternalServiceException;
import dk.kb.util.webservice.exception.ServiceException;
import org.apache.hc.core5.net.URIBuilder;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class SolrUtils {
    
    
   /**
    * Tracks whether a suggest index build is currently running in the background.
    * Used to prevent {@link #buildSuggestIndex()} from starting a second build
    * while one is already in progress.
    * 
    * Declared {@code volatile} so that when the background build thread updates
    * this flag (e.g. sets it back to {@code false} when the build finishes),
    * that change is immediately visible to other threads. Without {@code volatile},
    * a thread could keep reading a stale, cached value and incorrectly think a
    * build is still running (or not running) after the actual state has changed.
    */
    private static volatile boolean suggestIndexBuildRunning = false;
    
    private static final Logger log = LoggerFactory.getLogger(SolrUtils.class);


    /**
     * Get the latest MTime for records in the backing storage represented in the existing solr index
     * for the requested origin.
     * @param origin to extract latest mTime for.
     * @return the latest mTime as a long representing time in epoch with three added digits.
     */
    public static Long getLatestMTimeForOrigin(String origin) throws SolrServerException, IOException {
        // Solr query client
        String solrQueryUrl = ServiceConfig.getSolrQueryUrl();
        String storageMTime;
        QueryResponse response;
        try (SolrClient solrClient = new HttpJdkSolrClient.Builder(solrQueryUrl).build()) {
            storageMTime = "internal_storage_mTime";

            // Perform a query
            SolrQuery query = new SolrQuery("origin:" + origin + " AND " + storageMTime + ":*");
            query.setFields(storageMTime);
            query.setSort(storageMTime, SolrQuery.ORDER.desc);
            query.setRows(1);
            // Have to add facet and highlights like this as the query.setFacet and query.setHighlight aren't appended
            // to the query.
            query.add("facet", "false");
            query.add("hl", "false");

            // Parse response to get last modified field
            response = solrClient.query(query);
        } catch (Exception exception) {
            log.error("Exception: ", exception);
            throw new InternalServiceException(exception.getMessage());
        }

        if (!response.getResults().isEmpty()) {
            Long lastStorageMTime = (Long) response.getResults().get(0).getFieldValue(storageMTime);
            return lastStorageMTime;
        } else {
            return 0L;
        }
    }

    /**
     * Index documents from a given origin into the configured solr index.
     * <p>
     * Record ids are fetched from ds-storage in batches. Within a batch each id is transformed by ds-present
     * and posted to solr individually, on {@code solr.indexingThreads} threads. The batch is committed when
     * all its records are done, and mTime is then advanced to the mTime of its last record. Records marked as
     * deleted in ds-storage are deleted from solr without calling ds-present.
     * <p>
     * A failing record is logged. If {@code solr.indexingStopOnError} is true, the run then stops before the
     * batch is committed. Otherwise the record is skipped. A 401 from ds-present or a failing commit always
     * stops the run.
     *
     * @param origin    where the records come from. Has to be registered with DS-Storage
     * @param sinceTime A long representation of time since epoch. Exclusive. {@code null} is treated as 0.
     * @return          A status on how many records have been indexed.
     */
    public static SolrIndexResponse indexOrigin(String origin, Long sinceTime) {
        DsStorageClient storageClient = new DsStorageClient(ServiceConfig.getDsStorageUrl());
        DsPresentClient presentClient = new DsPresentClient(ServiceConfig.getDsPresentUrl());

        final String accessToken = Service2ServiceRequest.getOAuth2Token();

        URL solrUpdateUrl = buildSolrUpdateUrl(false);
        URL solrCommitUrl = buildSolrUpdateUrl(true);

        final int batchSize = ServiceConfig.getSolrBatchSize();
        final boolean stopOnError = ServiceConfig.isSolrIndexingStopOnError();

        long mTime = sinceTime == null ? 0L : sinceTime;
        long documents = 0L;
        long deletedRecords = 0L;
        long failedRecords = 0L;
        String lastSolrResponse = null;

        SolrIndexResponse finalResponse = new SolrIndexResponse();
        finalResponse.setAllDocumentsIndexed(0L);

        log.info("Starting indexing of records with sinceTime: '{}' from origin: '{}'", sinceTime, origin);

        ExecutorService executor = Executors.newFixedThreadPool(ServiceConfig.getSolrIndexingThreads());
        try {
            while (true) {
                List<DsRecordMinimalDto> records = storageClient.getMinimalRecordsJson(origin, mTime, batchSize, true);
                if (records == null || records.isEmpty()) {
                    log.info("No more records in ds-storage for origin '{}' after mTime {}. Indexing is up to date.",
                            origin, mTime);
                    break;
                }

                log.info("Indexing {} records from DS-storage origin '{}' after mTime {}. " +
                         "'{}' documents have been indexed through this request.",
                         records.size(), origin, mTime, documents);

                List<Callable<RecordIndexResult>> tasks = createTasks(records, presentClient, accessToken, solrUpdateUrl);
                BatchOutcome batch = BatchOutcome.of(records, runBatch(executor, tasks));

                logFailures(origin, batch.failures);
                failedRecords += batch.failures.size();
                stopOnFailures(batch.failures, stopOnError, mTime);

                documents += batch.indexed;
                deletedRecords += batch.deleted;
                if (batch.lastSolrResponse != null) {
                    lastSolrResponse = batch.lastSolrResponse;
                }
                if (lastSolrResponse != null) {
                    updateFinalResponse(lastSolrResponse, finalResponse, documents);
                }

                commitSolr(solrCommitUrl);

                mTime = records.get(records.size() - 1).getmTime();
            }
        } finally {
            executor.shutdown();
        }

        log.info("Solr index completed for origin: '{}', mTime: {}, #docs: {}, #deleted: {}, #failed records: {}",
                origin, mTime, documents, deletedRecords, failedRecords);

        finalResponse.setDeletedRecords(deletedRecords);
        finalResponse.setFailedRecords(failedRecords);

        //Only build suggest for full index
        if (sinceTime == null || sinceTime == 0) {
            log.info("Started building solr suggest-index (full index). Added document#=:"+finalResponse.getAllDocumentsIndexed());
            buildSuggestIndex();
        }
        else {
            log.info("Skipping suggest build for delta-index");
        }
        return finalResponse;
    }

    /**
     * Transform a single record in ds-present and post it to solr. Solr is only called when ds-present
     * answers 200. Failures do not throw; they are reported in the returned {@link RecordIndexResult}.
     * On a worker thread, run it inside {@link TokenHolder#withToken} to send the OAuth token.
     *
     * @param presentClient client for the remote ds-present.
     * @param solrUpdateUrl the solr update handler. Must not carry a commit parameter.
     * @param recordId      the record to transform and index.
     * @return the outcome for this record.
     */
    static RecordIndexResult indexSingleRecord(
            DsPresentClient presentClient, URL solrUpdateUrl, String recordId) {
        String solrDocument;
        try {
            solrDocument = presentClient.getRecord(recordId, FormatDto.SOLRJSON);
        } catch (ServiceException e) {
            Integer status = e.getRemoteStatus();
            return RecordIndexResult.presentFailed(
                    recordId, status == null ? RecordIndexResult.NOT_CALLED : status, e.getMessage());
        } catch (Exception e) {
            return RecordIndexResult.presentFailed(recordId, RecordIndexResult.NOT_CALLED, e.toString());
        }

        return postToSolr(solrUpdateUrl, recordId, "\"add\": { \"doc\" : " + solrDocument + " }");
    }

    /**
     * @param status an HTTP status from {@link RecordIndexResult}.
     * @return the status, or "not called" for {@link RecordIndexResult#NOT_CALLED}.
     */
    private static String describeStatus(int status) {
        return status == RecordIndexResult.NOT_CALLED ? "not called" : String.valueOf(status);
    }

    /**
     * Create one task per record: a delete for records marked as deleted, otherwise an index task that runs
     * with the given OAuth token.
     *
     * @param records       the records in the batch.
     * @param presentClient client for the remote ds-present.
     * @param accessToken   OAuth token sent to ds-present. May be null.
     * @param solrUpdateUrl the solr update handler. Must not carry a commit parameter.
     * @return the tasks, in the order of the records.
     */
    private static List<Callable<RecordIndexResult>> createTasks(
            List<DsRecordMinimalDto> records, DsPresentClient presentClient, String accessToken, URL solrUpdateUrl) {
        List<Callable<RecordIndexResult>> tasks = new ArrayList<>(records.size());
        for (DsRecordMinimalDto record : records) {
            final String recordId = record.getId();
            tasks.add(isDeleted(record)
                    ? () -> deleteSingleRecord(solrUpdateUrl, recordId)
                    : TokenHolder.withToken(accessToken, () -> indexSingleRecord(presentClient, solrUpdateUrl, recordId)));
        }
        return tasks;
    }

    /**
     * Run every task and wait for all of them to finish.
     *
     * @param executor the pool to run the tasks on.
     * @param tasks    one task per record in the batch.
     * @return the results, in the order of the tasks.
     * @throws InternalServiceException if the wait was interrupted or a task did not produce a result.
     */
    private static List<RecordIndexResult> runBatch(
            ExecutorService executor, List<Callable<RecordIndexResult>> tasks) {
        try {
            List<RecordIndexResult> results = new ArrayList<>(tasks.size());
            for (Future<RecordIndexResult> future : executor.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InternalServiceException(e);
        } catch (ExecutionException e) {
            throw new InternalServiceException(e);
        }
    }

    /**
     * Log each failed record with its statuses and the response.
     *
     * @param origin   the origin being indexed.
     * @param failures the failed records in the batch.
     */
    private static void logFailures(String origin, List<RecordIndexResult> failures) {
        for (RecordIndexResult failure : failures) {
            log.warn("Failed to index record '{}' from origin '{}'. ds-present status: {}, solr status: {}. Response: {}",
                    failure.getRecordId(), origin, describeStatus(failure.getPresentStatus()),
                    describeStatus(failure.getSolrStatus()), failure.getExceptionMessage());
        }
    }

    /**
     * Stop the run before the batch is committed: on a 401 from ds-present, or on any failure when
     * {@code solr.indexingStopOnError} is true.
     *
     * @param failures    the failed records in the batch, in record order.
     * @param stopOnError the value of {@code solr.indexingStopOnError}.
     * @param mTime       the mTime the batch was fetched after.
     * @throws InternalServiceException if the run must stop.
     */
    private static void stopOnFailures(List<RecordIndexResult> failures, boolean stopOnError, long mTime) {
        for (RecordIndexResult failure : failures) {
            if (failure.getPresentStatus() == HttpURLConnection.HTTP_UNAUTHORIZED) {
                throw new InternalServiceException("ds-present answered 401 for record '" +
                        failure.getRecordId() + "'. The access token is invalid or expired. " +
                        "The batch after mTime " + mTime + " is not committed.");
            }
        }
        if (stopOnError && !failures.isEmpty()) {
            RecordIndexResult first = failures.get(0);
            throw new InternalServiceException(failures.size() + " record(s) failed in the batch after mTime " +
                    mTime + ". First: record '" + first.getRecordId() + "', ds-present status " +
                    describeStatus(first.getPresentStatus()) + ", solr status " +
                    describeStatus(first.getSolrStatus()) +
                    ". The batch is not committed, as solr.indexingStopOnError is true. " +
                    "See the log for the responses.");
        }
    }

    /**
     * @param record a record from ds-storage.
     * @return true if the record is marked as deleted.
     */
    private static boolean isDeleted(DsRecordMinimalDto record) {
        return Boolean.TRUE.equals(record.getDeleted());
    }

    /**
     * The counts and failures for one batch.
     */
    private static final class BatchOutcome {
        private long indexed;
        private long deleted;
        private String lastSolrResponse;
        private final List<RecordIndexResult> failures = new ArrayList<>();

        /**
         * @param records the records in the batch.
         * @param results the results, in the order of the records.
         * @return the outcome of the batch.
         */
        static BatchOutcome of(List<DsRecordMinimalDto> records, List<RecordIndexResult> results) {
            BatchOutcome outcome = new BatchOutcome();
            for (int i = 0; i < records.size(); i++) {
                RecordIndexResult result = results.get(i);
                if (!result.isSuccess()) {
                    outcome.failures.add(result);
                    continue;
                }
                if (isDeleted(records.get(i))) {
                    outcome.deleted++;
                } else {
                    outcome.indexed++;
                }
                outcome.lastSolrResponse = result.getSolrResponse();
            }
            return outcome;
        }
    }

    /**
     * Remove a single record from the solr index. ds-present is not involved.
     *
     * @param solrUpdateUrl the solr update handler. Must not carry a commit parameter.
     * @param recordId      the record to remove from the index.
     * @return the outcome for this record.
     */
    static RecordIndexResult deleteSingleRecord(URL solrUpdateUrl, String recordId) {
        return postToSolr(solrUpdateUrl, recordId, "\"delete\": { \"id\": \"" + recordId + "\" }");
    }

    /**
     * POST a single solr update command, either an add or a delete.
     *
     * @param solrUpdateUrl the solr update handler. Must not carry a commit parameter.
     * @param recordId      the record the command concerns, used for reporting.
     * @param command       a solr update command without the surrounding object.
     * @return the outcome for this record.
     */
    private static RecordIndexResult postToSolr(URL solrUpdateUrl, String recordId, String command) {
        String payload = "{\n" + command + "\n}\n";
        try {
            HttpURLConnection solrServerConnection = (HttpURLConnection) solrUpdateUrl.openConnection();
            String solrResponse = HttpPostUtil.callPost(solrServerConnection,
                    new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)), "application/json");
            int solrStatus = solrServerConnection.getResponseCode();

            //Example body: {  "responseHeader":{    "rf":1,    "status":0,    "QTime":1348}}
            if (solrStatus != 200 || !solrResponse.contains("\"status\":0")) {
                return RecordIndexResult.solrFailed(recordId, solrStatus, solrResponse);
            }
            return RecordIndexResult.success(recordId, solrResponse);
        } catch (Exception e) {
            return RecordIndexResult.solrFailed(recordId, RecordIndexResult.NOT_CALLED, e.toString());
        }
    }

    /**
     * Commit the documents posted since the last commit, making them searchable.
     *
     * @param solrCommitUrl the solr update handler with {@code commit=true}.
     * @throws InternalServiceException if solr did not accept the commit.
     */
    private static void commitSolr(URL solrCommitUrl) {
        try {
            HttpURLConnection solrServerConnection = (HttpURLConnection) solrCommitUrl.openConnection();
            String solrResponse = HttpPostUtil.callPost(solrServerConnection,
                    new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)), "application/json");
            if (!solrResponse.contains("\"status\":0")) {
                throw new InternalServiceException(
                        "Unexpected reply from solr when committing: '" + solrResponse + "'");
            }
        } catch (IOException e) {
            log.error("Could not commit to solr at '{}'", solrCommitUrl, e);
            throw new InternalServiceException(e);
        }
    }

    /**
     * Build the solr update URL from configuration.
     *
     * @param commit whether the request should commit. Documents are posted without a commit; each batch is
     *               committed with a separate request.
     * @return the solr update handler URL.
     */
    private static URL buildSolrUpdateUrl(boolean commit) {
        try {
            URIBuilder uriBuilder = new URIBuilder(ServiceConfig.getSolrUpdateUrl());
            if (commit) {
                uriBuilder.setParameter("commit", "true");
            }
            return uriBuilder.build().toURL();
        } catch (MalformedURLException | URISyntaxException e) {
            log.warn("Update URL for solr could not be constructed. Tried to build URL from '{}'.",
                    ServiceConfig.getSolrUpdateUrl());
            throw new InternalServiceException(e);
        }
    }

    /**
     * Update the final {@code SolrIndexResponse} with the content from the single {@code individualSolrResponse}.
     * The updated {@code SolrIndexResponse} is used as the response for the endpoint
     * {@link dk.kb.datahandler.api.v1.impl.DsDatahandlerApiServiceImpl#indexSolr(String, TypeDto)}. This
     * updated response contains information on the amount of documents that have been indexed in total and not just
     * during the last batch of the stream.
     *
     * @param individualSolrResponse a string representation of a JSON solr response returned when indexing a batch of
     *                               documents. Eg:
     * <pre>
     * {"responseHeader": {
     *   "rf":1,
     *   "status":0,
     *   "QTime":1348}}
     *</pre>
     * @param finalResponse         containing the {@code rf} value from the latest added {@code individualSolrResponse},
     *                              the {@code status} value from the latest added {@code individualSolrResponse}
     *                              the combined {@code QTime} for all added response headers and the total amount
     *                              of documents indexed.
     * @param documents             The total amount of documents indexed.
     */
     public static void updateFinalResponse(String individualSolrResponse, SolrIndexResponse finalResponse,
                                            Long documents) {
        SolrResponseHeader currentResponseHeader = new SolrResponseHeader(individualSolrResponse);

        finalResponse.setLastSolrResponseHeader(currentResponseHeader);
        finalResponse.setAllDocumentsIndexed(documents);
        finalResponse.incrementCombinedQTime(currentResponseHeader.getqTime());
    }

    /**
     * Convert a solr index response to a string representing a JSON structure.
     *
     * @param solrIndexResponse
     * @return a string representing a JSON structure
     */
    public static String solrIndexObjectAsJSON(SolrIndexResponse solrIndexResponse) {
        ObjectWriter objectWriter = new ObjectMapper().writer().withDefaultPrettyPrinter();
        String result = "";

        try {
            result = objectWriter.writeValueAsString(solrIndexResponse);
        } catch (JsonProcessingException e) {
            log.warn("An error occurred when trying to convert a response from solr to JSON. Indexing has not been affected ");
        }

        return result;
    }


    /**
     * Tracks whether a suggest index build is currently running in the background.
     * Used to prevent {@link #buildSuggestIndex()} from starting a second build
     * while one is already in progress.
     * <p>
     * Declared {@code volatile} so that when the background build thread updates
     * this flag (e.g. sets it back to {@code false} when the build finishes),
     * that change is immediately visible to other threads. Without {@code volatile},
     * a thread could keep reading a stale, cached value and incorrectly think a
     * build is still running (or not running) after the actual state has changed.
     */
    public static synchronized void buildSuggestIndex() {
        if (suggestIndexBuildRunning) {
            log.info("Suggest index build already in progress, skipping this request.");
            return;
        }
        suggestIndexBuildRunning = true;
        JobDto jobDto = DsDatahandlerFacade.startJob(TypeDto.FULL, CategoryDto.SOLR_BUILD_SUGGEST, "", null, DsDatahandlerApiServiceImpl.getCurrentUsername());
        
        Thread thread = new Thread(() -> {
            try {
                String solrUrl = ServiceConfig.getSolrWriteCollectionUrl();
                try (SolrClient solrClient = new HttpJdkSolrClient.Builder(solrUrl)
                        .withRequestTimeout(24, TimeUnit.HOURS) // 24 hour is overkill, should be enough
                        .build()) {
                    SolrQuery query = new SolrQuery();
                    query.setRequestHandler("/suggest");
                    query.set("suggest.build", "true");
                    log.info("Starts building suggest index by querying '{}' with this request: '{}'.", solrUrl, query);

                    solrClient.query(query);
                    log.info("Suggest index build completed.");
                    DsDatahandlerFacade.updateJob(jobDto, JobStatusDto.COMPLETED, null, OffsetDateTime.now(ZoneOffset.UTC), null, null); 
                }
            } catch (Exception e) {
                log.warn("1 Hour was not enough to build suggest index. This is not expected", e);
                DsDatahandlerFacade.updateJob(jobDto, JobStatusDto.FAILED, null, OffsetDateTime.now(ZoneOffset.UTC), null, null); 
            } finally {
                suggestIndexBuildRunning = false;
            }
        }, "suggest-index-builder");
        thread.setDaemon(true);
        thread.start();
    }
}
