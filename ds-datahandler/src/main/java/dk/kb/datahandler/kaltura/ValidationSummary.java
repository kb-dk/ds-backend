package dk.kb.datahandler.kaltura;

/**
 * Counts the records whose kaltura_id was cleared or marked with an error by {@link KalturaValidationJob} (or would
 * be in a dry run), split by the reason. Also counts the entries that had to be confirmed with a media.get fallback
 * lookup. Each record is logged by the job when it is handled, so only the counts are kept here.
 */
class ValidationSummary {
    private int notFound = 0;
    private int noContent = 0;
    private int markedError = 0;
    private int skipped = 0;
    private int fallbackLookups = 0;

    void addNotFound() {
        notFound++;
    }

    void addNoContent() {
        noContent++;
    }

    void addMarkedError() {
        markedError++;
    }

    /**
     * Count a record that was left unchanged because its entry is still being processed in Kaltura, or has a status
     * the job does not handle. Not part of {@link #size()}, as nothing was changed.
     */
    void addSkipped() {
        skipped++;
    }

    /**
     * Count an entry that was missing from the batch media.list result and had to be looked up with media.get.
     */
    void addFallbackLookup() {
        fallbackLookups++;
    }

    int size() {
        return notFound + noContent + markedError;
    }

    int getSkipped() {
        return skipped;
    }

    int getFallbackLookups() {
        return fallbackLookups;
    }

    @Override
    public String toString() {
        return "kaltura_id on " + size() + " records: " + notFound + " not found in Kaltura, " + noContent +
                " with no content, " + markedError + " in Kaltura error state. Skipped: " + skipped +
                ". Confirmed with media.get: " + fallbackLookups;
    }
}
