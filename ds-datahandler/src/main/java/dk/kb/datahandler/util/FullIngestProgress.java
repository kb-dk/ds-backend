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
     * @return the progress of an unfinished full search ingest of the target, or null if none is in progress.
     */
    public static synchronized FullIngestProgress load(OaiTargetDto oaiTarget) {
        return read(fileName(oaiTarget));
    }

    /**
     * Stores how far a full search ingest of the target has come.
     */
    public static synchronized void save(OaiTargetDto oaiTarget, FullIngestProgress progress) {
        write(fileName(oaiTarget), progress);
    }

    /**
     * Removes the progress of the target, so the next full search ingest starts from the start.
     */
    public static synchronized void delete(OaiTargetDto oaiTarget) {
        deleteFile(fileName(oaiTarget));
    }

    // Line 1 is updated, line 2 runStart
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

    // Written to a temporary file and moved in place, so a run killed while writing never leaves a partial file.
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

    static void deleteFile(String fileName) {
        try {
            Files.deleteIfExists(Paths.get(fileName));
        } catch (IOException e) {
            throw new InternalServiceException("Could not delete full ingest progress file: " + fileName, e);
        }
    }

    private static String fileName(OaiTargetDto oaiTarget) {
        return ServiceConfig.getOaiTimestampFolder() + "/" + oaiTarget.getName() + ".fullingest.txt";
    }
}
