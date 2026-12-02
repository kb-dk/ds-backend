package dk.kb.reporting.availability;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExportIdReaderTest {

    @Test
    void next_whenExportIsComplete_thenReturnsIdsInOrder() throws IOException {
        // Arrange
        InputStream export = json("{\"responseHeader\":{\"status\":0},"
                + "\"response\":{\"numFound\":2,\"docs\":[{\"id\":\"a\"},{\"id\":\"b\"}]}}");

        // Act
        List<String> ids = new ArrayList<>();
        long numFound;
        try (ExportIdReader reader = new ExportIdReader(export)) {
            numFound = reader.numFound();
            reader.forEachRemaining(ids::add);
        }

        // Assert
        assertEquals(2, numFound);
        assertEquals(List.of("a", "b"), ids);
    }

    @Test
    void next_whenExportFailsMidStream_thenThrows() throws IOException {
        // Arrange
        InputStream export = json("{\"response\":{\"numFound\":3,\"docs\":[{\"id\":\"a\"},"
                + "{\"EXCEPTION\":\"boom\",\"EOF\":true}]}}");

        // Act & Assert
        try (ExportIdReader reader = new ExportIdReader(export)) {
            assertThrows(UncheckedIOException.class, () -> reader.forEachRemaining(id -> { }));
        }
    }

    @Test
    void next_whenStreamIsCutShort_thenThrows() throws IOException {
        // Arrange
        InputStream export = json("{\"response\":{\"numFound\":3,\"docs\":[{\"id\":\"a\"},{\"id\":\"b\"}");

        // Act & Assert
        try (ExportIdReader reader = new ExportIdReader(export)) {
            assertThrows(UncheckedIOException.class, () -> reader.forEachRemaining(id -> { }));
        }
    }

    private static InputStream json(String json) {
        return new ByteArrayInputStream(json.getBytes(UTF_8));
    }
}
