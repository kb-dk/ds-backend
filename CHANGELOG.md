# Changelog

All notable changes to ds-parent will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- New module `ds-reporting` with a daily availability snapshot: the ids "everybody" can find are stored as availability periods in a separate ds-reporting database, with migrations shipped as `ds-reporting-<version>-flyway.zip`.
- ds-datahandler endpoint `POST /reporting/availabilitySnapshot` and job category `AVAILABILITY_SNAPSHOT`. Needs the config keys `reporting.licenseUrl` and `db_reporting.url`, `db_reporting.username`, `db_reporting.password`.

## [9.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.1) - 2026-11-23

## [9.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v9.0.0) - 2026-11-13

## [8.0.2](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.2) - 2026-10-26

## [8.0.1](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.1) - 2026-10-14

### Added

- Added documentation about how to use `Flyway` migration.

## [8.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v8.0.0) - 2026-10-13

## [7.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v7.0.0) - 2026-09-28

- refactored and cleaned up preservica2schemaorg.xsl. A full reindexing should be done after release and it should be verified that search still performs as expected

## [6.0.0](https://github.com/kb-dk/ds-backend/releases/tag/v6.0.0) - 2026-08-19

### Added

- Added `Docker` support that spins up the whole `DR-archive` platform with `Docker Compose`.

### Changed

- Added `description` and `name` in `pom.xml`.
- Formatted `pom.xml`.
