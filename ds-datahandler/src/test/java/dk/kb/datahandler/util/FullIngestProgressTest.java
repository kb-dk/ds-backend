package dk.kb.datahandler.util;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

public class FullIngestProgressTest {

    @Test
    void progress_whenWrittenAndDeleted_thenReadUntilDeleted() {
        String file = new File("target/").getAbsolutePath() + "/testOai.fullingest.txt";
        FullIngestProgress.deleteFile(file);
        assertNull(FullIngestProgress.read(file));

        OffsetDateTime runStart = OffsetDateTime.parse("2025-04-29T08:00:00Z");
        FullIngestProgress.write(file,
                new FullIngestProgress(OffsetDateTime.parse("2025-04-29T08:20:45.647Z"), runStart));
        FullIngestProgress.write(file, new FullIngestProgress(OffsetDateTime.parse("2025-04-30T00:00:00Z"), runStart));
        assertEquals(new FullIngestProgress(OffsetDateTime.parse("2025-04-30T00:00:00Z"), runStart),
                     FullIngestProgress.read(file));
        assertFalse(Files.exists(Paths.get(file + ".tmp")));

        FullIngestProgress.deleteFile(file);
        assertNull(FullIngestProgress.read(file));
    }
}
