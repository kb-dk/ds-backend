# Changelog

All notable changes to ds-storage will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [10.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v10.0.0) - 2026-12-02

### Added

- Added new method `/records/minimalJson` that returns JSON, similar to the streaming response from `/records/minimal`.
  The streaming method should be removed later. deleted flag added to `DsRecordMinimalDto`. Method added to
  `DsStorageClient`.
- Added index on column `created` and `id` together on `rerun_clusters` table and removed an old index on only
  `created.  (*Remember: OPS need to run `Flyway` migration*).
- Added summaries table (*Remember: OPS need to run `Flyway` migration*).
- Added endpoint `POST /summaries` that takes a List of `SummaryRequestDto` and save it to our `summaries` table, update
  `mtime` in `ds_records` table and return number of rows inserted or updated in `summaries` table.
- Added endpoint `GET /summary/{fileId}` that returns a `SummaryResponseDto` matching the `fileId`. Returns a `HTTP 404`
  if no match was found.
- Added endpoint `GET /summary/created/latest` that return latest `created` datetime from `summaries` table.
  It can be null, if `summaries` table is empty.
- `StreamErrorType` values `ERROR_KALTURA_TRANSCODING`, `ERROR_KALTURA_IMPORT`, `ERROR_KALTURA_BLOCKED` and
    `ERROR_KALTURA_SCAN`.
- Added new method `/records/minimalJson` that returns JSON, similar to the streaming response from `/records/minimal`. The streaming method should be removed later. deleted flag added to `DsRecordMinimalDto`. Method added to `DsStorageClient`.


### Changed

- Rename method `latestCreated` to `latestCreatedRerunCluster` so it does not collide when `summaries` is implemented.
- Renamed endpoint `POST rerun-cluster` -> `POST rerun-clusters`.
- `CreatedDto` is changed to also return id of the latest created row.
- `/record/updateKalturaId` with a blank kalturaId clears the kalturaId. `DsStorageClient.updateKalturaIdForRecord(referenceId, null)` sends it blank.

## [9.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.1) - 2026-11-23

### Changed

- Replaced the `kb-util`/`AutoYAML`-based configuration with [SmallRye Config](https://smallrye.io/smallrye-config/),
  a standalone (non-Quarkus) MicroProfile Config implementation. The previous setup merged several YAML files
  found via a glob (`*-behaviour.yaml` + `*-environment.yaml` + `*-local.yaml`) at startup, which had become
  confusing and hard to maintain - it was often unclear which file a given value actually came from.
- Exactly one YAML configuration file is now loaded - no more glob/wildcard merging of multiple files. Its path
  must be declared explicitly via the `application-config` entry in the Tomcat context file; wildcards are not
  supported.
- All per-environment overrides and secrets must now also be declared in the Tomcat context file, via a new
  `application-properties-config` entry pointing at a `.properties` file (see
  `ds-storage-application.properties.SAMPLE`). Anything that used to live in the old `*-environment.yaml` must
  be moved into this file, or it will silently stop being read.
- New context file block (`conf/ocp/ds-storage.xml`):

  ```xml
  <Environment name="application-config"
      value="${user.home}/services/conf/ds-storage-behaviour.yaml"
      type="java.lang.String"
      override="false"/>
  <Environment name="application-properties-config"
      value="${user.home}/services/conf/ds-storage-application.properties"
      type="java.lang.String"
      override="false"/>
  ```

## [9.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.0) - 2026-11-13

## [8.0.2](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.2) - 2026-10-26

## [8.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.1) - 2026-10-14

## [8.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.0) - 2026-10-13

### Added

- Added support for OffsetDateTime with OpenAPI generation.
- Added rerun_clusters table (*Remember: OPS need to run `Flyway` migration*).
- Added endpoint `POST /rerun_clusters` that takes a List of `RerunClusterRequestDto` and save it to our
  `rerun_clusters` table, update `mtime` in `ds_records` table and return number of rows inserted or updated in
  `rerun_clusters` table.
- Added endpoint `GET /rerun-cluster/{fileId}` that returns a `RerunClusterResponseDto` matching the `fileId`. Returns a
  `HTTP 404` if no match was found.
- Added endpoint `GET /rerun-cluster/created/latest` that return latest `created` datetime from `rerun_clusters` table.
  It can be null, if `rerun_clusters` table is empty.

### Changed

- Make java multiline comment to Javadocs.
- Refactored base database methods into own class `BaseModuleStorage`, so it follows the style from `ds-datahandler` and
  `ds-license`.
- Refactored method `performStorageAction` to dynamically take storageClass from what class is calling the method, so it
  is possible to have multiple storage classes.
- Refactored mapping of inserted/updated/deleted database rows into own mapping class.
- Refactored method `createEmptyH2DBFromDDL` to dynamically take multiple ddl scripts instead of hardcoded ddl.
- Refactored `@InInterceptors(interceptors` in `apiServiceImpl.mustache` to add the correct path to
  `KBAuthorizationInterceptor`.
- Renamed class `DsStorageUnitTestUtil` to `TestcontainersUtil` and refactored the class so it is possible to have
  multiple unit test storage classes.
- Explicit catch `NotFoundServiceException` in `performStorageAction` in `BaseModuleStorage` because it only needs debug
  level, and we don't want to spam log file with expected behavior.
- Explicit catch `ServiceException` in `performStorageAction` in `BaseModuleStorage` so it keeps the original
  `HTTP status`.
- Renamed `getTranscription` -> `getTranscriptionByFileId` so it follow rerun cluster pattern.
- `TranscriptionFacade.getTranscriptionByFileId` now throw `NotFoundServiceException` with `HTTP 404` like rerun cluster
  does.

### Fixed

- Make script that fixes `referenceId` in `ds_records` table, from being `blank` to correctly `NULL`.

### Removed

- Removed deprecated `description` from `@Api` in `api.mustache` file.
- Removed deprecated `servers.description` from `ds-storage-openapi_v1.yaml`.

## [7.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v7.0.0) - 2026-09-28

### Added

- The Flyway migrations are now published as a separate release artifact, `ds-storage-<version>-flyway.zip`
  (classifier `flyway`), deployed to Nexus alongside the war and embedded at the root of the distribution tarball.
  OPS and Jenkins can obtain the SQL for a given release without unpacking the war, and the copy inside the tarball
  keeps the migrations bound to the war they were built alongside. Fetch a single release with
  `mvn dependency:copy -Dartifact=dk.kb.storage:ds-storage:<version>:zip:flyway`. The zip contains the migrations and
  `ds-storage.build.properties` for provenance.

### Changed

- Removed `kb-util` dependency and moved classes to `ds-shared`.

### Removed

- Deleted the unused `create_ds_storage.ddl` and `create_ds_storage_h2_unittest.ddl`, and dropped the former from the
  distribution tarball.

## [6.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v6.0.0) - 2026-08-19

### Added

- Added line break before `@param` in Javadocs
- Added line break before `@return` in Javadocs

### Changed

- Formatted `openapi` file.
- Moved OpenAPI description from `pom.xml` into `openapi` file.
- Added `name` in `pom.xml`.
- Formatted `pom.xml`.

### Removed

- Removed excessive line breaks.
- Removed `<p>` tag in Javadoc.
- Removed `<p/>` tag in Javadoc.
- Removed `<br>` tag in Javadoc.

## [5.0.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-5.0.0) - 2026-06-10

### Changed

- Removed all logic using intermediate Kaltura Mapping table. Not used any longer.
- Table can be deleted with: DROP TABLE DS_MAPPING;
- Create minimum client jar. Cross module dependencies uses this new jar instead of the full classes jar.

### Fixed

- Fixed keeping kalturaID in table when updating a record, if referenceID is the same for new and old record.

## [4.0.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-4.0.0) - 2026-01-29

### Added

- New table in database (ds_transcriptions). DDL to create the table must be run for new release.
- New service method transcription (POST) to add or update a transcription. Also added to DsStorageClient. (It was not,
  but is now)
- New service method to load a transcription. Key is the external fileId (filename).

## [3.0.3](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-3.0.3) - 2025-12-03

### Fixed

- Fix multiple records have same stream defined.This should not happen but it does due to data errors.

## [3.0.1](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-3.0.1) 2025-09-01

### Changed

- Moved storage method that is only used by unit tests to a storage subclass used by unittest. The methods are very
  destructive such as clearing all tables.

## [3.0.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-3.0.0) 2025-06-12

### Added

- Added endpoint /record/touch/{id} which allows touching of single records
- Integration unittest with OAuth access token. Require kb-util v.1.6.10

### Fixed

- Fixed post record client method. Now it points at correct endpoint

### Changed

- touchRecord endpoint is now using a POST request instead of a GET request

## [2.3.3](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.3.3) 2025-03-05

- Bumped SwaggerUI dependency to v5.18.2
- Bumped kb-util to v1.6.9 for service2service oauth support.
- Added injection of Oauth token on all service methods when using DsStorageClient.
- Removed auto generated DsStorageClient class that was a blocker for better exception handling. All DsStorageClient
  methods now only throws ServiceException mapped to HTTP status in same way calling the API directly.

### Added

- Property for database connection pool size. Under 'db' property new property: 'connectionPoolSize'. Reasonable values
  are from 10 to 100.

### Fixed

- Fixed inclusion of the same dependencies from multiple sources.

## [2.3.2](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.3.2) 2025-01-07

### Changed

- Upgraded dependency cxf-rt-transports-http to v.3.6.4 (fix memory leak)

## [2.3.1](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.3.1)

### Changed

- make all loggers static
- changed UPDATE_STRATEGY to NONE for ds.tv and ds.radio recordBase (origin)

## [2.3.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.3.0)

### Changed

- Changed connection pool size from 10 to 100

## [2.2.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.2.0)

### Added

- Enabled OAuth2 on /select (solrSearch) endpoint. Much is copy-paste from ds-image to see it working in two different
  modules. Plans are to refactor common functionality out into kb-util/template projects.

### Removed

- Removed non-resolvable git.tag from build.properties
- Removed double logging of part of the URL by bumping kb util to v1.5.10

## [2.1.1](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.1.1) 2024-07-16

### Added

- Added updateReferenceIdForReocrd method. The method is also added to the client.

## [2.1.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.1.0) 2024-07-16

### Changed

- Refactored endpoint record/referenceId to records/minimal
- Updated client with a ContinuationStream method calling the endpoint records/minimal
- Deprecated the client method getDsRecordsReferenceIdModifiedAfter

## [2.0.0](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-2.0.0) 2024-07-01

- Bumped version to fix x.y.z release format

## [1.22](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.22) 2024-06-24

## Added

- Added createMapping method (referenceid <-> kalturaId) to client.

## Changed

- Bumped kb-util version to improve YAML logging.

## [1.21](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.21) 2024-06-20

## Added

- Added new API method (/record/referenceids) to extract records with a minimum of fields. Is used to enrich kalturaid
  data from referenceId

## [1.19](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.19) 2024-05-10

### Changed

- Support for dynamically updating values in OpenAPI spec. [DRA-139](https://kb-dk.atlassian.net/browse/DRA-139).
- Change configuration style to camelCase [DRA-431](https://kb-dk.atlassian.net/browse/DRA-431)
- Changed Nexus used for deployment

## Added

- Added sample config files and documentation to distribution tar
  archive. [DRA-417](https://kb-dk.atlassian.net/browse/DRA-417)
- new table Mappings with fields (referenceId,kalturaId) and methods to create/update/read entries
- new service method that will enrich records in the records table with kalturaid from the mapping table
- New service method (record/updateKalturaId) to update the kalturaId for a record. Both create new record and update
  record will set the kalturareferenceid. [DRA-314](https://kb-dk.atlassian.net/browse/DRA-314)
- new service method (records/updateKalturaId) that updates kalturaId for all records that have referenceId and no
  Kaltura, given the mapping reference<-> KalturaId is found in mapping table.
- Added two new fields to record: kalturareferenceid and kalturainternalid. The kaltura internal id is required by the
  frontend for thumbnails and streaming. [DRA-314](https://kb-dk.atlassian.net/browse/DRA-314)
- Added profiles to POM

### Fixed

- Switch from Jersey to Apache URI Builder to handle parameters containing
  '{' [DRA-338](https://kb-dk.atlassian.net/browse/DRA-338)
- Correct resolving of maven build time in project properties. [DRA-417](https://kb-dk.atlassian.net/browse/DRA-417)
- Wrongly defined URIs in the client.

## [1.18](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.18) 2024-03-08

### Changed

- openAPI endpoints for record/records refatored and changed. This is not backwards compatible.

## [1.16](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.16) 2024-03-05

### Changed

- Changed how the paging-Record-Count is calculated. A simple database lookup is now performed instead of creating an
  intermediary stream.
- Changed the origin used for StorageClient tests as 'ds.radiotv' is removed in the near future.
- Integration test uses aegis configuration.
- bump sbforge-parent to v25

### Removed

- Removed origin enums from openAPI specification

## [1.15](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.15) 2024-02-06

### Added

- Added git information to the status endpoint. It now delivers, deployed branch name, commit hash, time of latest
  commit and closest tag
- Added the Paging-Record-Count header to responses from all endpoints that deliver multiple records.

## [1.14](https://github.com/kb-dk/ds-storage/releases/tag/ds-storage-1.14) 2024-01-22

### Changed

- logback template changes

## [1.12](https://github.com/kb-dk/ds-storage/releases/tag/v1.12) 2023-12-05

### Changed

- General style of YAML configuration files, by removing the first level of indentation.
- Updated OpenAPI YAML with new example values

## [1.11.0] 2023-11-29

### Changed

- Multiple method names was changed in DsStorageClient to align naming with ds-client
- Some helper classes for continuation streams was moved to kb-util. No change to behaviour

## [1.10.0] 2023-11-27

### Added

- DsStorageClient has new method to stream records with no limit of number of records.

## [1.9.0] 2023-11-15

### Added

- new API method to delete records by origin within a time interval. The purpose is to clean up old records after af
  full ingest.

## [1.7.0] - 2023-10-26

### Added

- Record object has new attribute:recordType. allowed recordTypes are defined in the YAML config
- New method to retrieve all records from an origin and recordtype. The records will contain the local tree.

## [1.3.0] - 2023-10-18

### Added

- Client for ds-storage
- refactoring
- method to get record with local tree as object, immedient parent and children only.

## [1.2.0] - 2022-02-XX

### Added

- API service methods renamed (url's).

### Changed

- ID normalisation:
  If a record contains a invalid character after the recordbase part, it will be normalised and the invalid characters
  will be replaced. The original (invalid) id will be stored in the 'orgid' field and flagged for invalid id. Having the
  original id will make it possible to track it back to the collection it came from. The record can still be retrieved
  and updated using the invalid id, but also by the normalised id. Regexp for recordbase: ([a-z0-9.]+)       
  Regexp for id: ([a-z0-9.]+):([a-zA-Z0-9:._-]+)

- Jetty port set explicitly to 9072 instead of default 8080 to avoid collisions with projects using default tomcat/jetty
  setup.

## [1.1.0] - 2022-02-01

### Added

- Test release, nothing new

## [1.0.0] - 2022-02-01

### Added

- Initial release of ds-storage

[Unreleased](https://github.com/kb-dk/ds-storage/compare/v1.0.0...HEAD)
[1.0.0](https://github.com/kb-dk/ds-storage/releases/tag/v1.0.0)
