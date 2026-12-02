package dk.kb.reporting.availability;

import dk.kb.shared.util.DatabaseUnitTestUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Testcontainers
class AvailabilitySnapshotterTest {
    private static final String SCHEMA = "availabilitysnapshottertest";
    private static final String FQ = "collection:dr";
    private static final OffsetDateTime DAY_1 = OffsetDateTime.of(2027, 1, 1, 1, 0, 0, 0, ZoneOffset.UTC);
    private static final OffsetDateTime DAY_2 = DAY_1.plusDays(1);
    private static final OffsetDateTime DAY_3 = DAY_1.plusDays(2);

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:13.23");

    private Connection connection;

    @BeforeEach
    void setUp() throws SQLException {
        String baseUrl = postgres.getJdbcUrl();
        String url = baseUrl + (baseUrl.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA;
        DatabaseUnitTestUtil.initializeFlyway(url, postgres.getUsername(), postgres.getPassword(), SCHEMA,
                "ds-reporting");
        connection = DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword());
    }

    @AfterEach
    void tearDown() throws SQLException {
        connection.close();
    }

    @Test
    void apply_whenIdsChangeOverDays_thenEachSnapshotCanBeReconstructed() throws SQLException {
        // Arrange
        List<String> day1 = List.of("a", "b", "c");
        List<String> day2 = List.of("a", "c", "d");
        List<String> day3 = List.of("a", "b", "c", "d");

        // Act
        AvailabilitySnapshotResult result1 = AvailabilitySnapshotter.apply(
                connection, DAY_1, UUID.randomUUID(), FQ, day1.iterator(), day1.size());
        AvailabilitySnapshotResult result2 = AvailabilitySnapshotter.apply(
                connection, DAY_2, UUID.randomUUID(), FQ, day2.iterator(), day2.size());
        AvailabilitySnapshotResult result3 = AvailabilitySnapshotter.apply(
                connection, DAY_3, UUID.randomUUID(), FQ, day3.iterator(), day3.size());

        // Assert
        assertEquals(new AvailabilitySnapshotResult(DAY_1, 3, 3, 0), result1);
        assertEquals(new AvailabilitySnapshotResult(DAY_2, 3, 1, 1), result2);
        assertEquals(new AvailabilitySnapshotResult(DAY_3, 4, 1, 0), result3);
        assertEquals(Set.copyOf(day1), availableAt(DAY_1));
        assertEquals(Set.copyOf(day2), availableAt(DAY_2));
        assertEquals(Set.copyOf(day3), availableAt(DAY_3));
        // "b" came back on day 3, which is a new period rather than a reopened one.
        assertEquals(2, count("SELECT count(*) FROM availability_period WHERE record_id = 'b'"));
    }

    @Test
    void apply_whenRunAgainLaterTheSameDay_thenStoresBoth() throws SQLException {
        // Arrange
        AvailabilitySnapshotter.apply(connection, DAY_1, UUID.randomUUID(), FQ, List.of("a").iterator(), 1);

        // Act
        AvailabilitySnapshotResult result = AvailabilitySnapshotter.apply(
                connection, DAY_1.plusHours(3), UUID.randomUUID(), FQ, List.of("b").iterator(), 1);

        // Assert
        assertEquals(new AvailabilitySnapshotResult(DAY_1.plusHours(3), 1, 1, 1), result);
        assertEquals(Set.of("a"), availableAt(DAY_1.plusHours(1)));
        assertEquals(Set.of("b"), availableAt(DAY_1.plusHours(3)));
    }

    @Test
    void apply_whenNotAfterLatestSnapshot_thenFails() throws SQLException {
        // Arrange
        List<String> ids = List.of("a");
        AvailabilitySnapshotter.apply(connection, DAY_2, UUID.randomUUID(), FQ, ids.iterator(), 1);

        // Act & Assert
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.apply(
                connection, DAY_2, UUID.randomUUID(), FQ, ids.iterator(), 1));
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.apply(
                connection, DAY_1, UUID.randomUUID(), FQ, ids.iterator(), 1));
    }

    @Test
    void apply_whenCountDiffersFromNumFound_thenFailsAndWritesNothing() throws SQLException {
        // Arrange
        AvailabilitySnapshotter.apply(connection, DAY_1, UUID.randomUUID(), FQ, List.of("a", "b").iterator(), 2);
        List<String> truncated = List.of("a");

        // Act & Assert
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.apply(
                connection, DAY_2, UUID.randomUUID(), FQ, truncated.iterator(), 2));
        assertEquals(Set.of("a", "b"), availableAt(DAY_2));
        assertEquals(1, count("SELECT count(*) FROM availability_snapshot_run"));
    }

    @Test
    void apply_whenExportIsEmpty_thenFails() {
        // Act & Assert
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.apply(
                connection, DAY_1, UUID.randomUUID(), FQ, List.<String>of().iterator(), 0));
    }

    @Test
    void checkFilterQuery_whenDenyAllOrBlank_thenFails() {
        // Act & Assert
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.checkFilterQuery("(NoAccess:NoAccess)"));
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.checkFilterQuery(" "));
        assertThrows(IllegalStateException.class, () -> AvailabilitySnapshotter.checkFilterQuery(null));
    }

    private Set<String> availableAt(OffsetDateTime moment) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT record_id FROM availability_period "
                        + "WHERE observed_from <= ? AND (absent_from IS NULL OR absent_from > ?)")) {
            statement.setObject(1, moment);
            statement.setObject(2, moment);
            Set<String> ids = new HashSet<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    ids.add(rows.getString(1));
                }
            }
            return ids;
        }
    }

    private long count(String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
