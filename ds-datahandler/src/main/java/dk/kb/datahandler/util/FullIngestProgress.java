package dk.kb.datahandler.util;

import dk.kb.datahandler.config.ServiceConfig;
import dk.kb.datahandler.model.v1.OaiTargetDto;
import dk.kb.util.webservice.exception.InternalServiceException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * How far an unfinished full search ingest of an OAI target has come, stored in the timestamp folder as
 * {@code <target>.fullingest.txt} so a stopped run can be resumed.
 * <p>
 * Access is synchronized, since the file system is the persistence.
 *
 * @param updated  the {@code xip.updated} everything up to has been ingested; a resume continues from it.
 * @param runStart when the run that a resume continues was first started. A resume is a new call, so it must be
 *                 stored: it bounds the OAI datestamp the run sets when it completes.
 */
public record FullIngestProgress(OffsetDateTime updated, OffsetDateTime runStart) {

    /**
     * Load the stored progress of the target.
     *
     * @param oaiTarget the OAI target.
     * @return the progress of an unfinished full search ingest of the target, or null if none is in progress.
     * @throws InternalServiceException if the progress file cannot be read or parsed.
     */
    public static synchronized FullIngestProgress load(OaiTargetDto oaiTarget) {
        return read(fileName(oaiTarget));
    }

    /**
     * Store how far a full search ingest of the target has come, replacing any stored progress.
     *
     * @param oaiTarget the OAI target.
     * @param progress  the progress to store.
     * @throws InternalServiceException if the progress file cannot be written.
     */
    public static synchronized void save(OaiTargetDto oaiTarget, FullIngestProgress progress) {
        write(fileName(oaiTarget), progress);
    }

    /**
     * Remove the stored progress of the target, so the next full search ingest starts from the start.
     *
     * @param oaiTarget the OAI target.
     * @throws InternalServiceException if the progress file cannot be deleted.
     */
    public static synchronized void delete(OaiTargetDto oaiTarget) {
        deleteFile(fileName(oaiTarget));
    }

    /**
     * Read progress from a file: line 1 is {@code updated}, line 2 {@code runStart}.
     *
     * @param fileName the progress file.
     * @return the progress, or null if the file does not exist.
     * @throws InternalServiceException if the file cannot be read or parsed.
     */
    static FullIngestProgress read(String fileName) {
        Path path = Paths.get(fileName);
        if (!Files.exists(path)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            return new FullIngestProgress(OffsetDateTime.parse(lines.get(0).trim()),
                                          OffsetDateTime.parse(lines.get(1).trim()));
        } catch (IOException | DateTimeParseException | IndexOutOfBoundsException e) {
            throw new InternalServiceException("Could not read full ingest progress from file: " + fileName, e);
        }
    }

    /**
     * Write progress to a file. It is written to a temporary file and moved in place, so a run killed while writing
     * never leaves a partial file.
     *
     * @param fileName the progress file.
     * @param progress the progress to write.
     * @throws InternalServiceException if the file cannot be written.
     */
    // ISO_INSTANT always writes the seconds, where OffsetDateTime.toString() drops them when they are zero
    static void write(String fileName, FullIngestProgress progress) {
        Path tmp = Paths.get(fileName + ".tmp");
        String content = DateTimeFormatter.ISO_INSTANT.format(progress.updated()) + "\n" +
                         DateTimeFormatter.ISO_INSTANT.format(progress.runStart()) + "\n";
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            Files.move(tmp, Paths.get(fileName), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new InternalServiceException("Could not write full ingest progress to file: " + fileName, e);
        }
    }

    /**
     * Delete a progress file, if it exists.
     *
     * @param fileName the progress file.
     * @throws InternalServiceException if the file exists but cannot be deleted.
     */
    static void deleteFile(String fileName) {
        try {
            Files.deleteIfExists(Paths.get(fileName));
        } catch (IOException e) {
            throw new InternalServiceException("Could not delete full ingest progress file: " + fileName, e);
        }
    }

    /**
     * The progress file of a target.
     *
     * @param oaiTarget the OAI target.
     * @return {@code <timestamp folder>/<target name>.fullingest.txt}.
     */
    private static String fileName(OaiTargetDto oaiTarget) {
        return ServiceConfig.getOaiTimestampFolder() + "/" + oaiTarget.getName() + ".fullingest.txt";
    }
}
