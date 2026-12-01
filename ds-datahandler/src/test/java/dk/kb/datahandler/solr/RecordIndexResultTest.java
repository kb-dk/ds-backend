package dk.kb.datahandler.solr;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The outcome reported for a single record: the record id, a status for ds-present and one for solr, and
 * the response behind a status that was not 200.
 */
class RecordIndexResultTest {

    private static final String RECORD_ID = "ds.radio:oai:du:a1b2c3";

    /** Both calls answered 200. No response is reported, and the solr response is kept for the bookkeeping. */
    @Test
    void successReportsNoFailure() {
        String solrResponse = "{\"responseHeader\":{\"rf\":1,\"status\":0,\"QTime\":3}}";

        RecordIndexResult result = RecordIndexResult.success(RECORD_ID, solrResponse);

        assertTrue(result.isSuccess());
        assertFalse(result.isPresentFailure());
        assertEquals(RECORD_ID, result.getRecordId());
        assertEquals(200, result.getPresentStatus());
        assertEquals(200, result.getSolrStatus());
        assertNull(result.getExceptionMessage());
        assertEquals(solrResponse, result.getSolrResponse());
    }

    /** ds-present failed, so solr was never called and its status stays NOT_CALLED. */
    @Test
    void presentFailureReportsTheResponseAndLeavesSolrUncalled() {
        String presentResponse = "XSLT transformation failed for " + RECORD_ID;

        RecordIndexResult result = RecordIndexResult.presentFailed(RECORD_ID, 500, presentResponse);

        assertFalse(result.isSuccess());
        assertTrue(result.isPresentFailure());
        assertEquals(500, result.getPresentStatus());
        assertEquals(RecordIndexResult.NOT_CALLED, result.getSolrStatus());
        assertEquals(presentResponse, result.getExceptionMessage());
        assertNull(result.getSolrResponse());
    }

    /** ds-present answered 200 and solr rejected the document, so this is not a ds-present failure. */
    @Test
    void solrFailureReportsTheResponseAndKeepsPresentAt200() {
        String solrResponse = "{\"error\":{\"msg\":\"unknown field 'titel'\",\"code\":400}}";

        RecordIndexResult result = RecordIndexResult.solrFailed(RECORD_ID, 400, solrResponse);

        assertFalse(result.isSuccess());
        assertFalse(result.isPresentFailure());
        assertEquals(200, result.getPresentStatus());
        assertEquals(400, result.getSolrStatus());
        assertEquals(solrResponse, result.getExceptionMessage());
        assertNull(result.getSolrResponse());
    }

    /** No response at all, typically a timeout. The exception is reported in place of a response. */
    @Test
    void noResponseIsReportedAsNotCalled() {
        RecordIndexResult result = RecordIndexResult.presentFailed(
                RECORD_ID, RecordIndexResult.NOT_CALLED, "java.net.SocketTimeoutException: Read timed out");

        assertFalse(result.isSuccess());
        assertTrue(result.isPresentFailure());
        assertEquals(RecordIndexResult.NOT_CALLED, result.getPresentStatus());
        assertEquals(RecordIndexResult.NOT_CALLED, result.getSolrStatus());
        assertTrue(result.getExceptionMessage().contains("SocketTimeoutException"));
    }
}
