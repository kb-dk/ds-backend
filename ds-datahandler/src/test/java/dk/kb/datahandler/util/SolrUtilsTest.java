package dk.kb.datahandler.util;

import dk.kb.datahandler.solr.RecordIndexResult;
import dk.kb.storage.model.v1.DsRecordMinimalDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SolrUtilsTest {

    private static String solrResponse(int qTime) {
        return "{\"responseHeader\":{\"rf\":1,\"status\":0,\"QTime\":" + qTime + "}}";
    }

    @Test
    void batchOutcomeSumsQTimeOfSuccessfulRecords() {
        List<DsRecordMinimalDto> records = List.of(
                new DsRecordMinimalDto().id("added"),
                new DsRecordMinimalDto().id("deleted").deleted(true),
                new DsRecordMinimalDto().id("failed"));
        List<RecordIndexResult> results = List.of(
                RecordIndexResult.success("added", solrResponse(3)),
                RecordIndexResult.success("deleted", solrResponse(4)),
                RecordIndexResult.solrFailed("failed", 400, "rejected"));

        SolrUtils.BatchOutcome batch = SolrUtils.BatchOutcome.of(records, results);

        assertEquals(7, batch.qTime);
        assertEquals(1, batch.indexed);
        assertEquals(1, batch.deleted);
        assertEquals(1, batch.failures.size());
    }
}
