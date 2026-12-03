package dk.kb.reporting.availability;

import dk.kb.license.model.v1.GetUserQueryInputDto;
import dk.kb.license.model.v1.UserObjAttributeDto;
import dk.kb.license.util.DsLicenseClient;
import dk.kb.util.webservice.exception.ServiceException;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.apache.solr.client.solrj.impl.InputStreamResponseParser;
import org.apache.solr.client.solrj.request.QueryRequest;
import org.apache.solr.common.params.ModifiableSolrParams;
import org.apache.solr.common.util.NamedList;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyIn;
import org.postgresql.ds.PGSimpleDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Records which records are available ("everybody" can find them) at the moment of a snapshot.
 * Available means: returned by Solr {@code /export} with the filter query ds-license gives for the configured user
 * input. The result is kept as periods in the ds-reporting database, so only the daily changes are written.
 */
public class AvailabilitySnapshotter {
    private static final Logger log = LoggerFactory.getLogger(AvailabilitySnapshotter.class);
    private static final int COPY_BUFFER_CHARS = 1 << 20;

    private final DsLicenseClient licenseClient;
    private final String solrQueryUrl;
    private final PGSimpleDataSource dataSource = new PGSimpleDataSource();

    public AvailabilitySnapshotter(String licenseUrl, String solrQueryUrl, String dbUrl, String dbUser,
                                   String dbPassword) {
        this.licenseClient = new DsLicenseClient(licenseUrl, DsLicenseClient.CACHE_ID_COUNT_DEFAULT,
                DsLicenseClient.CACHE_ID_MS_DEFAULT);
        this.solrQueryUrl = solrQueryUrl;
        dataSource.setURL(dbUrl);
        dataSource.setUser(dbUser);
        dataSource.setPassword(dbPassword);
    }

    /**
     * Fetches the ids available now and records them at the current time (UTC). Either the whole snapshot is stored
     * or nothing is. A past moment cannot be captured after the fact.
     *
     * @param jobId the job running this snapshot, stored for traceability
     */
    public AvailabilitySnapshotResult snapshot(UUID jobId)
            throws ServiceException, SolrServerException, IOException, SQLException {
        // The moment the export is taken: periods start and end here.
        OffsetDateTime capturedAt = OffsetDateTime.now(ZoneOffset.UTC);
        String filterQuery = licenseClient.getUserLicenseQuery(everybodySearchLicenseInput()).getFilterQuery();
        checkFilterQuery(filterQuery);
        log.info("Availability snapshot at {} with filter query: {}", capturedAt, filterQuery);

        ModifiableSolrParams params = new ModifiableSolrParams();
        params.set("q", "*:*");
        params.set("fq", filterQuery);
        params.set("fl", "id");
        params.set("sort", "id asc");
        // POST because the filter query is too long for a URL.
        QueryRequest request = new QueryRequest(params, SolrRequest.METHOD.POST);
        request.setPath("/export");
        request.setResponseParser(new InputStreamResponseParser("json"));

        try (SolrClient solr = new HttpJdkSolrClient.Builder(solrQueryUrl).build();
             Connection connection = dataSource.getConnection()) {
            NamedList<Object> response = solr.request(request);
            try (InputStream body = (InputStream) response.get("stream")) {
                // A streamed response is handed over as is, so HTTP errors are not thrown by SolrJ.
                Integer status = (Integer) response.get("responseStatus");
                if (status == null || status != 200) {
                    throw new IOException("Solr export returned HTTP " + status + ": "
                            + new String(body.readNBytes(2000), UTF_8));
                }
                try (ExportIdReader ids = new ExportIdReader(body)) {
                    AvailabilitySnapshotResult result =
                            apply(connection, capturedAt, jobId, filterQuery, ids, ids.numFound());
                    log.info("Availability snapshot done: {}", result);
                    return result;
                }
            }
        }
    }

    /**
     * The user the public frontend searches as, same as {@code LicenseUtil.getLicenseQueryDto()} in ds-discover.
     * "Available" means available to this user.
     */
    private static GetUserQueryInputDto everybodySearchLicenseInput() {
        UserObjAttributeDto everybody = new UserObjAttributeDto();
        everybody.setAttribute("everybody");
        everybody.setValues(new ArrayList<>(List.of("yes")));
        GetUserQueryInputDto input = new GetUserQueryInputDto();
        input.setPresentationType("Search");
        input.setAttributes(new ArrayList<>(List.of(everybody)));
        return input;
    }

