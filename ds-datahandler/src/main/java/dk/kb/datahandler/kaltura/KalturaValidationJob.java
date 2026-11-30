package dk.kb.datahandler.kaltura;

import com.kaltura.client.enums.EntryStatus;
import com.kaltura.client.types.APIException;
import dk.kb.datahandler.config.ServiceConfig;
import dk.kb.kaltura.client.DsKalturaClient;
import dk.kb.kaltura.client.DsKalturaClientBase;
import dk.kb.storage.model.v1.DsRecordMinimalDto;
import dk.kb.storage.model.v1.StreamErrorTypeDto;
import dk.kb.storage.util.DsStorageClient;
import dk.kb.util.webservice.exception.InternalServiceException;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * This class has a single public method to validate that kalturaId values registered on records in storage
 * still point to a valid Kaltura entry with status 'READY'.
 */
public class KalturaValidationJob {
    static DsKalturaClient kalturaClient = null;
    private static final Logger log = LoggerFactory.getLogger(KalturaValidationJob.class);
    // Origins with streams uploaded to Kaltura
    private static final List<String> ORIGINS = List.of("ds.tv", "ds.radio");
    // Entries still being processed by Kaltura, or waiting for a moderator. Left alone.
    private static final Set<EntryStatus> SKIPPED_STATUSES =
            Set.of(EntryStatus.IMPORT, EntryStatus.PRECONVERT, EntryStatus.PENDING, EntryStatus.MODERATE);

    /**
     * Start job that validates all records with a registered kalturaId.
     * Workflow:<br>
     * 1) For each origin, extract the minimal records from ds-storage in batches ordered by mTime. Storage is used
     * rather than Solr, so kalturaIds changed since the last index are seen. Only records with a kalturaId are
     * validated. Error markers (ERROR_*, e.g. ERROR_FILE_MISSING) stored as kalturaId are skipped, so markers are
     * never cleared.<br>
     * This is not a delta job. All records with a kalturaId must be (re)checked on every run, so mTime
     * always starts at 0.<br>
     * 2) Look up the entry status in Kaltura for the whole batch in a single media.list call. Kaltura paging is
     * not trusted, so entries missing from the batch result are confirmed one at a time with media.get.<br>
     * 3) Act on the entry status:<br>
     *
     *  - READY: nothing is done.<br>
     *  - IMPORT, PRECONVERT, PENDING, MODERATE: skipped. The entry is still being processed or is waiting for a
     *      moderator. Entries that never finish must be deleted manually in Kaltura; the next run then clears them.<br>
     *  - ERROR_CONVERTING, ERROR_IMPORTING, BLOCKED, SCAN_FAILURE, INFECTED: the entry is kept and the record's<br>
     *      kalturaId is set to the matching error marker (see {@link KalturaUtil#getStreamError}). The marker stops the
     *      record from being uploaded again.<br>
     * - NO_CONTENT: the Kaltura entry is deleted and the record's kalturaId is cleared (set to null).
     *      Not found in Kaltura: the record's kalturaId is cleared.
     *      Any other status: skipped with a warning, so a status unknown to this job never causes a delete.
     *      A cleared kalturaId makes the record eligible for upload again by KalturaDeltaUploadJob.<br>
     * 4) Each record that is cleared or marked is logged when it is handled. The counts per reason, and the number of
     * entries that had to be confirmed with media.get, are logged at the end.
     *
     * @param dryRun If true, no Kaltura entries are deleted and no kalturaIds are cleared in storage. What would
     *               have been done is only logged.
     * @return number of records where the kalturaId was cleared or marked, or would have been if dryRun
     * @throws InternalServiceException If fetching records from storage fails, or if a Kaltura/storage call for a
     *                                  record fails. Stop validating more.
     */
    public static int validateKalturaIds(boolean dryRun) throws InternalServiceException {
        ValidationSummary summary = new ValidationSummary();
        try {
            String dsStorageUrl = ServiceConfig.getDsStorageUrl();
            DsStorageClient storageClient = new DsStorageClient(dsStorageUrl);
            for (String origin : ORIGINS) {
                validateOrigin(storageClient, origin, dryRun, summary);
            }
        } finally {
            // Also log on failure, so the counts handled before the error are visible
            log.info("Kaltura validation summary. {} {}", dryRun ? "DRY RUN: would change" : "Changed", summary);
        }
        return summary.size();
    }

