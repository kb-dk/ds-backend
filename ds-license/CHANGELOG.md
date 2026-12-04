# Changelog

All notable changes to ds-license will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [10.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v10.0.0) - 2026-12-02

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
  `ds-license-application.properties.SAMPLE`). Anything that used to live in the old `*-environment.yaml` must
  be moved into this file, or it will silently stop being read.
- New context file block (`conf/ocp/ds-license.xml`):

  ```xml
  <Environment name="application-config"
      value="${user.home}/services/conf/ds-license-behaviour.yaml"
      type="java.lang.String"
      override="false"/>
  <Environment name="application-properties-config"
      value="${user.home}/services/conf/ds-license-application.properties"
      type="java.lang.String"
      override="false"/>
  ```

## [9.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.0) - 2026-11-13

## [8.0.2](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.2) - 2026-10-26

## [8.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.1) - 2026-10-14

## [8.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.0) - 2026-10-13

### Changed

- Explicit catch `NotFoundServiceException` in `performStorageAction` in `BaseModuleStorage` because it only needs debug
  level, and we don't want to spam log file with expected behavior.
- Explicit catch `ServiceException` in `performStorageAction` in `BaseModuleStorage` so it keeps the original
  `HTTP status`.

## [7.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v7.0.0) - 2026-09-28

### Added

- New property in `ds-license-behaviour.yaml` for cutoff year for TV. All TV before this year will bypass holdback
  rules.
- The Flyway migrations are now published as a separate release artifact, `ds-license-<version>-flyway.zip`
  (classifier `flyway`), deployed to Nexus alongside the war and embedded at the root of the distribution tarball.
  OPS and Jenkins can obtain the SQL for a given release without unpacking the war, and the copy inside the tarball
  keeps the migrations bound to the war they were built alongside. Fetch a single release with
  `mvn dependency:copy -Dartifact=dk.kb.license:ds-license:<version>:zip:flyway`. The zip contains the migrations and
  `ds-license.build.properties` for provenance.

### Changed

- Allow all TV before 1974 (not included). The cutoff year can be configured in the yaml-file. ProductionCodeAllowed
  will be true and holdbackExpired will be start time for program.
- Removed `kb-util` dependency and moved classes to `ds-shared`.

## [6.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v6.0.0) - 2026-08-19

### Added

- Added line break before `@param` in Javadocs.
- Added line break before `@return` in Javadocs.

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

## [5.0.0](https://github.com/kb-dk/ds-license/releases/tag/ds-license-5.0.0) 2026-06-10

### Changed

- Changed 'og' -> '&' in holdback category names
- Create minimum client jar. Cross module dependencies uses this new jar instead of the full classes jar.

### Added

- New API method (/audit/auditEntries) to list AuditLogEntries by modifiedTime and ObjectTypeEnum.

### Fixed

- Removed `'` from `/audit/auditEntries` in `ds-license-openapi_v1.yaml` file.

## [4.0.3](https://github.com/kb-dk/ds-license/releases/tag/ds-license-4.0.3) 2026-02-16

### Changed

- Initialization of SolrClients moved (back) into ServiceConfig initialize method so it only happens once.

## [4.0.2](https://github.com/kb-dk/ds-license/releases/tag/ds-license-4.0.2) 2026-02-13

### Changed

- Http2SolrClient (v9) forced to use HTTP 1.1

## [4.0.1](https://github.com/kb-dk/ds-license/releases/tag/ds-license-4.0.1) 2026-02-13

### Changed

- Upgraded from HttpSolrClient (v8) to Http2SolrClient (v9).

## [4.0.0](https://github.com/kb-dk/ds-license/releases/tag/ds-license-4.0.0) 2026-01-29

### Added

- Add column `title` in table `restricted_ids` and change column `platform` and `comment` to NOT NULL (**Remember: alter
  table for OPS can be found in
  `src/test/resources/ddl/rightsmodule_add_title_column_and_change_platform_and_comment_to_not_null.ddl`**).
