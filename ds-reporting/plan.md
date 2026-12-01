# ds-reporting: daily availability snapshot

## Context
The CopyDan report (ds-statistics) reconstructs availability after the fact from the ds-license audit log, patched with hardcoded special cases. That approach is fragile. From before 2027-01-01 we want to record what is *actually* searchable for "everybody", every day, so the 2027 report (DRA-3031) can be built on facts.

This plan adds a new jar module, `ds-reporting`:
- ds-reporting talks to ds-license and Solr itself and owns the snapshot logic;
- ds-datahandler only starts the job, writes to the job log and passes in config.

The root `plan.md` and `scripts/fetch_ids.sh` were used as input; each choice is re-evaluated below.

## Decisions (choice → chosen → why → rejected)

1. **Module shape**
   - **Chosen:** new Maven module `ds-reporting`, `<packaging>jar</packaging>`, parent `ds-parent`, added to the root `pom.xml` module list before `ds-datahandler`. ds-datahandler depends on it as a plain jar, the same way it depends on `ds-kaltura` (`ds-datahandler/pom.xml:86`).
   - **Why:** ds-kaltura already proves this pattern in the repo. It gives a clean seam for moving the code into ds-statistics in DRA-3031.
   - **Rejected:** a package inside ds-datahandler (no seam); a separate war (one more deployment and one more trigger before 1 January).

2. **Boundary between the modules**
   - **Chosen:** ds-reporting exposes one class and one result record:
     ```java
     public record AvailabilitySnapshotResult(LocalDate snapshotDate, long recordCount, long added, long removed) {}
     public class AvailabilitySnapshotter {
         public AvailabilitySnapshotter(String licenseUrl, String solrQueryUrl,
                                        String dbUrl, String dbUser, String dbPassword,
                                        GetUserQueryInputDto licenseInput, double maxDeltaPercent) { … }
         public AvailabilitySnapshotResult snapshot(LocalDate snapshotDate, UUID jobId) throws … { … }
     }
     ```
     ds-reporting builds its own `DsLicenseClient` and SolrJ client from the URLs. ds-datahandler handles `startJob` → `snapshot(...)` → `updateJob(COMPLETED|FAILED)` and nothing else.
   - **Rejected:** ds-datahandler fetching the fq or ids and handing them over. That breaks the stated boundary.

3. **Config**
   - **Chosen (decided):** constructor arguments, like `DsKalturaClient`. ds-datahandler reads new keys through its `ServiceConfig` (`ds-datahandler/.../config/ServiceConfig.java`):
     - `reporting.licenseUrl` (environment YAML);
     - `reporting.db.url`, `reporting.db.username` and `reporting.db.password` (environment YAML, handled like the existing DB credentials);
     - `reporting.availability.licenseInput`, default presentationType `Search` with attribute `everybody=[yes]`, the same as `LicenseUtil.getLicenseQueryDto()` in ds-discover (behaviour YAML);
     - `reporting.availability.maxDeltaPercent`, default 5 (behaviour YAML).
   - **Solr URL:** reuse the existing `solr.queryUrl` (`ServiceConfig.java:194-196`). It must be verified to hit the same collection or alias as ds-discover's `solr.collections[]`; see the open points.
   - **Rejected:** a separate YAML file loaded by ds-reporting (a second config file to deploy with the datahandler war).

