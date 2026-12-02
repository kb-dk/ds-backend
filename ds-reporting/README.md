# ds-reporting

Developed and maintained by the Royal Danish Library.

## About

ds-reporting records, once a day, which records "everybody" can find in the public search. The 2027 CopyDan report is built on this record instead of reconstructing availability from the ds-license audit log.

A record counts as available on a day if Solr `/export` returns it with the filter query ds-license gives for presentationType `Search` and `everybody=yes`, the same as `scripts/fetch_ids.sh`. The ids are stored as periods in a separate ds-reporting database, so only the daily changes are written.

ds-reporting is a jar used by ds-datahandler, which exposes the endpoint and logs the job. It is kept separate so it can become a standalone service later. See [plan.md](plan.md) for the design.

## What it needs

- **A ds-reporting database** with the migrations from `src/main/resources/db/migration/ds-reporting` applied. Releases ship them as `ds-reporting-<version>-flyway.zip`.
- **ds-datahandler config:**
  - `reporting.licenseUrl`: the ds-license base URL, e.g. `http://localhost:9076/ds-license/v1`
  - `db_reporting.url`, `db_reporting.username`, `db_reporting.password`: the ds-reporting database, in the properties override file like `db_p3reruns.*`
  - `solr.queryUrl`: reused, and must point to the collection or alias the frontend searches

## Run a snapshot locally

1. In `.env`, set the variables the local datahandler config uses. The local `postgres-reporting` container has the same database, user and password as `postgres-datahandler`:
   ```
   reporting_database="digisam"
   reporting_database_username="digisam"
   reporting_database_password="<same as datahandler_database_password>"
   license_url="http://ds-license:8080/ds-license/v1"
   ```
2. Start the services. `flyway-reporting` creates the tables before ds-datahandler starts:
   ```shell
   docker compose up --detach --build
   ```
3. Get a Keycloak token as described in the root [README](../README.md#get-a-keycloak-token-valid-for-1-hour), and load and index records into Solr so there is something to export.
4. Run the snapshot. The request blocks until the snapshot is stored, which takes a few minutes on a full collection:
   ```shell
   curl --request POST "http://localhost:8084/ds-datahandler/v1/reporting/availabilitySnapshot" \
   --header "Authorization: Bearer $ACCESS_TOKEN"
   ```
   It answers `204` when the snapshot is stored.

## Check the result

The job log in ds-datahandler shows `COMPLETED` with the record count and `added=X removed=Y`, or `FAILED` with the reason:

```shell
curl --request GET "http://localhost:8084/ds-datahandler/v1/monitor/jobs?category=availability%20snapshot" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

The stored data, in the ds-reporting database:

```shell
docker compose exec postgres-reporting psql --username digisam --dbname digisam
```

```sql
-- One row per stored snapshot, with the filter query that defined "available" then
SELECT captured_at, record_count, added_count, removed_count FROM availability_snapshot_run ORDER BY captured_at;

-- The records available at a given moment (UTC)
SELECT record_id FROM availability_period
WHERE observed_from <= TIMESTAMPTZ '2027-01-01 01:00:00+00'
  AND (absent_from IS NULL OR absent_from > TIMESTAMPTZ '2027-01-01 01:00:00+00');
```

## Rules for running it

- **Periods start and end at `captured_at`,** the moment the snapshot starts, in UTC. A past moment can't be captured afterwards.
- **Run it as often as you like.** Each run must be later than the latest stored one; it fails if the clock has gone back.
- **A failed run stores nothing.** Everything happens in one transaction, so you can just run it again.
- **A missed run is not an error.** The next run attributes the changes to its own `captured_at`.
- **The run fails, without storing anything, if:**
  - ds-license returns a blank fq or a deny-all fq containing `NoAccess`;
  - Solr returns an error, the export stops early, or it returns no ids;
  - the number of ids differs from `numFound`.
- **Large changes are not refused.** A wrong fq that passes the checks above closes those periods. Undo it by setting `absent_from = NULL` on the periods closed at that run's `captured_at`, deleting the periods opened at it, and deleting its `availability_snapshot_run` row.

## In production

Ops schedule a daily call to the endpoint, at about 02:00, the same way as the other ds-datahandler jobs. Failures show up as `FAILED` jobs in the existing job monitoring. The ds-reporting database must be included in the database backups: it can't be rebuilt from Solr.

## Tests

```shell
mvn -pl ds-reporting test
```

The tests need Docker for Testcontainers Postgres. They don't need Solr or ds-license.