- Move title from column `comment` into column `title` and cleanup column `comment` (**Remember: migration for OPS can
  be found in `src/test/resources/ddl/rightsmodule_cleanup_title_and_comment_column.ddl`**).
- Move audit log ddl from `licensemodule_create_db.ddl` to `audit_log_module_create_db.ddl`
- Change column `changecomment` to `identifier` and added a new column named `changecomment` in table `auditlog`
  (**Remember: migration for OPS to be found in `audit_log_module_column_name_change.ddl`**)
- Updated code to use `identifier` and `changecomment`
- Endpoint `POST /rights/restrictedIds/delete` with request body of a list of RestrictedIdInputDto. It deletes
  restricted ids if they exit, and returns a ProcessedRestrictedIdsOutputDto response body that holds information about
  how many successfully restricted ids has been deleted and a list of FailedIdDto that holds information about failed
  deleting of restricted ids and their error message.
- Deletion of objects are saved/reflected in the audit log.
- Added `HOLDBACK_CATEGORY` in `ObjectTypeEnumDto`.
- Renamed `rightsmodule_default_holdbackrulesdata.sql.sql` -> `rightsmodule_default_dr_holdback_categories_data.sql`
  and renamed `rightsmodule_default_holdbackrangesdata.sql` -> `rightsmodule_default_dr_holdback_ranges_data.sql`.
- Renamed table name `dr_holdback_rules` -> `dr_holdback_categories` and renamed column `dr_holdback_value` -> `key`.
  Renamed column name `dr_holdback_value` -> `dr_holdback_category_key` in table `dr_holdback_ranges` (*Remember:
  Delta migrations for OPS to be found in `rightsmodule_remake_dr_holdback_tables_version_two.ddl` and data needs to be
  reapplied ie run `rightsmodule_default_dr_holdback_categories_data.sql` and
  `rightsmodule_default_dr_holdback_ranges_data.sql`*).
- API methods for licenses, presentationType, attributeType, groupType

### Changed

- Endpoint `POST /rights/restrictedId` returns a RestrictedIdOutputDto as response instead of void.
- Endpoint `POST /rights/restrictedIds` don't fail hard if there is an error in request body. Instead, it returns a
  ProcessedRestrictedIdsOutputDto response that holds information about how many successfully RestrictedIdInputDto
  objects is created and a list of FailedIdDto that holds information about failed creations of RestrictedIdInputDto
  objects and their error message. If a restricted id already exists it gets updated instead of returning a unique index
  violation error.
- Method `validateCommentLength` has changed name to `validateComment`, and the method now instead validates that
  comment is not blank.
- Changed `PUT /rights/restrictedId` -> `PUT /rights/restrictedId/{id}` and the following things:
    * takes a RestrictedIdInputDto request body instead of a UpdateRestrictedIdCommentInputDto.
    * it can update `title` and `comment` on a restricted id.
    * returns a RestrictedIdOutputDto as response instead of void.
- Move audit log from `BaseModuleStorage.class` into own `AuditLogModuleStorage.class`
- Move method `convertRsToAuditLog(ResultSet rs)` into own `AuditLogEntryOutputDtoMapper.class`
- Change endpoints `DELETE` into `POST` with path variables and a request body `DeleteObject` that has a `changeComment`
  field. The endpoints return a response body `RecordsCount` that tells how many rows was deleted instead of void:
    * `DELETE /rights/restrictedId` -> `POST /rights/restrictedId/delete/{id}`
    * `DELETE /rights/drHoldbackRule` -> `POST /rights/drHoldbackRule/delete/{id}`
    * `DELETE /rights/drHoldbackRanges` -> `POST /rights/drHoldbackRanges/delete/{drHoldbackValue}`
- Endpoint `POST /rights/drHoldbackRule` returns a DrHoldbackRuleOutputDto as response instead of void.
- Endpoint `POST /rights/drHoldbackRanges` returns a list of DrHoldbackRangeOutputDto as response instead of void.
- Endpoint `GET /rights/drHoldbackDays` is removed, instead use `GET /rights/drHoldbackRule`.
- Endpoint `PUT /rights/drHoldbackDays` is removed, instead there is added a `PUT /rights/drHoldbackRule` that updates
  day in the dr_holdback_rule table.
