# Changelog

All notable changes to ds-datahandler will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [10.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v10.0.0) - 2026-12-02

### Added

- Added endpoint `POST /summaries` that calls `ds-storage` via DsStorageClient that fetch
  `latestCreatedSummary` timestamp (can be null) in our `summaries` table, then `ds-datahandler` uses the
  fetched `latestCreatedRerunCluster` timestamp to fetch all new rows (unique `file_id`) from remote `p3summaries`
  database in table `summaries` table and convert it to a list of `SummaryRequestDto`, and sends it to `ds-storage`,
  that saves it in our `summaries` table, update `mtime` in `ds_records` table and return number of rows inserted or
  updated in `summaries` table in a `RecordsCountDto` object to `ds-datahandler`, that saves the number in `jobs`
  table.
- Added new database connection to remote `p3summaries` database. OPS need to add extra database connection properties
  in `ds-datahandler-application.properties` file.
- `/kaltura/validate` checks the kalturaIds of `ds.tv` and `ds.radio` records against Kaltura. Entries still
  being processed (`IMPORT`, `PRECONVERT`, `PENDING`) or waiting for moderation are skipped. Entries that Kaltura
  failed or rejected are kept and the kalturaId is marked `ERROR_KALTURA_TRANSCODING`, `ERROR_KALTURA_IMPORT`,
  `ERROR_KALTURA_BLOCKED` or `ERROR_KALTURA_SCAN`. To retry a marked record, delete the entry in Kaltura, then
  clear the kalturaId. `NO_CONTENT` entries are deleted and their kalturaId cleared, as are kalturaIds not
  found in Kaltura. Records without a referenceId are skipped. Supports `dryRun`, which is not recorded in the job log.
  Solr is not reindexed by the job; changed records are picked up by the next delta index, after which cleared
  records are uploaded again by `/kaltura/deltaupload`.
- `/kaltura/validate` and `/kaltura/deltaupload` can not run at the same time. Starting one while the other is
  running is rejected. A dry run of `/kaltura/validate` is not blocked and does not block.

### Changed

- Rename method `latestCreated` to `latestCreatedRerunCluster` so it does not collide when `summaries` is implemented.
- Renamed endpoint `POST rerun-cluster` -> `POST rerun-clusters`.
- Renamed config `db_p3rerun` -> `db_p3reruns`. Remember to inform OPS about it.
- Use keyset pagination to only fetch 1000 rows from foreign database at a time for `rerun_cluster` in a loop.

## [9.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.1) - 2026-11-23

### Changed