    /**
     * Validate all records in one origin, paging through storage by mTime in batches of
     * {@link DsKalturaClientBase#MAX_BATCH_SIZE}. Each batch's statuses are fetched from Kaltura in one call.
     *
     * @param summary Records that are (or would be) cleared or marked with an error are added to this.
     * @throws InternalServiceException If fetching records from storage or statuses from Kaltura fails, or if
     *                                  handling a record fails.
     */
    private static void validateOrigin(DsStorageClient storageClient, String origin, boolean dryRun,
                                       ValidationSummary summary) throws InternalServiceException {
        long mTimeFrom = 0; //Not a delta job. All records with a kalturaId must be checked every time.

        while (true) {
            List<DsRecordMinimalDto> records;
            try {
                records = fetchStorageRecords(storageClient, origin, mTimeFrom, DsKalturaClientBase.MAX_BATCH_SIZE);
            } catch (Exception e) {
                // Can not fetch more records. Stop validation
                String errorMessage = "Could not fetch more storage records for origin=" + origin + " from mTime=" + mTimeFrom;
                log.error(errorMessage);
                throw new InternalServiceException(errorMessage, e);
            }
            if (records.isEmpty()) {
                return;
            }

            List<DsRecordMinimalDto> recordsToValidate = records.stream()
                    .filter(KalturaValidationJob::canValidate)
                    .toList();
            Map<String, EntryStatus> kalturaBatchStatuses;
            try {
                kalturaBatchStatuses = getEntryStatuses(
                        recordsToValidate.stream().map(DsRecordMinimalDto::getKalturaId).toList());
            } catch (Exception e) {
                String message = "Error fetching Kaltura entry statuses for origin=" + origin +
                        " batch after mTime=" + mTimeFrom;
                log.error(message, e);
                throw new InternalServiceException(message, e);
            }

            for (DsRecordMinimalDto record : recordsToValidate) {
                validateRecord(storageClient, record.getId(), record.getReferenceId(), record.getKalturaId(),
                        kalturaBatchStatuses.get(record.getKalturaId()), dryRun, summary);
            }
            mTimeFrom = records.get(records.size() - 1).getmTime(); //Storage returns records with mTime after this
        }
    }

    /**
     * Validate a single record's kalturaId against Kaltura. See {@link #validateKalturaIds} for the action taken
     * for each entry status.
     *
     * @param batchStatus The status found for the kalturaId by the batch lookup, or null if it was not found.
     * @param dryRun      If true, nothing is deleted or cleared. The record is only added to the summary.
     * @param summary     Records that are (or would be) cleared or marked with an error are added to this.
     */
    static void validateRecord(DsStorageClient storageClient, String id, String fileId, String kalturaId,
                                  EntryStatus batchStatus, boolean dryRun, ValidationSummary summary) {
        try {
            EntryStatus status = batchStatus;
            if (status == null) {
                // Kaltura paging is not reliable, so confirm a missing entry with media.get before clearing.
                summary.addFallbackLookup();
                status = getEntryStatus(kalturaId);
            }
            if (status == EntryStatus.READY) {
                return; //Valid mapping. Nothing to do.
            }
            if (status != null && SKIPPED_STATUSES.contains(status)) { //Set.of does not allow contains(null)
                log.warn("Kaltura entry='{}' for id='{}' has status='{}'. Skipped.", kalturaId, id, status);
                summary.addSkipped();
                return;
            }

            String prefix = dryRun ? "DRY RUN :" : "";
            String verb = dryRun ? "Would" : "Going to";
            StreamErrorTypeDto streamError = KalturaUtil.getStreamError(status);
            if (streamError != null) { //Entry failed in Kaltura. Keep the entry and mark the record with the error.
                log.info("{}Kaltura entry='{}' for id='{}' has status='{}'. {} set kalturaId to '{}'.",
                        prefix, kalturaId, id, status, verb, streamError.getValue());
                if (!dryRun) {
                    storageClient.updateKalturaIdForRecord(fileId, streamError.getValue());
                }
                summary.addMarkedError();
            } else if (status == EntryStatus.NO_CONTENT) { //Entry exists in Kaltura but has no stream. Remove it.
                log.info("{}Kaltura entry='{}' for id='{}' has status='{}'. {} delete entry and clear kalturaId.",
                        prefix, kalturaId, id, status, verb);
                if (!dryRun) {
                    deleteStream(kalturaId);
                    storageClient.updateKalturaIdForRecord(fileId, null);
                }
                summary.addNoContent();
            } else if (status == null) {
                log.info("{}Kaltura entry='{}' for id='{}' does not exist in Kaltura. {} clear kalturaId.",
                        prefix, kalturaId, id, verb);
                if (!dryRun) {
                        storageClient.updateKalturaIdForRecord(fileId, null);
                }
                summary.addNotFound();
            } else { //Never delete on a status this job does not know
                log.warn("Kaltura entry='{}' for id='{}' has unhandled status='{}'. Skipped.", kalturaId, id, status);
                summary.addSkipped();
            }
        } catch (Exception e) {
            //Totally stop all validation if a single call fails. Change strategy if this does seem to happen sporadic
            //Validation job can be started again.
            String message = "Error validating kalturaId: " + kalturaId + " for id: " + id;
            log.error(message, e);
            throw new InternalServiceException(message, e);
        }
    }