- Endpoint `GET /rights/restrictedId` parameter `id` has changed name to `idValue`.
- Renamed endpoints `/rights/drHoldbackRule` -> `/rights/drHoldbackCategory`, and renamed query parameter, response body
  and request body variable `drHoldbackValue` -> `key`.
- Renamed `DrHoldbackRule*Dto` -> `DrHoldbackCategory*Dto` to follow endpoint change.
- Renamed `drHoldbackValue` -> `drHoldbackCategoryKey` in:
    * `POST /rights/drHoldbackRanges/delete/{drHoldbackValue}` ->
      `POST /rights/drHoldbackRanges/delete/{drHoldbackCategoryKey}`
    * Query parameter `GET /rights/drHoldbackRanges`
    * Request body `DrHoldbackRangeInputDto`
    * Response body `DrHoldbackRangeOutputDto`
- Renamed endpoint `GET /rights/getDrHoldbackValueFromContentAndForm` ->
  `GET /rights/getDrHoldbackCategoryByContentAndForm`.
- Refactored validate methods for input Strings and Integers.
- Test deleteDrHoldbackCategory_whenThereIsADrHoldbackRange_thenThrowJdbcSQLIntegrityConstraintViolationException in
  Changed test in RightsModuleStorageTest.java no longer relies on error message containing: `CONSTRAINT_35`.

### Fixed

- Fixed JSP pages with default DeleteReasonDto so it is still possible to delete objects from JSP GUI.

### Removed

- Removed `HOLDBACK_DAY` and `HOLDBACK_RULE` in `ObjectTypeEnumDto`.

## [3.0.3](https://github.com/kb-dk/ds-license/releases/tag/ds-license-3.0.3) 2025-12-01

### Added

- Support for supplying holdback category when calculating rights (`POST /rights/calculate`)

## [3.0.1](https://github.com/kb-dk/ds-license/releases/tag/ds-license-3.0.1) 2025-09-01

### Added

- Added new /audit/ path in API
- Added API GET request /audit/auditEntryById returning a single AuditLog by id
- Added API GET request /audit/auditEntriesByObjectId returning a list of all AuditLogs related to a specific object by
  object id.
- Added Audit Logging to all methods changing the configurations through UI or API
- Added and Changed columns to the table AUDITLOG to accommodate the new API calls (**Remember to create new delta
  migrations for OPS**)
- Added id column for holdback_rule table and renamed the table dr_holdback_map to dr_holdback_ranges (*Remember:
  Delta migrations for OPS to be found in rightsmodule_remake_holdback_tables_db.ddl and data is also to be reapplied ie
  run rightsmodule_default_holdbackrulesdata.sql* and rightsmodule_default_holdbackrangesdata.sql)
- Added API GET request `/rights/restrictedId/check/dr-arkiv/{dsId}` returning broadcasts with the same drProductionId

### Changed

- Deleted API request to delete multiple restricted IDs
- Moved storage method that is only used by unit tests to a storage subclass used by unittest. The methods are very
  destructive such as clearing all tables.
- OAuth enabled on all methods except /rights/calculate (and monitor methods). In Ingest (write) environment OAuth must
  be enabled for ds-license as well, since new ds-license-web calls methods that modifies configuration in the database.
  All calls are logged in the audit log with username from Oauth token.
- Deleted redundant audit columns from the restricted_ids table (**Remember: Delta migrations for OPS to be found in
  rightsmodule_remove_redundant_audit_columns.ddl**)
- Changed API for updating restricted_id to use id instead of unique combination of other columns
- Deleted ability to use API for updating platform in restricted_ids
- Refactored HoldbackRanges to use inputDto and outputDto
- Auditlog is now using the objectId for holdback_rule table
- User is now being added to the AuditLog in the storage module, instead of being passed as a parameter through the flow

### Fixed

## [3.0.0](https://github.com/kb-dk/ds-license/releases/tag/ds-license-3.0.0) 2025-06-12