    /**
     * ds-license answers a wrong input with a deny-all query ({@code NoAccess}), which would close every period.
     */
    static void checkFilterQuery(String filterQuery) {
        if (filterQuery == null || filterQuery.isBlank() || filterQuery.contains("NoAccess")) {
            throw new IllegalStateException("ds-license returned no usable filter query: '" + filterQuery + "'");
        }
    }

    /**
     * Updates the periods from the ids available at {@code capturedAt}, in one transaction.
     * Ids no longer available get their open period closed, newly available ids get a new open period, both at
     * {@code capturedAt}.
     */
    static AvailabilitySnapshotResult apply(Connection connection, OffsetDateTime capturedAt, UUID jobId,
                                            String filterQuery, Iterator<String> ids, long numFound)
            throws SQLException {
        connection.setAutoCommit(false);
        try {
            checkAfterLatestSnapshot(connection, capturedAt);
            // TODO: Is it even possible to do this in PROD. With the READ-ONLY environment.
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TEMP TABLE staging (record_id VARCHAR PRIMARY KEY) ON COMMIT DROP");
            }
            long count = copyToStaging(connection, ids);
            if (count == 0) {
                throw new IllegalStateException("Solr export returned no ids");
            }
            if (count != numFound) {
                throw new IllegalStateException(
                        "Solr export returned " + count + " ids but reported numFound=" + numFound);
            }

            long removed;
            try (PreparedStatement close = connection.prepareStatement(
                    "UPDATE availability_period p SET absent_from = ? WHERE p.absent_from IS NULL "
                            + "AND NOT EXISTS (SELECT 1 FROM staging s WHERE s.record_id = p.record_id)")) {
                close.setObject(1, capturedAt);
                removed = close.executeUpdate();
            }
            long added;
            try (PreparedStatement open = connection.prepareStatement(
                    "INSERT INTO availability_period (record_id, observed_from) SELECT s.record_id, ? "
                            + "FROM staging s WHERE NOT EXISTS (SELECT 1 FROM availability_period p "
                            + "WHERE p.record_id = s.record_id AND p.absent_from IS NULL)")) {
                open.setObject(1, capturedAt);
                added = open.executeUpdate();
            }
            try (PreparedStatement run = connection.prepareStatement(
                    "INSERT INTO availability_snapshot_run (captured_at, job_id, filter_query, "
                            + "record_count, added_count, removed_count) VALUES (?, ?, ?, ?, ?, ?)")) {
                run.setObject(1, capturedAt);
                run.setObject(2, jobId);
                run.setString(3, filterQuery);
                run.setLong(4, count);
                run.setLong(5, added);
                run.setLong(6, removed);
                run.executeUpdate();
            }
            connection.commit();
            return new AvailabilitySnapshotResult(capturedAt, count, added, removed);
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }
    }

    /**
     * Snapshots must be stored in time order, otherwise a period could end before it starts (e.g. a clock set back).
     */
    private static void checkAfterLatestSnapshot(Connection connection, OffsetDateTime capturedAt)
            throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet latest = statement.executeQuery("SELECT max(captured_at) FROM availability_snapshot_run")) {
            latest.next();
            OffsetDateTime latestCapturedAt = latest.getObject(1, OffsetDateTime.class);
            if (latestCapturedAt != null && !latestCapturedAt.isBefore(capturedAt)) {
                throw new IllegalStateException("Latest availability snapshot is at " + latestCapturedAt
                        + ", cannot snapshot at " + capturedAt);
            }
        }
    }

    /**
     * Streams the ids into the staging table with COPY, as CSV so no id content can break the format.
     *
     * @return the number of ids copied.
     */
    private static long copyToStaging(Connection connection, Iterator<String> ids) throws SQLException {
        CopyIn copy = connection.unwrap(PGConnection.class).getCopyAPI()
                .copyIn("COPY staging (record_id) FROM STDIN (FORMAT csv)");
        long count = 0;
        try {
            StringBuilder buffer = new StringBuilder();
            while (ids.hasNext()) {
                buffer.append('"').append(ids.next().replace("\"", "\"\"")).append("\"\n");
                count++;
                if (buffer.length() >= COPY_BUFFER_CHARS) {
                    writeToCopy(copy, buffer);
                }
            }
            writeToCopy(copy, buffer);
            copy.endCopy();
            return count;
        } finally {
            if (copy.isActive()) {
                copy.cancelCopy();
            }
        }
    }

    private static void writeToCopy(CopyIn copy, StringBuilder buffer) throws SQLException {
        byte[] bytes = buffer.toString().getBytes(UTF_8);
        copy.writeToCopy(bytes, 0, bytes.length);
        buffer.setLength(0);
    }
}
