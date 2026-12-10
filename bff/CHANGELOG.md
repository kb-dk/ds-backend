# Changelog

All notable changes to bff will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [10.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v10.0.0) - 2026-12-02

## [9.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.1) - 2026-11-23

### Changed

- Replaced the `kb-util`/`AutoYAML`-based configuration with [SmallRye Config](https://smallrye.io/smallrye-config/),
  a standalone (non-Quarkus) MicroProfile Config implementation. The previous setup merged several YAML files
  found via a glob (`bff-base.yaml` + `bff-environment.yaml`) at startup, which had become confusing and hard to
  maintain - it was often unclear which file a given value actually came from.
- Exactly one YAML configuration file is now loaded - no more glob/wildcard merging of multiple files. Its path
  must be declared explicitly via the `application-config` entry in the Tomcat context file; wildcards are not
  supported.
- All per-environment overrides and secrets must now also be declared in the Tomcat context file, via a new
  `application-properties-config` entry pointing at a `.properties` file (see
  `bff-application.properties.SAMPLE`). Anything that used to live in the old `bff-environment.yaml` must be
  moved into this file, or it will silently stop being read.
- New context file block (`conf/ocp/bff.xml`):

  ```xml
  <Environment name="application-config"
      value="/app/conf/bff-base.yaml"
      type="java.lang.String"
      override="false"/>
  <Environment name="application-properties-config"
      value="/app/conf/bff-application.properties"
      type="java.lang.String"
      override="false"/>
  ```

## [9.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.0) - 2026-11-13

## [8.0.2](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.2) - 2026-10-26

## [8.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.1) - 2026-10-14

## [8.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.0) - 2026-10-13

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

### Removes

- Removed excessive line breaks.
- Removed `<p>` tag in Javadoc.
- Removed `<p/>` tag in Javadoc.
- Removed `<br>` tag in Javadoc.

## [5.0.0](https://github.com/kb-dk/bff/releases/tag/bff-5.0.0) - 2026-06-10

## [4.0.0](https://github.com/kb-dk/bff/releases/tag/bff-4.0.0) - 2026-01-29

## [3.0.0]

## [1.2.5]

### Changed

- Upgraded dependency cxf-rt-transports-http to v.3.6.4 (fix memory leak)
- Bumped multiple OpenAPI dependency versions

### Fixed

- Fixed inclusion of identical dependencies from multiple sources.
- Fixed /api-docs wrongly showing petstore example API spec
- Fixed problem with proxying https urls

## [1.2.4]

Skipped

## [1.2.3]

### Changed

- enable messages to be an object

## [1.2.2]

### Changed

- make all loggers static

## [1.2.1]

### Changed

- make SecretKey for decrypting singleton for performance

## [1.2.0]

### Added

- added messaging service to BFF

## [1.1.0] - 2024-09-12

### Changed

- Updated KB util version from 1.4.22 to 1.5.11.
- Send Unauthorized on missing, expired cookies and if secret salt has changed
- Proxy error responses from proxied url's in stead of return status 502

### Removed

- Removed non-resolvable git.tag from build.properties
- Removed double logging of part of URLs by bumping kb util to v1.5.10

## [1.0.1] - 2024-05-13

### Added

- Added sample config files and documentation to distribution tar
  archive. [DRA-441](https://kb-dk.atlassian.net/browse/DRA-441)
- Added POM profiles for handling test levels

### Changed

- Change configuration style to camelCase [DRA-431](https://kb-dk.atlassian.net/browse/DRA-431)
- Changed parent POM for release to internal nexus

### Fixed

- Correct resolving of maven build time in project properties. [DRA-441](https://kb-dk.atlassian.net/browse/DRA-441)

## [1.0.0] - YYYY-MM-DD

### Added

- Initial release of <project>

[Unreleased](https://github.com/kb-dk/bff/compare/v1.0.0...HEAD)
[1.0.0](https://github.com/kb-dk/bff/releases/tag/v1.0.0)
