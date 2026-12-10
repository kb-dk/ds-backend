# Changelog

All notable changes to ds-discover will be documented in this file.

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
  `ds-discover-application.properties.SAMPLE`). Anything that used to live in the old `*-environment.yaml` must
  be moved into this file, or it will silently stop being read.
- New context file block (`conf/ocp/ds-discover.xml`):

  ```xml
  <Environment name="application-config"
      value="${user.home}/services/conf/ds-discover-behaviour.yaml"
      type="java.lang.String"
      override="false"/>
  <Environment name="application-properties-config"
      value="${user.home}/services/conf/ds-discover-application.properties"
      type="java.lang.String"
      override="false"/>
  ```

## [9.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.0) - 2026-11-13

## [8.0.2](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.2) - 2026-10-26

### Changed

- Changed `fq` from 1000 characters to 1050, because frontend with `rerun_cluster_id` is hitting the limit of `fq`
  characters.

## [8.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.1) - 2026-10-14

## [8.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.0) - 2026-10-13

### Added

- Added `rerun_cluster_id` and `rerun_cluster_id_count` to `SolrShield` so it is possible to use them in `Solr` search.

## [7.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v7.0.0) - 2026-09-28

### Changed

- Removed `kb-util` dependency and moved classes to `ds-shared`.

## [6.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v6.0.0) - 2026-08-19

### Added

- Added line break before `@param` in Javadocs
- Added line break before `@return` in Javadocs

### Changed

- Formatted `openapi` file.
- Added hyphen between `human-readable` in `pom.xml`.
- Formatted `pom.xml`.
- Make java multiline comment to Javadocs.

### Removed

- Removed excessive line breaks.
- Removed `<p>` tag in Javadoc.
- Removed `<p/>` tag in Javadoc.
- Removed `<br>` tag in Javadoc.

## [5.0.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-5.0.0) - 2026-06-10

### Changed

