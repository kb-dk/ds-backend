# ds-reporting: daily availability snapshot

## Context
The CopyDan report (ds-statistics) reconstructs availability after the fact from the ds-license audit log, patched with hardcoded special cases. That approach is fragile. From before 2027-01-01 we want to record what is *actually* searchable for "everybody", every day, so the 2027 report (DRA-3031) can be built on facts.

This adds a new jar module, `ds-reporting`, which handles everything except exposing the API and writing the job log:
- ds-reporting talks to ds-license, Solr and its own database, decides the snapshot date, and owns all checks and storage;
- ds-datahandler only exposes the endpoint, reads config, and starts and finishes the job in its job log.

The aim is that ds-reporting can later be extracted as a standalone service without changing its logic: only the thin datahandler layer would be replaced.

`scripts/fetch_ids.sh` defines what "available" means and was used as input. This document describes the implementation as built.

## Decisions (choice → chosen → why → rejected)

1. **Module shape**
   - **Chosen:** new Maven module `ds-reporting`, `<packaging>jar</packaging>`, parent `ds-parent`, listed in the root `pom.xml` before `ds-datahandler`. ds-datahandler depends on it as a plain jar, the same way it depends on `ds-kaltura`.
   - **Why:** ds-kaltura already proves this pattern in the repo, and it gives a clean seam for extracting ds-reporting later.
   - **Rejected:** a package inside ds-datahandler (no seam); a separate war now (one more deployment and one more trigger before 1 January).

