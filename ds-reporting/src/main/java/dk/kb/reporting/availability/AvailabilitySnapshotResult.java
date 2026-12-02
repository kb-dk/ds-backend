package dk.kb.reporting.availability;

import java.time.OffsetDateTime;

/**
 * Outcome of one availability snapshot.
 *
 * @param capturedAt  when the snapshot was taken; the periods change at this moment
 * @param recordCount number of records available then
 * @param added       records that became available since the previous snapshot
 * @param removed     records that stopped being available since the previous snapshot
 */
public record AvailabilitySnapshotResult(OffsetDateTime capturedAt, long recordCount, long added, long removed) {
}
