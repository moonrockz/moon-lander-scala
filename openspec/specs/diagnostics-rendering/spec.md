# diagnostics-rendering Specification

## Purpose

Read a failure safely in a configured headless application.

## Requirements

### Requirement: R29 Read a failure safely

When presenting diagnostics the pure renderer SHALL provide typed blocks and a deterministic single-line summary with location, severity, code and message, escaping terminal controls. The launcher SHALL retain legacy output by default and offer JSONL on stderr with unchanged exit codes.
In JSONL mode the launcher SHALL reserve stderr for complete diagnostic records, suppressing human traces and stderr logs.

#### Scenario: @j1.correct @R29 Read a failure safely

- **WHEN** check fails before startup and the operator corrects the file and retries
- **THEN** only the failing run emits an error and the corrected command succeeds