4. **Storage**
   - **Chosen (decided):** Postgres intervals only, in a **dedicated ds-reporting database** that is separate from ds-datahandler's.
   - **Connection:** ds-datahandler passes `reporting.db.url`, `reporting.db.username` and `reporting.db.password` to the constructor. ds-reporting opens one `DriverManager.getConnection(...)` per run and closes it afterwards.
     - **Why no pool:** the job runs once a day with one connection.
     - **Rejected:** DBCP2 `BasicDataSource` (pool settings and lifecycle for no gain); taking a `DataSource` from ds-datahandler (it would couple the two again).
   - **Migrations:** ds-reporting owns them in `ds-reporting/src/main/resources/db/migration/ds-reporting/V1__init.sql`. They are packaged as `ds-reporting-<version>-flyway.zip` by copying ds-datahandler's assembly (`ds-datahandler/src/main/assembly/flyway.xml` and its pom execution), so ops apply them the way they apply the other modules' migrations.
   - **`job_id`:** a plain UUID that points to ds-datahandler's `jobs.id`. It has no foreign key, because the two tables are in different databases. ds-datahandler passes it in: `snapshot(LocalDate snapshotDate, UUID jobId)`.
   - **Schema** (`V1__init.sql`):
     ```sql
     CREATE TABLE availability_snapshot_run (
       snapshot_date DATE PRIMARY KEY,   -- one row per successful day; gaps = missed days
       job_id UUID NOT NULL,             -- -> jobs.id
       captured_at TIMESTAMPTZ NOT NULL,
       filter_query TEXT NOT NULL,       -- the fq exactly as used: evidence of what "everybody" meant that day
       record_count BIGINT NOT NULL,
       added_count BIGINT NOT NULL,
       removed_count BIGINT NOT NULL
     );
     CREATE TABLE availability_period (
       record_id VARCHAR NOT NULL,
       available_from DATE NOT NULL,     -- first snapshot_date the id was seen
       available_to DATE NULL,           -- first snapshot_date it was NOT seen; NULL = open
       PRIMARY KEY (record_id, available_from)
     );
     CREATE UNIQUE INDEX availability_period_open ON availability_period(record_id) WHERE available_to IS NULL;
     ```
   - **Reconstructing day D:** `available_from <= D AND (available_to IS NULL OR available_to > D)`. This gives the exact set 1:1.
   - **Rejected:** the `filter_query_sha256` and `license_input` columns from the root plan.md. `filter_query` is the evidence, and the hash can be derived from it.
   - **Risk you accept:** there is no file fail-safe. If a run fails after midnight and is not rerun the same day, that day's set is lost. The next run attributes the changes to its own date. The new database's backup is the only copy, so ops must include it in backups.

5. **Fetching the ids from Solr**
   - **Chosen:** SolrJ `HttpJdkSolrClient` (already used in `SolrUtils.java:68`).
     - The request is a `QueryRequest` to `/export` with `q=*:*`, the `fq`, `fl=id` and `sort=id asc`, sent as POST because the fq is long.
     - The response is read with `InputStreamResponseParser("json")` and parsed with Jackson's streaming `JsonParser`, so the 2.2M ids are never held in memory.
     - `numFound` comes from the same response.
   - **Why:** `/export` reads one searcher, so the set is a consistent point in time. `fetch_ids.sh` shows it works against prod, which means `id` has docValues.
   - **Rejected:**
     - cursorMark paging on `/select` (simpler in SolrJ, but commits during paging can skew the set);
     - a separate `/select rows=0` for numFound (one extra call and a different point in time).

6. **Writing the intervals**
   - **Chosen:** one JDBC transaction per run:
     1. `CREATE TEMP TABLE staging(record_id VARCHAR PRIMARY KEY) ON COMMIT DROP`;
     2. stream the ids into it with pgjdbc `CopyManager` (`conn.unwrap(PGConnection.class)`), writing as they are parsed;
     3. run the sanity checks (see 7);
     4. `UPDATE availability_period SET available_to = :d WHERE available_to IS NULL AND record_id NOT IN staging` → removed;
     5. `INSERT … SELECT record_id, :d, NULL FROM staging WHERE no open interval` → added;
     6. `INSERT availability_snapshot_run`;
     7. commit.
   - **Why:** either the whole day is stored or none of it is. No cleanup path is needed.
   - **Rejected:** batched INSERTs (slower for 2.2M rows); an in-memory diff in Java (needs ~2.2M strings, around 300 MB).
   - **Rerun rule:** if a `availability_snapshot_run` row already exists for D, or a later date exists, the job fails ("already snapshotted"). Because failed runs roll back, a rerun after a failure just works. This avoids zero-length intervals and undo logic.

7. **Sanity checks (failing any of them fails the job, rolls back and logs FAILED)**
   - **fq:** must not be blank and must not contain `NoAccess`. ds-license returns a deny-all fq when the input is wrong; verify the exact marker string during implementation.
   - **Count:** must be > 0 and equal to the response's `numFound`. This catches a truncated stream.
   - **Delta:** `|count − previous record_count| / previous ≤ maxDeltaPercent`. It is skipped on the first run.
     - **Trade-off:** a legitimate mass release fails the job. The response is to raise the config value and rerun the same day; there is no override parameter (YAGNI).