2. **Boundary between the modules**
   - **Chosen:** ds-reporting exposes one class and one result record:
     ```java
     public record AvailabilitySnapshotResult(OffsetDateTime capturedAt, long recordCount, long added, long removed) {}
     public class AvailabilitySnapshotter {
         public AvailabilitySnapshotter(String licenseUrl, String solrQueryUrl,
                                        String dbUrl, String dbUser, String dbPassword) { … }
         public AvailabilitySnapshotResult snapshot(UUID jobId) throws … { … }
     }
     ```
   - **What stays in ds-reporting:**
     - the license input (presentationType `Search`, attribute `everybody=[yes]`, the same as `fetch_ids.sh` and ds-discover's `LicenseUtil.getLicenseQueryDto()`);
     - the snapshot time: now, in UTC;
     - the ds-license and Solr clients, the checks and the database transaction.
   - **What ds-datahandler does:** `startJob` → `new AvailabilitySnapshotter(config values)` → `snapshot(jobId)` → `updateJob(COMPLETED|FAILED)`, in `DsDatahandlerFacade.availabilitySnapshot()`.
   - **Why the config values are passed in:** ds-reporting does not depend on ds-datahandler's config system. A standalone service would read the same five values from its own config.
   - **Rejected:**
     - ds-datahandler building the license input or fetching the fq or ids (breaks the boundary);
     - a configurable license input (`reporting.availability.licenseInput`): the definition of "available" is the frontend's search user, which ds-discover also hardcodes. A config key would let the two drift apart.

3. **Config (read by ds-datahandler's `ServiceConfig`)**
   - `reporting.licenseUrl`: ds-license base URL (environment YAML).
   - `db_reporting.url`, `db_reporting.username`, `db_reporting.password`: the ds-reporting database. They go in the properties override file, like `db_p3reruns.*` and `db_p3summaries.*`.
   - The Solr URL reuses the existing `solr.queryUrl`. It must hit the same collection or alias as ds-discover; see the open points.
   - The getters read lazily, so a missing key only fails the snapshot job (logged as FAILED), not datahandler startup.

4. **Storage**
   - **Chosen:** Postgres periods only, in a **dedicated ds-reporting database**, separate from ds-datahandler's.
   - **Connection:** `PGSimpleDataSource`, one connection per run.
     - **Why no pool:** the job runs once a day.
     - **Why not `DriverManager`:** it often fails to find a JDBC driver packaged inside a Tomcat webapp.
   - **Migrations:** `ds-reporting/src/main/resources/db/migration/ds-reporting/V1__init.sql`, packaged as `ds-reporting-<version>-flyway.zip` (assembly `src/main/assembly/flyway.xml`), so ops apply them the way they apply the other modules' migrations.
   - **`job_id`:** a plain UUID pointing to ds-datahandler's `jobs.id`. No foreign key, because the tables are in different databases.
   - **Schema** (`V1__init.sql`):
     ```sql
     CREATE TABLE availability_snapshot_run (
         id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
         captured_at   TIMESTAMPTZ NOT NULL UNIQUE, -- when the export was taken; the periods change at this moment
         job_id        UUID        NOT NULL,   -- jobs.id in the ds-datahandler database, so no foreign key
         filter_query  TEXT        NOT NULL,   -- the fq exactly as used: what "available" meant then
         record_count  BIGINT      NOT NULL,
         added_count   BIGINT      NOT NULL,
         removed_count BIGINT      NOT NULL
     );
     CREATE TABLE availability_period (
         id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
         record_id     VARCHAR     NOT NULL,
         observed_from TIMESTAMPTZ NOT NULL,   -- captured_at of the first snapshot the id was in
         absent_from   TIMESTAMPTZ NULL,       -- captured_at of the first snapshot it was missing from; NULL = still present
         UNIQUE (record_id, observed_from)
     );
     CREATE UNIQUE INDEX availability_period_open ON availability_period (record_id) WHERE absent_from IS NULL;
     ```
   - **Row ids:** every row has its own UUID, generated by Postgres (`gen_random_uuid()` is built in from Postgres 13). Periods are linked to runs by timestamp, not by run id: `captured_at` is unique.
   - **Timestamps, not dates:** a period starts and ends at the `captured_at` of the snapshot, the moment the export was taken (just before the license call), in UTC.
   - **Observations, not exact changes:** `observed_from` and `absent_from` are snapshot times. The real change happened somewhere between the previous snapshot and the stored one; the previous one is the latest `captured_at` before it in `availability_snapshot_run`.
   - **Reconstructing a snapshot:** take its `captured_at` T from `availability_snapshot_run`, then `observed_from <= T AND (absent_from IS NULL OR absent_from > T)`. This gives the exact set 1:1.
   - **Risk you accept:** there is no file fail-safe. If a run fails and is not rerun, that moment is lost, and the next run attributes the changes to its own `captured_at`. The ds-reporting database's backup is the only copy, so ops must include it.

5. **Fetching the ids from Solr** (`AvailabilitySnapshotter.snapshot`, `ExportIdReader`)
   - **Chosen:** SolrJ `HttpJdkSolrClient`.
     - The request is a `QueryRequest` to `/export` with `q=*:*`, the fq, `fl=id` and `sort=id asc`, sent as POST because the fq is long.
     - The response is read with `InputStreamResponseParser("json")` and parsed with Jackson's streaming `JsonParser` in `ExportIdReader`, so the ~2.2M ids are never held in memory. `numFound` precedes `docs` in the response, so it is known before the first id.
     - With a streamed response SolrJ does not check the HTTP status, so the code checks `responseStatus` itself.
     - `/export` reports errors that happen mid-stream as a doc with an `EXCEPTION` field inside an HTTP 200 body. `ExportIdReader` fails on such a doc, on a doc without `id`, and on a stream that ends early.
   - **Why:** `/export` reads one searcher, so the set is a consistent point in time. `fetch_ids.sh` shows it works against prod, which means `id` has docValues.
   - **Rejected:** cursorMark paging on `/select` (commits during paging can skew the set); a separate `/select rows=0` for numFound (one extra call and a different point in time).

6. **Writing the periods** (`AvailabilitySnapshotter.apply`, one JDBC transaction per run)
   1. Fail if `availability_snapshot_run` already has a `captured_at` at or after this one.
   2. `CREATE TEMP TABLE staging (record_id VARCHAR PRIMARY KEY) ON COMMIT DROP`.
   3. Stream the ids into it with pgjdbc `COPY … FROM STDIN (FORMAT csv)` as they are parsed. CSV quoting means no id content can break the format.
   4. Run the checks (see 7).
   5. `UPDATE availability_period SET absent_from = :captured_at WHERE absent_from IS NULL AND record_id not in staging` → removed.
   6. `INSERT … SELECT record_id, :captured_at FROM staging WHERE no open period` → added. A record that comes back gets a new period.
   7. `INSERT availability_snapshot_run`, then commit. Any failure rolls back everything.
   - **Why:** either the whole snapshot is stored or none of it is. No cleanup path is needed.
   - **Rerun rule:** any number of runs per day is allowed, as long as each is later than the previous one; otherwise a period could end before it starts. Concurrent runs are blocked by the datahandler job log.
   - **Rejected:** batched INSERTs (slower for 2.2M rows); an in-memory diff in Java (~2.2M strings, around 300 MB).

7. **Checks (failing any of them fails the job and rolls back)**
   - **fq:** not blank and no `NoAccess`. ds-license answers a wrong input with a deny-all query, `(NoAccess:NoAccess)` or `id:NoAccess`, which would close every period.
   - **Count:** > 0, and equal to the response's `numFound`. This catches a truncated stream.
   - **No delta check:** a run is never refused for a large change in count. A wrong fq that still passes the fq checks closes those periods; this is reversed by reopening the periods closed on that date.

8. **Trigger, API and monitoring** (ds-datahandler)
   - New `Category` value `AVAILABILITY_SNAPSHOT` in `ds-datahandler-openapi_v1.yaml` (`enum`, `x-enum-varnames`, `x-enum-descriptions`), with Type `FULL`.
   - New endpoint `POST /reporting/availabilitySnapshot` (204), running synchronously in the request like `kalturaDeltaUpload`: `DsDatahandlerApiServiceImpl.availabilitySnapshot()` → `DsDatahandlerFacade.availabilitySnapshot()`.
   - `startJob` blocks parallel runs. `updateJob` records `COMPLETED` with `numberOfRecords=count` and message `added=X removed=Y`, or `FAILED` with the exception message, which is then rethrown.
   - Status is visible through the existing `/monitor/jobs`. No status endpoint and no cron script in the repo: other jobs have neither, and the trigger is ops-owned like theirs.
   - **Rejected:** a dedicated stale-status endpoint and wrapper script (a different monitoring path from every other job).

## Files
- **New module `ds-reporting/`:**
  - `pom.xml`: ds-shared, ds-license (`api` classifier, `*` exclusions), solr-solrj, postgresql, slf4j; tests with junit, Testcontainers Postgres and Flyway. Attaches the flyway zip.
  - `src/main/assembly/flyway.xml`
  - `src/main/resources/db/migration/ds-reporting/V1__init.sql`
  - `src/main/java/dk/kb/reporting/availability/AvailabilitySnapshotter.java`: license, export, checks and transaction
  - `src/main/java/dk/kb/reporting/availability/ExportIdReader.java`: streaming `/export` parser
  - `src/main/java/dk/kb/reporting/availability/AvailabilitySnapshotResult.java`
  - `src/test/java/dk/kb/reporting/availability/AvailabilitySnapshotterTest.java`, `ExportIdReaderTest.java`
- **Root `pom.xml`:** `<module>ds-reporting</module>` before ds-datahandler.
- **ds-datahandler:**
  - `pom.xml`: depends on ds-reporting
  - `config/ServiceConfig.java`: `getReportingLicenseUrl()`, `getReportingJdbcUrl()`, `getReportingDatabaseUsername()`, `getReportingDatabasePassword()`
  - `facade/DsDatahandlerFacade.java`: `availabilitySnapshot()`
  - `api/v1/impl/DsDatahandlerApiServiceImpl.java`
  - `src/main/openapi/ds-datahandler-openapi_v1.yaml`
  - `conf/ds-datahandler-environment.yaml.SAMPLE`: `reporting.licenseUrl`, with a note on the `db_reporting.*` keys
- **Local setup:**
  - `docker-compose.yml`: `postgres-reporting` (port 8094) and `flyway-reporting`, and ds-datahandler waits for the migration.
  - `conf/ds-datahandler/local/ds-datahandler-devel.template.yaml`: `db_reporting` and `reporting.licenseUrl`.
- `CHANGELOG.md`, under Unreleased.
- **Still to add by hand:** the variables `reporting_database`, `reporting_database_username`, `reporting_database_password` and `license_url` in `.env.template`, and the `db_reporting.*` keys in the properties override sample.
- **Ops task (outside the repo):** create the ds-reporting Postgres database and user, add it to DB backups, apply `ds-reporting-*-flyway.zip`, schedule a daily call to the endpoint at about 02:00 like the other jobs, and include `AVAILABILITY_SNAPSHOT` in the existing job monitoring.

## Verification
- **Done:**
  - **`AvailabilitySnapshotterTest`** (Testcontainers Postgres, AAA, runs ds-reporting's own Flyway migrations). It calls the package-private `apply(connection, capturedAt, jobId, fq, ids, numFound)` directly, so no Solr or ds-license is needed:
    - three days of changes, with each snapshot reconstructed exactly;
    - a second run the same day is stored;
    - a record that comes back gets a new period;
    - a run at or before the latest `captured_at` fails;
    - count ≠ numFound fails and writes nothing;
    - an empty export fails;
    - a blank fq or a `NoAccess` fq fails.
  - **`ExportIdReaderTest`:** a normal export, an `EXCEPTION` doc mid-stream, and a stream that is cut short.
  - The ds-datahandler tests (64) pass with the new dependency and endpoint. There is no test of `DsDatahandlerFacade.availabilitySnapshot()` itself.
- **Not done yet:**
  - **Local end-to-end** with `docker-compose up`: call `POST /reporting/availabilitySnapshot`. `/monitor/jobs?category=AVAILABILITY_SNAPSHOT` should show COMPLETED, a second call should also be COMPLETED, and `record_count` should equal the line count from `scripts/fetch_ids.sh` against the same Solr.
  - **Devel/stage:** a week of daily runs; break the license URL and confirm the job goes FAILED; reconstruct a snapshot and diff it against `fetch_ids.sh` output taken that day.

## Open points
- Does datahandler's `solr.queryUrl` point to the same alias the frontend searches through ds-discover? If not, add a `reporting.solrUrl` key.
- The license client needs Caffeine at runtime. ds-datahandler only gets it through `openapi-generator`, the same as ds-discover; removing that dependency would break the endpoint with `NoClassDefFoundError`.
- The license call uses `Service2ServiceRequest.httpCallWithOAuthToken`, so datahandler's service-to-service token must be accepted by ds-license in each environment.
- How docker-compose and ops currently create databases and apply flyway zips. The local compose setup mirrors datahandler's; the ops setup needs confirming.
- The HTTP request runs synchronously for a few minutes, so the timeout on ops' trigger must allow that.
- Legal (Louise) needs to accept that a missed run's changes are attributed to the next successful run.
