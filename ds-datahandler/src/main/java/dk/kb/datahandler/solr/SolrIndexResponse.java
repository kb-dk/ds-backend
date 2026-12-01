package dk.kb.datahandler.solr;

import dk.kb.datahandler.model.v1.TypeDto;

/**
 * An object used to create a response for the API method:
 * {@link dk.kb.datahandler.api.v1.impl.DsDatahandlerApiServiceImpl#indexSolr(String, TypeDto)}.
 * This object is used to deliver information on the completed indexing done through the aforementioned method.
 * The object contains the following information:
 * <ul>
 *     <li>{@link SolrIndexResponse#combinedQTime}: The combined QTime value from all indexed {@link SolrResponseHeader}</li>
 *     <li>{@link SolrIndexResponse#allDocumentsIndexed}: The combined number of documents indexed through the
 *     {@link dk.kb.datahandler.api.v1.impl.DsDatahandlerApiServiceImpl#indexSolr(String, TypeDto)} call.</li>
 *     <li>{@link SolrIndexResponse#deletedRecords}: The number of records removed from the index.</li>
 *     <li>{@link SolrIndexResponse#failedRecords}: The number of records that could not be indexed and were
 *     skipped. A non-zero value means documents are missing from the index.</li>
 *     <li>{@link SolrIndexResponse#lastSolrResponseHeader}: The last solr response header added to the object. </li>
 * </ul>
 */
public class SolrIndexResponse {
    public SolrIndexResponse() {
    }

    private Long combinedQTime = 0L;
    private Long allDocumentsIndexed;
    private Long deletedRecords = 0L;
    private Long failedRecords = 0L;
    private SolrResponseHeader lastSolrResponseHeader;

    public SolrResponseHeader getLastSolrResponseHeader() {
        return lastSolrResponseHeader;
    }

    public void setLastSolrResponseHeader(SolrResponseHeader lastSolrResponseHeader) {
        this.lastSolrResponseHeader = lastSolrResponseHeader;
    }

    public Long getCombinedQTime() {
        return combinedQTime;
    }

    public void setCombinedQTime(Long combinedQTime) {
        this.combinedQTime = combinedQTime;
    }

    public Long getAllDocumentsIndexed() {
        return allDocumentsIndexed;
    }

    public void setAllDocumentsIndexed(Long allDocumentsIndexed) {
        this.allDocumentsIndexed = allDocumentsIndexed;
    }

    public Long getDeletedRecords() {
        return deletedRecords;
    }

    public void setDeletedRecords(Long deletedRecords) {
        this.deletedRecords = deletedRecords;
    }

    /** @return the number of records that were logged and skipped. Non-zero means documents are missing. */
    public Long getFailedRecords() {
        return failedRecords;
    }

    public void setFailedRecords(Long failedRecords) {
        this.failedRecords = failedRecords;
    }

    public void incrementCombinedQTime(Long combinedQTime){
        this.combinedQTime += combinedQTime;
    }

    public void incrementAllDocumentsIndexed(Long documentsIndexed){
        this.allDocumentsIndexed += documentsIndexed;
    }

    @Override
    public String toString() {
        return "SolrIndexResponse{" +
                "combinedQTime=" + combinedQTime +
                ", allDocumentsIndexed=" + allDocumentsIndexed +
                ", deletedRecords=" + deletedRecords +
                ", failedRecords=" + failedRecords +
                ", lastResponseHeader=" + "SolrResponseHeader{rf=" +
                                            lastSolrResponseHeader.getRf() +
                                        ", status=" + lastSolrResponseHeader.getStatus() +
                                        ", qTime=" + lastSolrResponseHeader.getqTime() +
                                        "}" +
                '}';
    }
}