### Added

- Added client method for the APi endpoint: `rights/calculate`

### Changed

- Deletion of rights restrictions now returns the amount of records deleted instead of nothing.

### Fixed

## [1.5.3](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.5.3) 2025-03-05

### Added

- Removed auto generated DsLicenseClient class that was a blocker for better exception handling. All DsLicenseClient
  methods now only throws ServiceException mapped to HTTP status in same way calling the API directly.
- Bumped kb-util to v1.6.9 for service2service oauth support.
- Added injection of Oauth token on all service methods when using DsLicenseClient.
- Added DTO which contains all needed values for calculating rights.
- Added ddl scripts and storage methods for restricted IDs

### Changed

- Bumped SwaggerUI dependency to v5.18.2
- Bumped multiple OpenAPI dependency versions

### Fixed

- Fixed /api-docs wrongly showing petstore example API spec

## [1.5.2](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.5.2) 2025-01-07

### Changed

- Upgraded dependency cxf-rt-transports-http to v.3.6.4 (fix memory leak)

## [1.5.1](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.5.1) 2024-12-02

### Changed

- make all loggers static
- changed spammy log.info to log.debug and added information about user data.

## [1.5.0](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.5.0) 2024-09-10

### Changed

- Bumped kb-util version to improve YAML logging and remove double logging.

### Removed

- Removed non-resolvable git.tag from build.properties

### Added

- Enabled OAuth2 on module. Much is copy-paste from ds-image to see it working in two different modules. Plans are to
  refactor common functionality out into kb-util/template projects. No methods are defined to require OAuth yet!

## [1.4.2](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.4.2) 2024-06-11

- Added YAML property to disable all GUI: gui.adminGuiEnabled=true
- Added YAML property for cache refresh time : cache.reloadInSeconds=300
- Audit log will now show name and email from AD loaded by KeyCloak.
- Access to admin GUI will also required login via KeyCloak. AD realm is configured in the KeyCloak server. direct URL
  and clientSecret must be known my both KeyCloak and LicenseModule.

## [1.4.1](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.4.1) 2024-05-13

### Added

- Added git information to the status endpoint. It now delivers, deployed branch name, commit hash, time of latest
  commit and closest tag
- Bumb sb-parent to v.25
- Added 'integration' tag to some unittests.
- Support for dynamically updating values in OpenAPI spec through internal JIRA
  issue [DRA-139](https://kb-dk.atlassian.net/browse/DRA-139).
- Added sample config files and documentation to distribution tar
  archive. [DRA-415](https://kb-dk.atlassian.net/browse/DRA-415)
- Added POM profiles to control testing

### Changed

- Changed parent POM and thereby nexus repository

### Fixed

- Correct resolving of maven build time in project properties. [DRA-415](https://kb-dk.atlassian.net/browse/DRA-415)
- Switch to nested properties camelCase [DRA-431](https://kb-dk.atlassian.net/browse/DRA-431)

## [1.4.0](https://github.com/kb-dk/ds-license/releases/tag/ds-license-1.4.0) 2024-01-11

### Changed

- logback template changes

## [1.3.1]((https://github.com/kb-dk/ds-license/releases/tag/v1.0.0)) 2024-01-11

- Update exception throwing and catching throughout the service.
- Client jar not longer has logback.xml included. Using maven jar-plugin instead that can handle exclusions.
- Added service endpoints to webapp, which makes the service endpoints reachable.

## [1.3.0]((https://github.com/kb-dk/ds-license/releases/tag/v1.0.0)) 2023-12-05

### Changed

- General style of YAML configuration files, by removing the first level of indentation.

## [1.2.0] - 2023-11-30

### Added

- Ds-license client
- Option for caching to prevent DOS from image zooming calls.

### Changed

- Solr calls changed from GET to POST

## [1.0.0] - YYYY-MM-DD

### Added

- Initial release of <project>

[Unreleased](https://github.com/kb-dk/ds-license/compare/v1.0.0...HEAD)
[1.0.0](https://github.com/kb-dk/ds-license/releases/tag/v1.0.0)
