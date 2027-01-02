# Spec Delta

## MODIFIED Requirements

### Requirement: R349 One file writer on each target

The file writer and its test file system SHALL be one portable source for JVM, Scala.js and Scala Native, with no `java.nio` call. WHEN the file writer suite runs on each target, each target SHALL pass the same tests with the same leaf count. The JVM file destination SHALL be `FileOutput` over a `FileIo[Path]` adapter, and that adapter SHALL pass `FileIoContract` of `moon-lander-logging-tck`.

#### Scenario: @j1.file-parity @R349 The file writer runs on all targets

- **WHEN** the file writer suite runs on JVM, Scala.js and Scala Native, and a session with the JSON Lines set `acme`, `DailyAndSize` at 150 bytes and `KeepNewest(2)` takes two events at 2026-10-27 and one event at 2026-10-28, in a directory that holds the files of 2026-10-25 and 26 and `acme-old.jsonl`
- **THEN** each target confirms 3 records and leaves `acme-20261027_001.jsonl`, `acme-20261028.jsonl` and `acme-old.jsonl`, with the same leaf count

#### Scenario: @j1.file-parity @R349 The JVM adapter passes the file system contract

- **WHEN** `JvmFileIoTest` runs `FileIoContract` with `JvmFiles.fileIo()` on a temporary directory of the process
- **THEN** each leaf of the contract passes, and the contract source has no `java.nio` call

### Requirement: R640 The module of the log on each target

`moon-lander-logging` SHALL give the log API, the formats and the rolling plan. `moon-lander-logging-sinks` SHALL add the session, its settings, and the console and files of the runtime that it is built for. `moon-lander-logging-config` SHALL add the settings reader. None SHALL bring the host, and only the last SHALL bring the configuration. In a browser the formats SHALL work, no console or file SHALL be used by itself, and a Node.js destination installed there SHALL report a failure.

#### Scenario: @j1.log-targets @R640 A library imports only logging

- **WHEN** a library that has only `moon-lander-logging` names a logger and a format, and then a session, console settings, the settings reader, a configuration path, the host and the terminal interface
- **THEN** the logger and the format compile, and no other name does. The module brings `kyo-core`, which holds `Sync` and `Async` in one artifact, and `moon-lander-diagnostics`. `PORTING.md` records that difference

#### Scenario: @j1.log-targets @R640 Standalone sinks do not import the application host

- **WHEN** a program that has only `moon-lander-logging-sinks` names a session, a console and a file destination, and then the host, a configuration path and the settings reader
- **THEN** the first three compile and the other ones do not

#### Scenario: @j1.log-targets @R640 The settings reader does not import the application host (Scala only)

- **WHEN** a program that has only `moon-lander-logging-config` names the settings reader, a configuration path and a session, and then the host
- **THEN** the first three compile and the host does not

#### Scenario: @j1.log-targets @R640 Portable settings and explicit runtime target limits

- **WHEN** a program names the settings, the report, and the console and file adapters of the JVM, of Node.js and of Scala Native on each target
- **THEN** the settings and the report compile on each target, and an adapter compiles only on its own target

#### Scenario: @j1.log-targets @R640 Unsupported browser runtime

- **WHEN** a page in Chromium, Firefox or WebKit formats an event, opens a session with no destination, and opens one with the console and a file of Node.js
- **THEN** the three texts are right, the first session accepts nothing, the second one reports a failed write for `stderr` and a failed operation for the file, and the console of the page has no line
