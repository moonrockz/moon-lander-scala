# diagnostics-codecs Specification

## Purpose

Exchange structured failures in a configured headless application.

## Requirements

### Requirement: R28 Exchange structured failures

When a headless application requests JSON diagnostics, the codec SHALL round-trip schema_version 1 application diagnostics and JSONL with logical locations, labels, notes and help. It SHALL reject unsupported versions, malformed fields and unsupported variants with typed errors.

#### Scenario: @j1.diagnose @R28 Exchange structured failures

- **WHEN** a record has an unsupported version or malformed code
- **THEN** the decoder identifies the invalid field