- Create minimum client jar. Cross module dependencies uses this new jar instead of the full classes jar.
- Per-collection SolrShield support. Each Solr collection in `ds-discover-behaviour.yaml`
  may now declare its own shield via a new optional `shield:` key pointing at a standalone shield YAML (path absolute or
  relative to the `ds-discover-*.yaml` files). Collections without a `shield` key run without shielding.
  ([DRA-1788](https://kb-dk.atlassian.net/browse/DRA-1788))
- Config changes:
  - New standalone shield config file `conf/solrshield-ds.yaml` (replaces the old
    `conf/ds-discover-base-solrshield.yaml` wrapping layout — shield YAML is now root-level, with no wrapping key)
  - Removed the global `solr.extraAllowedParameters` list from `ds-discover-behaviour.yaml`. Replaced by a
    per-collection `passthroughParameters` list inside each shield's YAML, so pass-through rules now travel with the
    shield they apply to.

## [4.0.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-4.0.0) - 2026-01-29

## [3.0.1](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-3.0.1) - 2025-09-01

- bumped dependency modules in pom

## [3.0.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-3.0.0) - 2025-06-12

## Added

- Integration unittest with OAuth access token. Require kb-util v.1.6.10

### Changed

- ServiceConfig singleton as in other ds-modules. SolrManager will no longer automatic register changes in
  configuration. If solr collection name or url is changed, ds-discover most be restarted
- SolrShield disabled since configuration is not initialised. see: https://kb-dk.atlassian.net/browse/DRA-1788

## [1.5.3](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.5.3) - 2025-03-20

### Changed

- SolrShield now enabled by default.
- SolrShield score reduced for start parameter and number of rows.
- Bumped SwaggerUI dependency to v5.18.2
- Bumped multiple OpenAPI dependency versions.

### Fixed

- Fixed /api-docs wrongly showing petstore example API spec.
- Fixed resolving of same jars from multiple locations.

## [1.5.2](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.5.2) - 2025-03-05

### Changed

- SolrShield now enabled by default
- Bumped SwaggerUI dependency to v5.18.2
- Bumped multiple OpenAPI dependency versions
- Added injection of Oauth token on all service methods when using DsDiscoverClient. But no methods for new are exposed
  in the client.
- Bumped kb-util to v1.6.9 for service2service oauth support.
- Removed auto generated DsDiscoverClient class that was a blocker for better exception handling. All DsDiscoverClient
  methods now only throws ServiceException mapped to HTTP status in same way calling the API directly.

## [1.5.1](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.5.1) - 2025-01-07

### Changed

- fixed genre_sub misspelling in solrshield.yaml
- Upgraded dependency cxf-rt-transports-http to v.3.6.4 (fix memory leak)

## [1.5.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.5.0) - 2024-11-25

### Added

- Added filtering to suggest component, to make it only suggest documents, that the caller are able to query for.
- Minimum suggest characters increased from 2 to 3 in ds-discover-behaviour.yaml
- make all loggers static

## [1.4.1](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.4.1) - 2024-10-15

### Added

- The SolrService class now delivers the correct error message and status code from solr, when the backing solr throws
  an HTTP code outside the range 200-299.

## [1.4.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.4.0) - 2024-09-10

### Added

- Enabled OAuth2 on /select (solrSearch) endpoint. Much is copy-paste from ds-image to see it working in two different
  modules. Plans are to refactor common functionality out into kb-util/template projects.

### Changed

- TimeMap moved to kb-util

### Removed

- Removed non-resolvable git.tag from build.properties
- Removed double logging of part of the URL by bumping kb util to v1.5.10

## [1.3.2](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.3.2) - 2024-07-17

### Added

- Allow sort parameters to solr

### Changed

- Ds-present dependency bumb to v2.0.0

## [1.3.1](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.3.1) - 2024-07-01

### Changed

- Update dependency ds-license to version 1.4.2
- Update dependency ds-present to version 1.9.0

## [1.3.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.3.0) - 2024-07-01

### Changed

- Bumped kb-util version

## [1.2.5](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.2.5) - 2024-06-18

### Added

- Yaml configuration updated with list of additional allowed Solr query parameters (solr.extraAllowedParameters).
  SolrShield will also allow these parameters can be returned from Solr.

## [1.2.4](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.2.4) - 2024-06-12

### Changed

- Changed logging dependencies

## [1.2.3](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.2.3) - 2024-05-14

### Added

- Support for dynamically updating values in OpenAPI spec through internal JIRA issue [DRA-139](https://kb-dk.atlassian.net/browse/DRA-139).
- spellcheck.maxCollationRetries=10 is injected per default for Solr /select [DRA-319](https://kb-dk.atlassian.net/browse/DRA-319)
- Added sample config files and documentation to distribution tar archive. [DRA-413](https://kb-dk.atlassian.net/browse/DRA-413)

## Changed

- Switch from snake_case and nospace to camelCase [DRA-431](https://kb-dk.atlassian.net/browse/DRA-431)
- Changed default param values for /select endpoint to match default solr
  configuration. [DRA-564](https://kb-dk.atlassian.net/browse/DRA-564)
- Changed parent POM [DRA-590](https://kb-dk.atlassian.net/browse/DRA-592)

### Fixed

- Switch from Jersey to Apache URI Builder to handle parameters containing '{' [DRA-338](https://kb-dk.atlassian.net/browse/DRA-338)
- Correct resolving of maven build time in project properties. [DRA-413](https://kb-dk.atlassian.net/browse/DRA-413)

## [1.2.2](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.2.2) - 2024-03-11

### Added

- SolrShield implemented for basic search + facet. Currently set to log the result instead of potentially rejecting
  calls to select/
- Support for transforming raw solr schemas with comments in processing instructions to HTML and Markdown.

## [1.2.1](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.2.1) - 2024-02-02

- Added git information to the status endpoint. It now delivers, deployed branch name, commit hash, time of latest
  commit and closest tag
- Added spellcheck parameters to /select method method when querying Solr

## [1.2.0](https://github.com/kb-dk/ds-discover/releases/tag/ds-discover-1.2.0) - 2024-01-22

### Added

- Client for the service, to be used by external projects
- Solr Suggest API method

### Changed

- logback template changes

## [1.1.0](https://github.com/kb-dk/ds-discover/releases/tag/v1.1.0) - 2023-12-05

## [1.0.0] - 2022-05-16

### Added

- Initial release of <project>

[Unreleased](https://github.com/kb-dk/ds-discover/compare/v1.0.0...HEAD)
[1.0.0](https://github.com/kb-dk/ds-discover/releases/tag/v1.0.0)