8. **Trigger, API and monitoring**
   - **Chosen (decided):** the same standard as the other ds-datahandler jobs.
     - New `Category` value `AVAILABILITY_SNAPSHOT` in `ds-datahandler-openapi_v1.yaml:613` (`enum`, `x-enum-varnames`, `x-enum-descriptions`), with Type `FULL`.
     - New endpoint `POST /reporting/availabilitySnapshot` that runs synchronously in the request, like `kalturaDeltaUpload` (`DsDatahandlerApiServiceImpl.java:148` → `DsDatahandlerFacade.java:200`).
     - It uses the existing `startJob` (`:655`), which already blocks parallel runs, and `updateJob` (`:691`): `COMPLETED` with `numberOfRecords=count` and message `added=X removed=Y`, or `FAILED` with the exception message, which is then rethrown.
     - Status is visible through the existing `/monitor/jobs`.
     - No status endpoint, no cron script in the repo: other jobs have neither, and the trigger is ops-owned like theirs.
   - **Snapshot date:** `LocalDate.now(ZoneId.of("Europe/Copenhagen"))`, taken in the facade at job start.
   - **Rejected:** a dedicated stale-status endpoint and wrapper script (a different monitoring path from every other job).

## Files
- **New module `ds-reporting/`:**
  - `pom.xml`, with dependencies on ds-license (`api` classifier, `*` exclusions, as in `ds-discover/pom.xml:61-73`), solr-solrj, jackson-core, postgresql and slf4j. Test dependencies: ds-shared (`DatabaseUnitTestUtil`), testcontainers and junit. The pom also attaches the flyway zip (copy of datahandler's assembly execution);
  - `src/main/resources/db/migration/ds-reporting/V1__init.sql`;
  - `src/main/assembly/flyway.xml` (copy of datahandler's, renamed);
  - `src/main/java/dk/kb/reporting/availability/AvailabilitySnapshotter.java`, which contains the fetch, the checks and the transaction;
  - `src/main/java/dk/kb/reporting/availability/AvailabilitySnapshotResult.java`.
- **Root `pom.xml`:** add the `<module>ds-reporting</module>` entry before ds-datahandler.
- **ds-datahandler:**
  - `pom.xml`: depend on ds-reporting;
  - `config/ServiceConfig.java`, `conf/ds-datahandler-behaviour.yaml` and `conf/ds-datahandler-environment.yaml.SAMPLE`: the `reporting.*` keys;
  - `facade/DsDatahandlerFacade.java`: `availabilitySnapshot(user)`;
  - `api/v1/impl/DsDatahandlerApiServiceImpl.java`;
  - `src/main/openapi/ds-datahandler-openapi_v1.yaml`.
- `CHANGELOG.md`, under Unreleased.
- **docker-compose:** add the reporting DB (a second database on the existing Postgres container is fine locally).
- **Ops task (outside the repo):** create the ds-reporting Postgres database and user, add it to DB backups, and apply `ds-reporting-*-flyway.zip`; schedule a daily call to the endpoint at about 02:00, in the same way as the other jobs, and include `AVAILABILITY_SNAPSHOT` in the existing job monitoring.

## Verification
- **ds-reporting tests (Testcontainers Postgres, AAA):** Flyway runs ds-reporting's own `classpath:db/migration/ds-reporting`. Tests run against a package-private `apply(date, fq, Iterator<String> ids, long numFound)` that holds the transaction and checks, so no Solr is needed:
  - day 1 adds all; day 2 removes one and adds one; day 3 re-adds the removed one as a new interval;
  - reconstructing each day gives the input set;
  - a rerun of the same date fails, and so does an earlier date;
  - the delta check fails above the threshold;
  - count ≠ numFound fails, and nothing is written;
  - an fq containing `NoAccess` or a blank fq fails.
- **Export parsing:** a unit test for the streaming parser on a small `/export` JSON sample, including the error case where the stream is cut short.
- **ds-datahandler:** `mvn -pl ds-reporting,ds-datahandler -am verify`.
- **Local end-to-end:** use `docker-compose up` and call `POST /reporting/availabilitySnapshot`.
  - `/monitor/jobs?category=AVAILABILITY_SNAPSHOT` should show COMPLETED.
  - A second call the same day should be FAILED with "already snapshotted".
  - `record_count` should equal the line count from `scripts/fetch_ids.sh` against the same Solr.
- **Devel/stage:** a week of daily runs; break the license input and confirm the job goes FAILED; reconstruct day D and diff it against `fetch_ids.sh` output taken that day.

## Open points to verify during implementation
- Does datahandler's `solr.queryUrl` point to the same alias the frontend searches through ds-discover? If not, add a `reporting.solrUrl` key.
- What is the exact deny-all marker in ds-license's fq (`NoAccess`?)?
- How docker-compose and ops currently create DBs and apply flyway zips. Mirror that for ds-reporting.
- The HTTP request runs synchronously for a few minutes: ops' trigger timeout must allow that.
- Legal (Louise) needs to accept that a missed day is attributed to the next successful run.