    /**
     * True if the record has a kalturaId that can be looked up in Kaltura: not null, not blank, and not an error
     * marker (ERROR_*). Storage can hold a blank kalturaId. Kaltura can not look up a blank id, and the error would
     * stop the whole run. Records are changed by referenceId, so a record without one can not be fixed by this job.
     */
    private static boolean canValidate(DsRecordMinimalDto record) {
        String kalturaId = record.getKalturaId();
        if (StringUtils.isBlank(kalturaId) || kalturaId.startsWith("ERROR_")) {
            return false;
        }

        if (StringUtils.isBlank(record.getReferenceId())) {
            log.warn("Record id='{}' has kalturaId='{}' but no referenceId. Skipped.", record.getId(), kalturaId);
            return false;
        }
        return true;
    }

    /**
     * Fetch minimal records (id, mTime, referenceId, kalturaId) from storage. Records without a kalturaId are
     * included and must be filtered by the caller.
     *
     * @param origin    The origin to extract records for.
     * @param mTimeFrom Only extract records with mTime higher than this value.
     * @param batchSize Maximum number of records to extract.
     * @return The records ordered by mTime. Empty when there are no more records.
     */
    static List<DsRecordMinimalDto> fetchStorageRecords(DsStorageClient storageClient, String origin, long mTimeFrom,
                                                        int batchSize) {
        List<DsRecordMinimalDto> records = storageClient.getMinimalRecordsJson(origin, mTimeFrom, batchSize, false);
        log.debug("Loaded storage records for kaltura validation. origin={}, mTime={}, #records={}", origin, mTimeFrom, records.size());
        return records;
    }

    /**
     * Get the status of a batch of Kaltura entries with a single media.list call.
     *
     * @param kalturaEntryIds The internal kaltura entryIds. At most {@link DsKalturaClientBase#MAX_BATCH_SIZE}.
     * @return Map from entryId to status. Entries not found in Kaltura are absent from the map.
     * @throws APIException If API error
     */
    static Map<String, EntryStatus> getEntryStatuses(List<String> kalturaEntryIds) throws APIException {
        if (kalturaEntryIds.isEmpty()) { //A batch with only skipped records must not open a Kaltura session
            return Map.of();
        }
        initKalturaClient();
        return kalturaClient.getEntryStatuses(kalturaEntryIds);
    }

    /**
     * Get the status of a single Kaltura entry with media.get.
     *
     * @param kalturaEntryId The internal kaltura entryId
     * @return The status of the entry, or null if the entry does not exist in Kaltura.
     * @throws APIException If API error
     */
    static EntryStatus getEntryStatus(String kalturaEntryId) throws APIException {
        initKalturaClient();
        return kalturaClient.getEntryStatus(kalturaEntryId);
    }

    /**
     * Delete a stream in Kaltura.
     *
     * An entry that is already gone counts as deleted.
     *
     * @param kalturaEntryId The internal kaltura entryId
     * @throws APIException If Kaltura did not delete the entry. The caller must then keep the kalturaId, or the
     *                      entry is left in Kaltura with no record pointing at it.
     */
    static void deleteStream(String kalturaEntryId) throws APIException {
        initKalturaClient();
        kalturaClient.deleteEntry(kalturaEntryId);
    }

    /**
     * Initializes the client if not already initialized.
     *
     * @throws InternalServiceException If the client can not be created, e.g. because of missing configuration or
     *                                  invalid credentials.
     */
    static void initKalturaClient() {
        if (kalturaClient != null) {
            return; // already inititalised
        }
        try {
            kalturaClient = KalturaUtil.createKalturaClient();
        } catch (Exception e) {
            log.error("Could not instantiate DsKaltura client.", e);
            throw new InternalServiceException("Could not instantiate DsKaltura client", e);
        }
    }
}
