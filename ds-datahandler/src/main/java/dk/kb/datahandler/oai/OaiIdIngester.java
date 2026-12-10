package dk.kb.datahandler.oai;

import dk.kb.util.webservice.exception.InternalServiceException;
import dk.kb.util.webservice.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;

/**
 * Ingests records by OAI identifier: fetches them in parallel with GetRecord and adds them to ds-storage through the
 * target's {@link OaiResponseFilter}, in the order of the given identifiers. The filter is only called from the
 * calling thread.
 * <p>
 * A record whose GetRecord fails is skipped and listed in {@link #getFailed()}, so one bad record does not stop the
 * ingest. Once more than {@code maxFailed} records have failed, the ingest fails, as that points to a problem with the
 * OAI server rather than with single records. A failure to store a record always fails the ingest.
 * <p>
 * Not thread safe. Close it to stop the fetch threads.
 */
public class OaiIdIngester implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(OaiIdIngester.class);

    private final OaiHarvestClient oaiClient;
    private final OaiResponseFilter filter;
    private final ExecutorService executor;
    private final int maxFailed;
    private int notFound = 0;
    private final List<String> failed = new ArrayList<>();
    // GetRecord calls, counted on the fetch threads
    private final LongAdder getRecordCalls = new LongAdder();

    /**
     * Create an ingester and its fetch threads.
     *
     * @param oaiClient the client for OAI GetRecord.
     * @param filter    the target's filter, which stores the records in ds-storage.
     * @param parallel  the number of GetRecord calls at a time.
     * @param maxFailed the number of records whose GetRecord may fail before the ingest fails. 0 fails on the first.
     * @throws IllegalArgumentException if {@code maxFailed} is negative or {@code parallel} is less than 1.
     */
    public OaiIdIngester(OaiHarvestClient oaiClient, OaiResponseFilter filter, int parallel, int maxFailed) {
        if (maxFailed < 0) {
            throw new IllegalArgumentException("maxFailed must not be negative, was " + maxFailed);
        }
        this.oaiClient = oaiClient;
        this.filter = filter;
        this.maxFailed = maxFailed;
        this.executor = Executors.newFixedThreadPool(parallel);
    }

    /**
     * Fetch and store the records. Returns when all records have been handled.
     *
     * @param identifiers OAI identifiers, e.g. {@code oai:io:<uuid>} for Preservica.
     * @throws ServiceException if a record could not be stored, or more than {@code maxFailed} records could not be
     *                          fetched. Records before it in the list may have been stored.
     */
    public void ingest(List<String> identifiers) throws ServiceException {
        List<Future<OaiRecord>> futures = new ArrayList<>(identifiers.size());
        for (String identifier : identifiers) {
            futures.add(executor.submit(() -> countedGetRecord(identifier)));
        }

        try {
            for (int i = 0; i < futures.size(); i++) {
                OaiRecord record;
                try {
                    record = futures.get(i).get();
                } catch (ExecutionException e) {
                    skipFailed(identifiers.get(i), e.getCause());
                    continue;
                }
                if (record == null) {
                    notFound++;
                    log.info("OAI record '{}' does not exist, skipping it", identifiers.get(i));
                    continue;
                }
                store(record);
            }
        } catch (InterruptedException e) {
            futures.forEach(future -> future.cancel(true));
            Thread.currentThread().interrupt();
            throw new InternalServiceException("Interrupted while fetching OAI records", e);
        } catch (RuntimeException e) {
            futures.forEach(future -> future.cancel(true));
            throw e;
        }
    }

    /**
     * Record a failed GetRecord and skip the record.
     *
     * @param identifier the OAI identifier of the record.
     * @param cause      why GetRecord failed.
     * @throws InternalServiceException if more than {@code maxFailed} records have now failed.
     */
    private void skipFailed(String identifier, Throwable cause) {
        failed.add(identifier);
        if (failed.size() > maxFailed) {
            throw new InternalServiceException("More than " + maxFailed + " OAI records could not be fetched, the last " +
                                               "was '" + identifier + "': " + cause.getMessage(), cause);
        }
        log.warn("OAI GetRecord of '{}' failed, skipping it ({} failed so far)", identifier, failed.size(), cause);
    }

    /**
     * GetRecord, counted in {@link #getGetRecordCalls()}. Runs on a fetch thread.
     *
     * @param identifier the OAI identifier of the record.
     * @return the record, or null if the OAI server does not know it.
     * @throws IOException if the request fails.
     */
    private OaiRecord countedGetRecord(String identifier) throws IOException {
        try {
            return oaiClient.getRecord(identifier);
        } finally {
            getRecordCalls.increment();
        }
    }

    /**
     * Store one record through the target's filter. The filtering is in {@code addToStorage(OaiResponse)}, so the
     * record is wrapped in a response.
     *
     * @param record the record to store.
     * @throws ServiceException if ds-storage rejects the record.
     */
    private void store(OaiRecord record) throws ServiceException {
        OaiResponse response = new OaiResponse();
        response.setRecords(new ArrayList<>(List.of(record)));
        filter.addToStorage(response);
    }

    /**
     * Number of records handled by the filter.
     *
     * @return the number of records processed by the filter, including records it filtered out.
     */
    public int getProcessed() {
        return filter.getProcessed();
    }

    /**
     * Number of records not found.
     *
     * @return the number of identifiers the OAI server did not know.
     */
    public int getNotFound() {
        return notFound;
    }

    /**
     * The skipped records, so they can be ingested again.
     *
     * @return the identifiers whose GetRecord failed and that were skipped, in the order they were handled.
     */
    public List<String> getFailed() {
        return List.copyOf(failed);
    }

    /**
     * Number of GetRecord calls.
     *
     * @return the number of GetRecord calls, including the ones that failed or found nothing.
     */
    public long getGetRecordCalls() {
        return getRecordCalls.sum();
    }

    /**
     * Number of ds-storage calls.
     *
     * @return the number of calls to ds-storage made by the filter.
     */
    public int getStorageCalls() {
        return filter.getStorageCalls();
    }

    /**
     * Stop the fetch threads, interrupting GetRecord calls in progress.
     */
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