- Replaced the `kb-util`/`AutoYAML`-based configuration with [SmallRye Config](https://smallrye.io/smallrye-config/),
  a standalone (non-Quarkus) MicroProfile Config implementation. The previous setup merged several YAML files
  found via a glob (`*-behaviour.yaml` + `*-environment.yaml`) at startup, which had become confusing and hard
  to maintain - it was often unclear which file a given value actually came from.
- Exactly one YAML configuration file is now loaded - no more glob/wildcard merging of multiple files. Its path
  must be declared explicitly via the `application-config` entry in the Tomcat context file; wildcards are not
  supported.
- All per-environment overrides and secrets must now also be declared in the Tomcat context file, via a new
  `application-properties-config` entry pointing at a `.properties` file (see
  `ds-datahandler-application.properties.SAMPLE`). Anything that used to live in the old `*-environment.yaml`
  must be moved into this file, or it will silently stop being read.
- New context file block (`conf/ocp/ds-datahandler.xml`):

  ```xml
  <Environment name="application-config"
      value="${user.home}/services/conf/ds-datahandler-behaviour.yaml"
      type="java.lang.String"
      override="false"/>
  <Environment name="application-properties-config"
      value="${user.home}/services/conf/ds-datahandler-application.properties"
      type="java.lang.String"
      override="false"/>
  ```

## [9.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.0) - 2026-11-13

## [8.0.2](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.2) - 2026-10-26

## [8.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.1) - 2026-10-14

### Fixed

- Fixed `DR` `OAI` filter skipping the remaining records in an `OAI` response page after a deleted record.

## [8.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.0) - 2026-10-13

### Added

- Added endpoint `POST /rerun_clusters` that calls `ds-storage` via DsStorageClient that fetch `latestCreated` timestamp
  (can be null) in our `rerun_cluster` table, then `ds-datahandler` uses the fetched `latestCreated` timestamp to fetch
  all new rows (unique `file_id`) from remote `p3reruns` database in table `clusters` table and convert it to a list of
  `RerunClusterRequestDto`, and sends it to `ds-storage`, that saves it in our `rerun_clusters` table, update `mtime` in
  `ds_records` table and return number of rows inserted or updated in `rerun_clusters` table in a `RecordsCountDto`
  object to `ds-datahandler`, that saves the number in `jobs` table.
- Added new database connection to remote `p3reruns` database. OPS need to add extra database connection properties in
  `ds-datahandler-*.yaml` file.

### Changed

- Explicit catch `NotFoundServiceException` in `performStorageAction` in `BaseModuleStorage` and `RerunClusterStorage`
  because it only needs debug level, and we don't want to spam log file with expected behavior.
- Explicit catch `ServiceException` in `performStorageAction` in `BaseModuleStorage` and `RerunClusterStorage` so it
  keeps the original `HTTP status`.

### Fixed

- Fixed `referenceId` so it now correctly get inserted as `NULL` in `ds_records` table, instead as before where it got
  inserted as `blank`.

### Removed

- Removed `warn` log statement that logged if `referenceId` was empty, but that information can also be found in the
  `ds_records` table.

## [7.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v7.0.0) - 2026-09-28

### Added

- The Flyway migrations are now published as a separate release artifact, `ds-datahandler-<version>-flyway.zip`
  (classifier `flyway`), deployed to Nexus alongside the war and embedded at the root of the distribution tarball.
  OPS and Jenkins can obtain the SQL for a given release without unpacking the war, and the copy inside the tarball
  keeps the migrations bound to the war they were built alongside. Fetch a single release with
  `mvn dependency:copy -Dartifact=dk.kb.datahandler:ds-datahandler:<version>:zip:flyway`. The zip contains the
  migrations and `ds-datahandler.build.properties` for provenance.

### Changed

- Build suggest only trigger on full index.
- Build suggest is fire-and-forget call to solr. This will fix job that shows jobs as failed due to timeout.
- Only one build suggest can run at same time. Any calls to build suggest when it is running will be ignored.
- New CategoryDto created for the job log: `CategoryDto.SOLR_BUILD_SUGGEST`
- Removed `kb-util` dependency and moved classes to `ds-shared`.

## [6.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v6.0.0) - 2026-08-19

### Added

- Added line break before `@param` in Javadocs
- Added line break before `@return` in Javadocs

### Changed

- Formatted `openapi` file.
- Moved OpenAPI description from `pom.xml` into `openapi` file.
- Added `name` in `pom.xml`.
- Formatted `pom.xml`.
- Make java multiline comment to Javadocs.

### Removed

- Removed excessive line breaks.
- Removed `<p>` tag in Javadoc.
- Removed `<p/>` tag in Javadoc.
- Removed `<br>` tag in Javadoc.

## [5.0.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-5.0.0) - 2026-06-10

### Changed

- Clear up unittest so it can build without aegis. Added properties to default-behaviour and marked one unittest as
  integration since it require aegis.
- Removed API method that called ds-storage to enrich kaltura id from mapping table. (Mappe table has been deleted)
- Changed processUpload to return number of streams uploaded (1 or 0) and removed the numberStreamsUploaded arg.
  uploadStreamsToKaltura now keeps track of the count of streams uploaded instead of trying to pass the var to
  processUpload to be updated.
- Changed hasStreamFileError to return StreamErrorDto instead of String as stated in javadoc.
- Create minimum client jar. Cross module dependencies uses this new jar instead of the full classes jar.
- Transcription parsing changed since data format was changed. To create a transcription 3 different files must be
  present in the dropfolder. First path of the name is the same (file_id) and suffixes are: *.ner.json *.ner.json and *
  .info.fw.json. For every transcription parsed all 3 files will be moved to the completed folder. The will all have an
  additional suffixed add depending on success or failure: .completed or .failed. The transcription v1 delivery files
  for the drop folder can on devel-release server.

## [4.0.2](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-4.0.2) - 2026-25-03

### Changed

- Casesensitive match on mediaType, only accept 'Moving Image' as tv and 'Sound' as radio.

### Fixed

- NULL is a special value in SQL, so `GET_JOBS_BY_CATEGORY_AND_SOURCE_AND_STATUS` SQL now handle case when source is
  NULL.

## [4.0.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-4.0.0) - 2026-01-29

### Added

- New job to load transcriptions into storage. Two new yaml-properties added: transcriptions.dropFolder and
  transcriptions.completedFolder
- Added conversionProfileIdAudio and conversionProfileIdVideo Kaltura upload, serviceConfig and conf.
- Added conversionQueueThreshold and conversionQueueDelaySeconds to KalturaClient, serviceConfig and conf.

### Changed

- Removed flavorParamId from KalturaClient.

- Moved JobCache from memory to database (*Remember: OPS need to create jobs table in database, the ddl is found in
  /src/test/resources/ddl/create_ds_datahandler_db.ddl*)
- KalturaDeltaUploadJob will now use kaltura.adminSecret if present.
- Removed mTimeFrom from service method /kaltura/deltaupload. Method will automatic only load records that are missing
  kaltura-id.
- Use CustomJacksonJsonProvider.class from `ds-shared`

## [3.0.6](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.6) - 2025-12-08

### Changed

- Changed upload to align with new upload method in ds-kaltura where fileExtension is required.

## [3.0.5](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.5) - 2025-12-03

### Fixed

- Fixed delta upload for records with no title (s). New DR-DAT data does not have title always.

## [3.0.4](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.4) - 2025-11-20

### Fixed

- XML-dom parsing of OAI response into records fixed after a <record> had a nested <record>-tag as new xml fragment
  format for fuzzy match.
- Delete record from OAI response fixed. Was blocking harvesting. The delete record has no metadata, so have to delete
  from both ds.radio or ds.tv. Only 1 will match.

## [3.0.3](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.3) - 2025-09-01

### Changed

- Bumped ds-kaltura to version 3.0.2. Handling new Exception and benefit from changes in kaltura
- Bumped ds-present to version 3.0.1 to benefit from changes in that module
- Bumped ds-storage to version 3.0.1 to benefit from changes in that module

## [3.0.2](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.2) - 2025-07-07

### Changed

- Bumped ds-kalturaclient to version 3.0.1. Added new default values for kaltura session refresh/timeout in
  ds-datahandler-behaviour.yaml

## [3.0.1](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.1) - 2025-06-24

### Fixed

- For Kaltura upload check on storage record if it already has a kaltura id, since there is a delay in kaltura from when
  records are searchable

## [3.0.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-3.0.0) - 2025-06-12

### Added

- New service method '/kaltura/deltaupload' that will upload new streams to Kaltura. The method will also update storage
  records with kaltura entryId after each upload. When all uploads are completed it will start a solr delta-index job.
  Errors will streams will be marked with StreamErrorTypeDto enum values. License module must be updated so both missing
  kalturaId's and id's that start with 'ERROR_' are filtered away.

### Changed

- Refactored OAI Response filters, to remove duplicate code from Preservica and DR filter
- Make OAI Response filters parse XML correctly through the SAX API.
- Extract id of presentation copy from XML and use it as referenceID before saving object.

### Fixed

## [1.11.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.11.0) - 2025-03-05

### Changed

- removed generation of java-client API since datahandler is not supposed to be called from other modules.
- make all loggers static
- Only build suggest index if there was new documents indexed.
- Bumped SwaggerUI dependency to v5.18.2
- Bumped multiple OpenAPI dependency versions
- Bumped kb-util to v1.6.9 for service2service oauth support.

### Fixed

- Fixed inclusion of the same dependencies from multiple sources.
- Fixed /api-docs wrongly showing petstore example API spec

## [1.10.4](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.10.4) - 2025-01-07

### Changed

- make all loggers static
- Upgraded dependency cxf-rt-transports-http to v.3.6.4 (fix memory leak)

## [1.10.3](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.10.3) - 2024-10-28

- All 4 jobs types (OAI,Manifestation,Kaltura entry id, solr index) now registers as a job in the job cache. Only one
  job can be running at the same time for the type and origin. The job status method will return all running and
  completed jobs since restart.
- Fixed solr indexing job start failure.

## [1.10.2](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.10.2) - 2024-10-28

### Added

- Added better logging of what actually happens during enrichment methods.
- Added status logging in Kaltura ID enrichment method. Now the method logs a short status for every 500 records
  processed.

### Removed

- Removed check for byte availability in inputstreams as it can't be trusted for responses from Preservica.

## [1.10.1](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.10.1) - 2024-10-15

### Changed

- Update refreshing of Preservica access token

## [1.10.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.10.0) - 2024-10-15

### Added

- Upgraded ds-kaltura to v.1.2.5
- Kaltura client uses kaltura app-tokens instead of mastersecret. Two new properties added: kaltura.token and
  katura.tokenId. Mastersecret can be set to null in property

## [1.9.7](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.7) - 2024-10-03

### Added

- OAI harvest can now have wait times configured in the config files.

### Fixed

- OAI jobs will also be marked as stopped if getting APIException (dk.kb class)

## [1.9.6](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.6) - 2024-09-23

### Added

- Added retry mechanism for `/enrichment/manifestation` endpoint.

## [1.9.5](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.5) - 2024-09-17

### Changed

- Enrichment with access copy IDs now always happens in parallel with 5 threads.

## [1.9.4](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.4) - 2024-09-16

### Changed

- When origin cannot be resolved for a record, it is not added to storage as this should not happen.
- Changed preservica origin resolving to ignore casing of ENUMS: `Moving Image` and `Sound`.

## [1.9.3](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.3) - 2024-09-13

### Changed

- Update OAI harvester to retry when response code is not 200.

## [1.9.2](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.2) - 2024-09-13

### Fixed

- Fixed endless loop in OAI-PMH harvester.

## [1.9.1](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.1) - 2024-09-13

### Added

- Added an automatic retry, when the OAI-PMH harvester encounters http 401s, as Preservica sometimes throws these when
  tickled enough.

## [1.9.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.9.0) - 2024-09-12

### Added

- Enabled OAuth2 on module. Much is copy-paste from ds-image to see it working in two different modules. Plans are to
  refactor common functionality out into kb-util/template projects. No methods are defined to require OAuth yet!
- After finished solr indexing the `/solr/index`-endpoint now updates the index for the suggest component as well.
- Added the ability to enrich metadata with extra fragments from a seperate webservice when harvesting records from
  preservica
- handle errors when calling fragment service
- Added manual batchjob to generate Kaltura XML for bulk uploads.

### Changed

- Changed when DsPreservicaClient is initialized.
- Bump ds-kaltura to 1.2.3
- Updated solrJ to 9.6.1 to remove deprecated `HttpSolrClient` and switch to `HttpJdkSolrClient` capable of using Http 1
  and 2.
- Removed solr.updateUrl from configuration files. Use the added solr.update.url instead.

### Removed

- Removed non-resolvable git.tag from build.properties
- Removed double logging of part of the URL by bumping kb util to v1.5.10

## [1.8.2](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.8.2) - 2024-07-17

### Changed

- Changed DSStorage client method used in methods DsDatahandlerFacade.updateManifestationForRecords and
  DsDatahandlerFacade.fetchKalturaIdsAndUpdateRecords.
- Bumped ds-storage dependency to v. 2.1.1
- Bumped ds-storage dependency to v. 2.1.1
- Bumped ds-present dependency to v 2.0.0
- Bumped ds-kaltura dependency to 1.2.2

## [1.8.1](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.8.1) - 2024-07-01

### Changed

- Update dependency ds-storage to version 2.0.0
- Update dependency ds-present to version 1.9.0
- Update dependency ds-kaltura to version 1.2.1

## [1.8.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.8.0) - 2024-07-01

### Added

- Added a DR filter for preservica data as a selectable preservica 7 filter.

### Changed

- Changed how origin gets extracted from records to allow for xml namespace prefixes on the field being used for this
  filtering for Preservica records.
- Kaltura client implementation. Using ds-kaltura client as dependency
  instead.https://kb-dk.atlassian.net/browse/DRA-964
- Bumped KB-util version
- Updated endpoint ```enrichment/manifestations``` to check if records without ContentObjects are migrated from DOMS. If
  so, referenceId should be the same as the InformationObject ID.

### Removed

- Removed Preservica 5 data filter.

## [1.7.3](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.7.3) - 2024-05-28

### Changed

- Changed how to enrich preservica 7 records with manifestations. [DRA-685](https://kb-dk.atlassian.net/browse/DRA-685)

## [1.7.2](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.7.2) - 2024-05-27

### Added

- Added endpoint for enriching preservica 7 records with manifestations extracted through the preservica 7 REST
  API. [DRA-500](https://kb-dk.atlassian.net/browse/DRA-503)

## [1.7.1](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.7.1) - 2024-05-14

### Added

- Added support for dynamically updating the OpenAPI specification with config values.
- Added individual OaiResponseFilters for preservica 5 and preservica
    7. [DRA-400](https://kb-dk.atlassian.net/browse/DRA-400)
- Added sample config files and documentation to distribution tar
  archive. [DRA-422](https://kb-dk.atlassian.net/browse/DRA-422)

### Changed

- Changed parent POM for deployment to internal nexus [DTA-590]()https://kb-dk.atlassian.net/browse/DRA-591

### Removed

- Removed origin enum from openAPI specification.

### Fixed

- Correct resolving of maven build time in project properties. [DRA-413](https://kb-dk.atlassian.net/browse/DRA-413)

## [1.7.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.7) - 2024-03-05

### Added

- Moved OAI job list out into a new method '/monitor/jobs' It was part of the 'monitor/status' method before.
- Bumb sb-parent to v.25
- Added 'integration' tag to some unittests.

### Removed

- Removed origin enum from openAPI specification.

## [1.6.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.6) - 2024-02-20

- Added git information to the status endpoint. It now delivers, deployed branch name, commit hash, time of latest
  commit and closest tag
- Added support for referencing config values in OpenAPI specification through the maven plugin:
  _injection-maven-plugin_
- OAI harvest can be configured to use day batching [from,until] instead of open interval [from,-]
- Renamed attributes names in OAI-target. (do not think it other modules uses these attributes).

## [1.5.0](https://github.com/kb-dk/ds-datahandler/releases/tag/ds-datahandler-1.5) - 2024-01-22

### Added

- Pvica authentication now also uses basic authentication using headers. The callback authentication is still active,
  but will not be called from pvica6
- Use FormatDTO for SOLRJSON format when calling ds-present
- Preliminary support for token based user group resolving, preparing for OAuth2
- logback template changes

## [1.4.0](https://github.com/kb-dk/ds-datahandler/releases/tag/v1.4.0) - 2023-12-05

### Added

- Solr indexing using ds-present streaming client. New parameter 'mTimeFrom' to pick only records modified after this.

### Changed

- General style of YAML configuration files, by removing the first level of indentation.

## [1.3.0](https://github.com/kb-dk/ds-datahandler/releases/tag/v1.3.0) - 2023-09-05

### Added

- Jetty port set explicitly to 9071 instead of default 8080 to avoid collisions with projects using default tomcat/jetty
  setup.
- Client generation
- Upgrade to ds-storage API v 1.3

## [1.0.0] - YYYY-MM-DD

### Added

- Initial release of <project>

[Unreleased](https:
