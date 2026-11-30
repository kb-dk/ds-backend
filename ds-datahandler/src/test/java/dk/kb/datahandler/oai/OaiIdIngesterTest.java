package dk.kb.datahandler.oai;

import dk.kb.util.webservice.exception.InternalServiceException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class OaiIdIngesterTest {

    private static class RecordingFilter extends OaiResponseFilter {
        final List<String> stored = new ArrayList<>();

        RecordingFilter() {
            super("test", null);
        }

        @Override
        public void addToStorage(OaiResponse response) {
            response.getRecords().forEach(record -> stored.add(record.getId()));
            processed += response.getRecords().size();
        }
    }

    private static OaiRecord record(String identifier) {
        OaiRecord record = new OaiRecord();
        record.setId(identifier);
        return record;
    }

    private interface Fetch {
        OaiRecord getRecord(String identifier) throws IOException;
    }

    private static OaiHarvestClient client(Fetch fetch) {
        return new OaiHarvestClient(null, null) {
            @Override
            public OaiRecord getRecord(String identifier) throws IOException {
                return fetch.getRecord(identifier);
            }
        };
    }

    private static List<String> identifiers(int count) {
        return IntStream.range(0, count).mapToObj(i -> "oai:io:" + i).toList();
    }

    @Test
    public void ingest_whenSeveralRecords_thenStoredInOrder() {
        RecordingFilter filter = new RecordingFilter();
        List<String> identifiers = identifiers(50);

        try (OaiIdIngester ingester = new OaiIdIngester(client(OaiIdIngesterTest::record), filter, 4, 0)) {
            ingester.ingest(identifiers);

            assertEquals(identifiers.size(), ingester.getProcessed());
            assertEquals(0, ingester.getNotFound());
            assertEquals(identifiers.size(), ingester.getGetRecordCalls());
        }
        assertEquals(identifiers, filter.stored);
    }

    @Test
    public void ingest_whenRecordDoesNotExist_thenCountedAndSkipped() {
        RecordingFilter filter = new RecordingFilter();

        try (OaiIdIngester ingester = new OaiIdIngester(
                client(identifier -> identifier.equals("oai:io:1") ? null : record(identifier)), filter, 2, 0)) {
            ingester.ingest(identifiers(3));
            ingester.ingest(identifiers(2));

            assertEquals(3, ingester.getProcessed());
            assertEquals(2, ingester.getNotFound());
            assertEquals(5, ingester.getGetRecordCalls());
        }
        assertEquals(List.of("oai:io:0", "oai:io:2", "oai:io:0"), filter.stored);
    }

    private static OaiHarvestClient failingOn(String... failing) {
        List<String> failingIds = List.of(failing);
        return client(identifier -> {
            if (failingIds.contains(identifier)) {
                throw new IOException("Server unavailable");
            }
            return record(identifier);
        });
    }

    @Test
    public void ingest_whenFetchFailsWithinLimit_thenSkippedAndListed() {
        RecordingFilter filter = new RecordingFilter();

        try (OaiIdIngester ingester = new OaiIdIngester(failingOn("oai:io:1", "oai:io:3"), filter, 2, 2)) {
            ingester.ingest(identifiers(5));

            assertEquals(List.of("oai:io:1", "oai:io:3"), ingester.getFailed());
            assertEquals(3, ingester.getProcessed());
            assertEquals(5, ingester.getGetRecordCalls());
        }
        assertEquals(List.of("oai:io:0", "oai:io:2", "oai:io:4"), filter.stored);
    }

    @Test
    public void ingest_whenFetchFailuresExceedLimit_thenThrowsAfterStoringEarlierRecords() {
        RecordingFilter filter = new RecordingFilter();

        try (OaiIdIngester ingester = new OaiIdIngester(failingOn("oai:io:1", "oai:io:3"), filter, 2, 1)) {
            InternalServiceException e = assertThrows(InternalServiceException.class,
                                                      () -> ingester.ingest(identifiers(10)));
            assertEquals(IOException.class, e.getCause().getClass());
            assertTrue(e.getMessage().contains("oai:io:3"), e.getMessage());
            assertEquals(List.of("oai:io:1", "oai:io:3"), ingester.getFailed());
        }
        assertEquals(List.of("oai:io:0", "oai:io:2"), filter.stored);
    }

    @Test
    public void ingest_whenLimitIsZero_thenFirstFailureThrows() {
        RecordingFilter filter = new RecordingFilter();

        try (OaiIdIngester ingester = new OaiIdIngester(client(identifier -> {
            throw new InternalServiceException("OAI GetRecord failed");
        }), filter, 2, 0)) {
            InternalServiceException e = assertThrows(InternalServiceException.class,
                                                      () -> ingester.ingest(identifiers(1)));
            assertEquals("OAI GetRecord failed", e.getCause().getMessage());
        }
        assertTrue(filter.stored.isEmpty());
    }

    @Test
    public void ingest_whenStoreFails_thenThrowsRegardlessOfLimit() {
        RecordingFilter filter = new RecordingFilter() {
            @Override
            public void addToStorage(OaiResponse response) {
                throw new InternalServiceException("ds-storage unavailable");
            }
        };

        try (OaiIdIngester ingester = new OaiIdIngester(client(OaiIdIngesterTest::record), filter, 2, 100)) {
            InternalServiceException e = assertThrows(InternalServiceException.class,
                                                      () -> ingester.ingest(identifiers(3)));
            assertEquals("ds-storage unavailable", e.getMessage());
            assertTrue(ingester.getFailed().isEmpty());
        }
    }
}
