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
     * @param maxFailed the number of records whose GetRecord may fail before the ingest fails. 0 fails on the first.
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

    private void skipFailed(String identifier, Throwable cause) {
        failed.add(identifier);
        if (failed.size() > maxFailed) {
            throw new InternalServiceException("More than " + maxFailed + " OAI records could not be fetched, the last " +
                                               "was '" + identifier + "': " + cause.getMessage(), cause);
        }
        log.warn("OAI GetRecord of '{}' failed, skipping it ({} failed so far)", identifier, failed.size(), cause);
    }

    private OaiRecord countedGetRecord(String identifier) throws IOException {
        try {
            return oaiClient.getRecord(identifier);
        } finally {
            getRecordCalls.increment();
        }
    }

    // The target's filtering is in addToStorage(OaiResponse), so each record is wrapped in a response
    private void store(OaiRecord record) throws ServiceException {
        OaiResponse response = new OaiResponse();
        response.setRecords(new ArrayList<>(List.of(record)));
        filter.addToStorage(response);
    }

    /**
     * @return the number of records processed by the filter, including records it filtered out.
     */
    public int getProcessed() {
        return filter.getProcessed();
    }

    /**
     * @return the number of identifiers the OAI server did not know.
     */
    public int getNotFound() {
        return notFound;
    }

    /**
     * @return the identifiers whose GetRecord failed and that were skipped, in the order they were handled.
     */
    public List<String> getFailed() {
        return List.copyOf(failed);
    }

    /**
     * @return the number of GetRecord calls, including the ones that failed or found nothing.
     */
    public long getGetRecordCalls() {
        return getRecordCalls.sum();
    }

    /**
     * @return the number of calls to ds-storage made by the filter.
     */
    public int getStorageCalls() {
        return filter.getStorageCalls();
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
