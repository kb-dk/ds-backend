# Changelog

All notable changes to ds-image will be documented in this file.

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
  `ds-image-application.properties.SAMPLE`). Anything that used to live in the old `*-environment.yaml` must be
  moved into this file, or it will silently stop being read.
- New context file block (`conf/ocp/ds-image.xml`):

  ```xml
  <Environment name="application-config"
      value="${user.home}/services/conf/ds-image-behaviour.yaml"
      type="java.lang.String"
      override="false"/>
  <Environment name="application-properties-config"
      value="${user.home}/services/conf/ds-image-application.properties"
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

### Fixed

- Kaltura thumbnail API was changed. Seek parameter overrules thumbnail number id. Only set seek parameter if they are
  positive and not 0.

### Removed

- Removed excessive line breaks.
- Removed `<p>` tag in Javadoc.
- Removed `<p/>` tag in Javadoc.
- Removed `<br>` tag in Javadoc.

## [5.0.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-5.0.0) - 2026-06-10

### Changed

- Removed kaltura dependency.
- Removed most kaltura properties from yaml config. Only ones needed are:  url and partnerId.
- Service method to generate link to thumbnails now takes kalturaId parameter instead of fileId. This is breaking for
  frontend.
- Create minimum client jar. Cross module dependencies uses this new jar instead of the full classes jar.

## [4.0.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-4.0.0) - 2026-01-29

### Fixed

- Fixed DsKalturaClient init

## [3.0.1](https://github.com/kb-dk/ds-image/releases/tag/ds-image-3.0.1) - 2025-09-01

### Changed

- Bump version of dependent modules

## [3.0.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-3.0.0) - 2025-06-12

### Added

- Kaltura thumbnail API extended to two allow seeking between startSeconds and endSeconds into the stream. Default
  behaviour unchanged.
- Added injection of Oauth token on all service methods when using DsImageClient. But no methods are exposed in the
  client.
- Bumped kb-util to v1.6.9 for service2service oauth support.
- Removed auto generated DsImageClient class that was a blocker for better exception handling. All DsImageClient methods
  now only throws ServiceException mapped to HTTP status in same way calling the API directly.
- Integration unittest with OAuth access token. Require kb-util v.1.6.10

### Fixed

- Fixed inclusion of the same dependencies from multiple sources.

## [1.7.2](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.7.2) - 2025-03-05

### Added

- Kaltura thumbnail API extended to two allow seeking between startSeconds and endSeconds into the stream. Default
  behaviour unchanged.
- Added injection of Oauth token on all service methods when using DsImageClient. But no methods are exposed in the
  client.
- Bumped kb-util to v1.6.9 for service2service oauth support.
- Removed auto generated DsImageClient class that was a blocker for better exception handling. All DsImageClient methods
  now only throws ServiceException mapped to HTTP status in same way calling the API directly.

### Changed

- Bumped SwaggerUI dependency to v5.18.2
- Bumped multiple OpenAPI dependency versions

### Fixed

- Fixed /api-docs wrongly showing petstore example API spec
- Fixed that placeholder images for non-existing and not-allowed to view images are shown again.
- Fixed inclusion of the same dependencies from multiple sources.

## [1.7.1](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.7.1) - 2025-01-07

### Changed

- Changed http error code, when thumbnails cant be found at Kaltura from 400 to 404.
- Upgraded dependency cxf-rt-transports-http to v.3.6.4 (fix memory leak)
- Upgraded ds-kaltura to v.1.2.6

## [1.7.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.7.0) - 2024-10-15

### Changed

- Upgraded ds-kaltura to v.1.2.5
- Kaltura client uses kaltura app-tokens instead of mastersecret. Two new properties added: kaltura.token and
  katura.tokenId. Mastersecret can be set to null in property

## [1.6.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.6.0) - 2024-09-10

### Changed

- Upgrade to latest Oauth2 classes

### Removed

- Removed non-resolvable git.tag from build.properties
- Removed double logging of part of the URL by bumping kb util to v1.5.10

## [1.5.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.5.0) - 2024-07-18

### Changed

- Using ds-kaltura client v.1.2.3 instead of custom kaltura client implementation.

### Removed

- Kaltura integration test since this is already done in the ds-kaltura module.

## [1.4.1](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.4.1) - 2024-07-01

- Update dependency ds-license to version 1.4.2

## [1.4.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.4.0) - 2024-07-01

### Changed

- Bumped KB-util version

## [1.3.2](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.3.2) - 2024-05-14

### Added

- Support for dynamically updating values in OpenAPI spec through internal JIRA
  issue [DRA-139](https://kb-dk.atlassian.net/browse/DRA-139).
- Added sample config files and documentation to distribution tar
  archive. [DRA-414](https://kb-dk.atlassian.net/browse/DRA-414)
- Exception handling for unexpected response for Kaltura for id lookup.

### Changed

- bump sbforge-parent to v25
- Change configuration style to camelCase [DRA-431](https://kb-dk.atlassian.net/browse/DRA-431)
- Changed parent POM

### Fixed

- Switch from Jersey to Handy URI Templates to handle parameters containing '{' and for cleaner
  code [DRA-338](https://kb-dk.atlassian.net/browse/DRA-338)
- Correct resolving of maven build time in project properties. [DRA-414](https://kb-dk.atlassian.net/browse/DRA-414)

=======

## [1.3.1](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.3.1) - 2024-02-23

### Changed

- A IIIF or IIIP call will determine it the image call is a thumbnail or fullsize call. If height/width is over a given
  limit it will be classified a fullsize. Call to the licence module for access will then use "Thumbnails" or "Fullsize"
  as presentationtype for the call. So it will be possible only to allow thumbnail calls etc. This implementation is
  very conservative and will determine thumbnail also if most non size-parameters are defined. It is better to be
  conservative and later loosen up than giving too much control over thumbnail extraction.
- new properties to defines maximum size of height/width that defines thumbnail limit.
- Changed port to 9077 to better fit the selection of the other ds services.

### Added

- Accept header transfered to image server request
- Added git information to the status endpoint. It now delivers, deployed branch name, commit hash, time of latest
  commit and closest tag
- Method to get thumbnail links from Kaltura using our external referenceId as identifier. Kaltura thumbnail API only
  supports using internal Kaltura identifier.

## [1.3.0](https://github.com/kb-dk/ds-image/releases/tag/ds-image-1.3.0) - 2024-01-22

### Changed

- logback template changes

## [1.1.0](https://github.com/kb-dk/ds-image/releases/tag/v1.1.0) - 2023-12-05

### Added

- Client for the service, to be used by external projects

### Changed

- General style of YAML configuration files, by removing the first level of indentation.

## [1.0.0] - 2022-08-16

### Added

- Initial release of <project>

[Unreleased](https://github.com/kb-dk/ds-image/compare/v1.0.0...HEAD)
[1.0.0](https://github.com/kb-dk/ds-image/releases/tag/v1.0.0)
