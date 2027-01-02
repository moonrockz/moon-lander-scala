# Spec Delta

## ADDED Requirements

### Requirement: R629 Typed settings of a session

`Limits.create` SHALL accept queue and record limits of 1 and more, a record limit that is not above the queue limit, and a drain limit above zero that has an end. Each other value SHALL give a `LimitError` with that value and the broken rule. `LoggingSettings.withFiles` SHALL refuse two destinations that use one file set in one directory, and SHALL name both. The standard settings SHALL be valid typed values.

#### Scenario: @j1.log-settings @R629 Invalid limits fail before work starts

- **WHEN** a program asks for 0 events, -1 bytes, a record of 0 bytes, a drain limit of zero or with no end, a file of 0 bytes or -1 kept files
- **THEN** each call gives a typed error with the input and its rule. No call is an effect, so no output is open

#### Scenario: @j1.log-settings @R629 Typed defaults

- **WHEN** a program takes `LoggingSettings.standard`
- **THEN** it has a console on standard error with `Auto`, `Literate` and `Information`, no file, 1024 events, 8388608 bytes, 1048576 bytes for a record and 5 seconds. A new file destination has text, a daily roll at 10485760 bytes and the default retention

#### Scenario: @j1.log-settings @R629 two file destinations cannot share a file set, but the formats can share a directory (pinned test)

- **WHEN** a program gives a text and a JSON Lines destination of the stem `acme` in `/logs`, and then a second text destination of that stem
- **THEN** the first two are accepted, and the third gives `DuplicateFileSet` with both names and the file set, and its message has `acme.log.lock`. In another directory it is accepted

#### Scenario: @j1.log-settings @R629 the other rows of settings_test.mbt (pinned tests)

- **WHEN** the limits, the JSON layouts, the log directory, the filter rules and the context option of the pinned tests are built
- **THEN** each one gives the value or the typed error of its pinned row


### Requirement: R630 Names of the destinations of a program

`SinkName.parse` SHALL refuse a name that is empty or has only white space, and a name with a NUL or another control character. The `SinkNameError` SHALL have the input and the broken rule, and its message SHALL show control characters as escapes. The name of a custom destination SHALL be in its failures and its report.

#### Scenario: @j1.log-settings @R630 Invalid custom sink names fail at parse time

- **WHEN** a program parses the empty text, three spaces and `bad\nname`
- **THEN** the errors have that input with the rule `Blank`, `Blank` and `Control`, and the last message is `Invalid sink name "bad\nname": the name has a control character`

#### Scenario: @j1.log-settings @R630 Valid custom sink name formats in reports

- **WHEN** the destination `browser-console` has a failed write
- **THEN** its failure and the message of the report are `logging: write failed for custom browser-console: blocked`, and the counts have the name `browser-console`


### Requirement: R631 One captured record for each accepted event

A session SHALL take one time, one sequence number and the text of the error when it accepts an event, before the event enters the queue. Each destination SHALL get that same record. The time SHALL be the time of acceptance and not of the write.

#### Scenario: @j1.log-session @R631 A delayed write retains its timestamp

- **WHEN** an event is accepted at 2026-10-27T23:59:59.999Z while the console stalls, and the writer writes it after midnight to the console and a daily file
- **THEN** both lines have the accepted time, and the file is `acme-20261028.log`, the one of the day of the write

#### Scenario: @j1.log-session @R631 Two destinations observe one record

- **WHEN** an event with a category, a context property, an argument and an error goes to a console and a file
- **THEN** both get an equal record with the same time, sequence, level, category, template, properties, message and error text

#### Scenario: @j1.log-session @R631 capture keeps each part of the event and the error text of that time (pinned test)

- **WHEN** the text of an error changes after the event is accepted and before it is written
- **THEN** the record has the text from before


### Requirement: R632 Bounded delivery that raises nothing

A log call SHALL return without waiting for a write. A session SHALL limit the number of accepted events that wait and the bytes of their texts for all destinations, with the record that is being written. An event that does not fit SHALL be dropped and counted as `full`. A record above its own limit SHALL be counted as `oversized`. Neither SHALL remove an earlier record.

#### Scenario: @j1.log-session @R632 A slow writer cannot grow the queue without limit

- **WHEN** the writer stalls, and five events come to a session with room for two events and to one with room for the bytes of two
- **THEN** each call returns, each session counts 2 accepted and 3 full, and after the stall each destination has the first two events in order

#### Scenario: @j1.log-session @R632 A record exceeds its own limit

- **WHEN** a session with a record limit of 40 bytes gets a short event, a longer one and a short one while its writer stalls
- **THEN** the longer one is counted as oversized, and the other two are written whole and in order

#### Scenario: @j1.log-session @R632 the byte limit counts every destination and the in-flight record (pinned test)

- **WHEN** events of 30 bytes go to two destinations with a limit of 150 bytes, and one more comes while the first is being written
- **THEN** two events are accepted and four are full

#### Scenario: @j1.log-session @R632 a record at each byte limit fits, and a written record gives its bytes back (Scala only)

- **WHEN** three events of 30 bytes come to a stalled session with limits of 30 bytes for a record and 60 for the queue, and one more comes after a drain
- **THEN** the first two are accepted, the third is full, and the one after the drain is accepted and written

#### Scenario: @j1.log-session @R632 a log call from the observer or from the text of an error is dropped as reentrant (pinned tests)

- **WHEN** the failure observer or the text function of an error logs to the same session
- **THEN** that event is counted as reentrant and is not written


### Requirement: R633 Drain and close

`drain` SHALL wait for the events that were accepted before it and not for later ones. `close` SHALL stop the acceptance, write what was accepted within the drain limit, close each destination one time and give the report. A later `close` SHALL give the same report. After a close each level SHALL be disabled, and a direct `receive` SHALL be counted as `rejected` and raise nothing.

#### Scenario: @j1.log-session @R633 Producers continue during drain

- **WHEN** five events wait behind a stalled write, a drain starts, and a producer logs until the drain has ended
- **THEN** the drain ends with the session open and the five events written

#### Scenario: @j1.log-session @R633 Repeated close and writes after close

- **WHEN** a program closes a session two times, logs with a level method and then gives an event to `receive`
- **THEN** the two reports are equal, the destination closes one time, the level method reads none of its arguments, the report after `receive` differs only in 1 rejected event, and nothing raises

#### Scenario: @j1.log-session @R633 a drain timeout ends close and counts the records it did not write (pinned tests)

- **WHEN** a write never ends, in the first or in the second destination, and the drain limit passes
- **THEN** the report has `TimedOut` and the unwritten events of each destination, a record that the first destination has is not counted again for it, and a later drain returns at once

#### Scenario: @j1.log-session @R633 an interrupted close and a body that fails (pinned tests)

- **WHEN** the fiber of a close is interrupted while the writer stalls, or the body of a scope with a session fails
- **THEN** the accepted events are written and the destination closes one time


### Requirement: R634 Filters of a session and of a destination

A destination with its own rules SHALL use them, and each other one SHALL use the rules of the session. `enabledFor` SHALL be true only when the session is open and a destination that has not failed accepts the category and the level. A change of the rules of a running session SHALL hold for the next log call, with no restart of the writer.

#### Scenario: @j1.log-session @R634 SessionLogger fast-paths disabled categories

- **WHEN** each destination of a session refuses `Debug` for `morphir.http`, and a program logs at that level in that category
- **THEN** `enabledFor` is false, the value of the argument is not read, and the session counts nothing

#### Scenario: @j1.log-session @R634 Existing minimum parameter stays compatible

- **WHEN** a console has `FilterRules.fromLevel(Warning)` and a file has `FilterRules.fromLevel(Debug)`, and an event of each level comes with and without a category
- **THEN** each one writes the events at its level and above, and the rules equal a default of `AtLeast` with no category

#### Scenario: @j1.log-session @R634 Live switch enables debug records in an active session

- **WHEN** a session at `Warning` gets a debug event of `morphir.build`, its rules then permit `Debug` there, and a second one comes
- **THEN** only the second event is accepted and written, and the session closes with one written record

#### Scenario: @j1.log-session @R634 filter switch mutation during the capture cannot admit a zero-destination record (pinned test)

- **WHEN** the rules become `off` while the session captures an accepted event
- **THEN** the event is written to the destination that accepted it


### Requirement: R635 Destinations of a program

A program SHALL be able to give a session its own destination with a name, a filter, a render function and an effect that writes. The write SHALL get the captured record and its text. A write that fails SHALL stop only that destination, SHALL NOT be tried again, and SHALL be in the report with its operation and its error text.

#### Scenario: @j1.log-session @R635 Custom destination receives structured record and rendered line

- **WHEN** the destination `devtools` gets an event with an argument, a warning, and an error with a category and a context property
- **THEN** each write has the record with its level, time, category, properties, context and error text, and the text that the destination rendered, and the report has the target `custom devtools` with 3 written events

#### Scenario: @j1.log-session @R635 Custom destination failure isolates and reports without stopping others

- **WHEN** the destination `telemetry` fails at its second of four events, and a console takes all of them
- **THEN** the console has four events, `telemetry` has 1 written and 3 lost after two attempts, the observer gets one failure, and the report has `logging: write failed for custom telemetry: disk full`


### Requirement: R636 A session on each target with no I/O of its own

A session SHALL run on the JVM, on a JavaScript runtime and on Scala Native with the clock of Kyo, so that a test controls its time. It SHALL have only the destinations that the program gives it.

#### Scenario: @j1.log-session @R636 Session package runs on wasm-gc under virtual time

- **WHEN** on each target of Scala a session with a drain limit of 50 ms has one destination in memory and one that stalls, and the clock of the test moves 50 ms
- **THEN** the first destination has one written and one unwritten event, the second has two unwritten ones, the report has `TimedOut`, and no real time passed for the limit. Scala has no wasm-gc target

#### Scenario: @j1.log-session @R636 Session package builds on all four targets without OS I/O

- **WHEN** a program opens a session with no destination, logs and closes it, on each target of Scala
- **THEN** no level is enabled, nothing is accepted, and the report is closed with no destination


### Requirement: R637 The records of a log file

`Format.json` SHALL write one JSON object and a line feed for each event, with its time, level, category, template, message, properties and error text, and no raw control character. Schema version 1 SHALL be the default and have all properties in order. `JsonProperties.NamedObject` SHALL write version 2. `Format.text` SHALL write the time in UTC, the level code, the category, the message and the indented error text with no style.

#### Scenario: @j1.log-records @R637 Structured values survive JSON output

- **WHEN** an event has a number, an object with an array, a null and a boolean, two properties `Name`, and an error of two lines
- **THEN** the decoded line has version 1, each property in order with its JSON type, both properties `Name`, and the whole error text

#### Scenario: @j1.log-records @R637 Named JSON output

- **WHEN** an event with two properties `Name` is written with each layout
- **THEN** version 2 has the last `Name` in `properties` and both values in `duplicateProperties`, and its other fields equal those of version 1

#### Scenario: @j1.log-records @R637 Human-readable file output

- **WHEN** the pinned event of a failed compilation is written as text
- **THEN** the line has the time in UTC, `[ERR]`, the category and the message, and each line of the error has four more spaces

#### Scenario: @j1.log-records @R637 the rows of json_test.mbt (pinned tests)

- **WHEN** the pinned events, an event with no category and no property, one with escapes and one with numbers that are not finite are written
- **THEN** the lines equal the pinned ones, and a number that is not finite is null


### Requirement: R638 The context in the records of a log file

`Format.json` SHALL write the context properties of an event, from the outer one to the inner one, before the properties of its template. An event with no context SHALL give the line that it gave before the context existed.

#### Scenario: @j1.log-records @R638 JSON Lines v1 includes context before event properties

- **WHEN** an event has the context `RequestId` with `req-42` and the template `Loaded {Count}` with 3
- **THEN** the decoded line has version 1 and the properties `RequestId` and `Count` in that order

#### Scenario: @j1.log-records @R638 Event without context keeps identical JSON Lines output

- **WHEN** the pinned event `Loaded 3 files from src` is written with each layout
- **THEN** each line equals the pinned line byte for byte


### Requirement: R639 The context in the text of a destination

A console and a text file SHALL write the context only when their settings ask for it. The context SHALL then be on the first line, from the outer property to the inner one, with control characters as visible text and each style ended before the line end.

#### Scenario: @j1.log-records @R639 Default console and text output stay unchanged

- **WHEN** an event with the context `RequestId` goes to a console and a text file with their standard settings
- **THEN** each line equals the line of the same event with no context

#### Scenario: @j1.log-records @R639 Opt-in context rendering escapes terminal control characters

- **WHEN** both ask for the context, and the context has `RequestId` with `req-42` and `Note` with `ESC[2J`
- **THEN** each line ends with `{RequestId=req-42 Note=\x1b[2J}`, and the literate line has only the escape characters of its styles


### Requirement: R640 The module of the log on each target

`moon-lander-logging` SHALL give a program the log API, the session and its settings on each target, and the console and the files of a runtime only on the target of that runtime. It SHALL NOT bring the host. In a browser the formats SHALL work, no console or file SHALL be used by itself, and a Node.js destination that a program installs there SHALL report a failure.

#### Scenario: @j1.log-targets @R640 A library imports only logging

- **WHEN** a library that has only this module names a logger, and then the host or the terminal interface
- **THEN** the logger compiles and the other two do not. The module also brings `moon-lander-config` and the sinks, which the pinned root does not. `PORTING.md` records that difference

#### Scenario: @j1.log-targets @R640 Standalone sinks do not import the application host

- **WHEN** a program that has only this module names a session, a console and a file destination, and then the host
- **THEN** the first three compile and the host does not

#### Scenario: @j1.log-targets @R640 Portable settings and explicit runtime target limits

- **WHEN** a program names the settings, the report, and the console and file adapters of Node.js and of Scala Native on each target
- **THEN** the settings and the report compile on each target, and an adapter compiles only on its own target

#### Scenario: @j1.log-targets @R640 Unsupported browser runtime

- **WHEN** a page in Chromium, Firefox or WebKit formats an event, opens a session with no destination, and opens one with the console and a file of Node.js
- **THEN** the three texts are right, the first session accepts nothing, the second one reports a failed write for `stderr` and a failed operation for the file, and the console of the page has no line


## MODIFIED Requirements

### Requirement: R347 Retention at each open

WHEN an open succeeds, also the first open after a restart, the writer SHALL delete the files that `FileSet.retention` selects, before it writes the record. WHEN an open fails, the writer SHALL delete nothing. WHEN a record is appended, the writer SHALL NOT list or delete. IF the listing or a deletion fails, THEN the writer SHALL report a `ListDirectory` or `DeleteOldFile` fault as a warning, keep the record in the open file and stay healthy.

#### Scenario: @j1.file-retain @R347 a replacement that cannot open stops the file and skips retention (pinned test)

- **WHEN** `/logs` holds `acme-20261020.log` and `acme-20261021.log`, the open of `acme-20261027_001.log` fails with `EACCES: permission denied`, and a session with `DailyAndSize` at 40 bytes and `KeepNewest(2)` takes three events
- **THEN** `/logs` holds `acme-20261021.log` and `acme-20261027.log`, the fault is `OpenFile` with the subject `acme-20261027_001.log`, and the counts are 1 confirmed and 2 lost

#### Scenario: @j1.file-retain @R347 a deletion failure is reported and the active file keeps the event (pinned test)

- **WHEN** `/logs` holds the files of 2026-10-20, 21 and 22, the deletion of `acme-20261020.log` fails with `EBUSY: resource busy`, and a session with `KeepNewest(2)` takes the event `kept`
- **THEN** `/logs` holds `acme-20261020.log`, `acme-20261022.log` and `acme-20261027.log` with the line of `kept`, the warning is `DeleteOldFile` with the subject `acme-20261020.log`, the delivery is a success, and no record is lost

#### Scenario: @j1.file-retain @R347 retention leaves links, directories, unrelated files and other sets (pinned test)

- **WHEN** `/logs` holds the link `acme-20261001.log`, the directory `acme-20261002.log`, `acme-old.log`, `acmex-20261003.log`, `acme-20261004.jsonl`, `acme-20261005.log.bak`, `acme-20261006.log` and `acme-20261007.log`, and a session with `KeepNewest(2)` takes one event
- **THEN** only `acme-20261006.log` is deleted

#### Scenario: @j1.file-retain @R347 keep all deletes nothing (pinned test)

- **WHEN** `/logs` holds `acme-20261001.log`, and a session with `KeepAll` takes one event
- **THEN** `/logs` holds `acme-20261001.log` and `acme-20261027.log`, and the writer lists one time, for the plan

#### Scenario: @j1.file-retain @R347 Retention keeps the active file and the newest n - 1 other files (pinned source)

- **WHEN** `/logs` holds the files of 2026-10-26, 28 and 29, and a writer with `Daily` and `KeepNewest(2)` writes at 2026-10-27
- **THEN** `/logs` holds `acme-20261027.log`, `acme-20261029.log` and the marker

#### Scenario: @j1.file-retain @R347 Retention runs after each open and before the write, also at a restart (pinned source)

- **WHEN** `/logs` holds `acme.log` and `acme_001.log`, each with one line of 33 bytes, no write can add a byte, and a writer with `Size` at 40 bytes and `KeepNewest(1)` writes one record
- **THEN** the steps after the listing are `open acme_002.log`, `list /logs`, `remove acme.log`, `remove acme_001.log` and `write acme_002.log`, and the write fails with `Write` and `ENOSPC: no space left on device (after 0 bytes)`

#### Scenario: @j1.file-retain @R347 A listing failure in the retention is a warning and deletes nothing (pinned source)

- **WHEN** `/logs` holds `acme-20261020.log`, the second listing fails with `EIO: listing failed`, and a writer with `KeepNewest(1)` writes the record `kept`
- **THEN** the write has the warning `ListDirectory` with the subject `/logs` and no stopping fault, `acme-20261027.log` holds the record, and no file is removed

#### Scenario: @j1.file-retain @R347 An append runs no retention, and each roll runs it one time (pinned source)

- **WHEN** a writer with `Size` at 70 bytes and `KeepNewest(2)` writes four records, where the first two fit one file
- **THEN** the first two records cause 2 listings, the four records cause 4 listings, the only removal is `acme.log`, and `/logs` holds `acme_001.log`, `acme_002.log` and the marker

#### Scenario: @j1.file-retain @R347 the retention deletes only old regular files that the file set owns

- **WHEN** a directory on an adapter under `FileIoContract` holds `acme.log`, the directory `acme_001.log`, `acme_002.log`, `acme_003.log`, `acme-old.log`, `acme.log.bak`, `acme_04.log`, `other.log` and the directory `notes`, and a writer with a limit of 4 bytes and `KeepNewest(2)` writes `new`
- **THEN** only `acme.log` and `acme_002.log` are deleted, `acme_003.log` keeps `old3`, and `acme_004.log` holds `new`

#### Scenario: @j1.file-retain @R347 Keep the open file and the newest other file of the set

- **WHEN** the log directory holds `acme.log`, the directory `acme_001.log`, `acme_002.log`, `acme_003.log`, `acme-old.log` and `acme_04.log`, and a JVM writer with a limit of 4 bytes and `KeepNewest(2)` writes `new`
- **THEN** the directory holds only `acme-old.log`, `acme.log.lock`, `acme_001.log`, `acme_003.log`, `acme_004.log` and `acme_04.log`

#### Scenario: @j1.file-retain @R347 Retention deletion fails

- **WHEN** the set `acme` rolls at 4 bytes and keeps 1 file, the old `acme.log` cannot be deleted, and the events `first` and `second` come
- **THEN** each of the two rolls gives one `DeleteOldFile` warning with the subject `acme.log` and the error text, no failure stops the file, both events are written, and `acme_002.log` holds `second`

### Requirement: R353 The rolling file scenarios on each target

`FileDeliveryContract[P]` SHALL assert the pinned written-file scenarios listed in `PORTING.md` through `Session` and `FileOutput.destination` on a real directory with a controlled clock and independent reads. Process death and injected session failures SHALL remain outside this contract. It SHALL have the same number of leaves for each `OwnershipRule`. The JVM, Node.js and Scala Native adapters SHALL each pass it.

#### Scenario: @j1.files-deliver @R353 One day has several size rolls, and the first event of the next day opens the file of that day

- **WHEN** a session with the JSON Lines set `acme`, named properties and a daily policy with a limit of 700 bytes takes 7 events at 2026-10-27T14:23:07.024Z, drains, and takes 2 events at 2026-10-28T00:00:00Z
- **THEN** the files of the first day are `acme-20261027.jsonl`, `acme-20261027_001.jsonl` and so on with no gap, the second day has only `acme-20261028.jsonl` with `record 7` and `record 8`, no file with two records is above 700 bytes, a file rolls only when the next record does not fit, and the 9 decoded records have schema version 2 and the numbers 0 to 8 in order

#### Scenario: @j1.files-deliver @R353 A backward clock does not reopen an older period

- **WHEN** a session with the daily text set `acme` takes `day 28` at 2026-10-28T00:00:00Z, drains, and takes `back on day 27` at 2026-10-27T14:23:07.024Z
- **THEN** the directory holds only the file `acme-20261028.log`, apart from the marker, with the lines `2026-10-28T00:00:00.000Z [INF] day 28` and `2026-10-27T14:23:07.024Z [INF] back on day 27`

#### Scenario: @j1.files-deliver @R353 Record larger than the file limit

- **WHEN** a session with the text set `acme` and a size limit of 16 bytes takes `larger than the limit` and `next`
- **THEN** `acme.log` holds the whole first line, and `acme_001.log` holds the second line

#### Scenario: @j1.files-deliver @R353 No event means no file output

- **WHEN** a session with the set `acme` in the missing directory `var/logs` opens and closes with no event
- **THEN** the session accepted 0 events, and no directory `var` appears

#### Scenario: @j1.files-deliver @R353 Concurrent owner: a second session fails, removes no marker and changes no file

- **WHEN** a first session writes `first` to the daily set `acme` and drains, a second session on the same set takes `second` and `again` and closes, the first takes `more` and closes, and a third session takes `third`
- **THEN** the second session accepted `second`, and also `again` when it came before the failure, has one `AcquireOwnership` failure for `file.acme`, and counts each accepted event as lost and none as confirmed, the directory holds `acme-20261027.log` and `acme.log.lock` while the first session is active, and the file holds `first`, `more` and `third` at the end

#### Scenario: @j1.files-deliver @R353 A file without a lock: a marker with no owner does not stop the session

- **WHEN** the rule is `Lock`, the directory holds `acme.log.lock` with `left by a crash` and `acme-20261027.log` with `old`, and a session takes `after the crash`
- **THEN** the session accepted 1 event with no failure, the directory holds the same two entries, and the file holds `old` and the new line

#### Scenario: @j1.files-deliver @R353 A stale ownership marker stops the session, and the marker and the files stay

- **WHEN** the rule is `Marker`, the directory holds `acme.log.lock` with `left by a crash` and `acme-20261027.log` with `old`, and a session takes `after the crash` and `again`
- **THEN** the session accepted `after the crash`, and also `again` when it came before the failure, has one `AcquireOwnership` failure for `file.acme` and counts each accepted event as lost, the directory holds the same two entries, the file holds only `old`, and the marker holds `left by a crash`

#### Scenario: @j1.files-deliver @R353 Restart after a clean close continues the newest file and truncates nothing

- **WHEN** a session with the text set `acme` and a size limit of 80 bytes takes `one`, `two` and `three` and closes, and a second session takes `four` and `five`
- **THEN** after the first close `acme.log` holds `one` and `two` and `acme_001.log` holds `three`, and at the end `acme.log` is the same, `acme_001.log` holds `three` and `four`, and `acme_002.log` holds `five`

#### Scenario: @j1.files-deliver @R353 Another file resembles a log: retention deletes only old regular files of the set

- **WHEN** the directory holds the files `acme.log`, `acme_002.log`, `acme_003.log`, `acme-old.log`, `acme.log.bak`, `acme_04.log` and `other.log` and the directories `acme_001.log` and `notes`, and a session with a size limit of 4 bytes and 2 files kept takes `new`
- **THEN** `acme.log` and `acme_002.log` are gone, `acme_003.log` and the new `acme_004.log` stay, and the directory `acme_001.log` and each entry that the set does not own stay as they were

#### Scenario: @j1.files-deliver @R353 A new roll cannot open: the write fails, and retention deletes nothing

- **WHEN** a session with a size limit of 4 bytes and 1 file kept takes `kept` and drains, a directory takes the name `acme_001.log`, and the session takes `lost`
- **THEN** the session has one `OpenFile` failure for `file.acme` with the subject `acme_001.log` and the counts 1 confirmed and 1 lost, `acme.log` holds `kept`, and the directory `acme_001.log` stays

#### Scenario: @j1.files-deliver @R353 A truncated JSON Lines tail is not continued (Scala only)

- **WHEN** the directory holds `audit.jsonl` with the text `{"schema` and no line feed, and a session with the JSON Lines set `audit` takes `resumed`
- **THEN** `audit.jsonl` keeps its text, and `audit_001.jsonl` holds one whole record with the message `resumed`

#### Scenario: @j1.files-deliver @R353 The delivery suite runs for each adapter with the same leaf count

- **WHEN** `JvmFileDeliveryContractTest`, `NodeFileDeliveryTest` and `NativeFileDeliveryTest` run `FileDeliveryContract` in a temporary directory
- **THEN** each one passes 18 leaves: the 8 file leaves of R336 and 10 leaves of R353

#### Scenario: @j1.files-deliver @R353 The first event of the next day

- **WHEN** the daily set `acme` has files of 2026-10-27 and an event comes at 2026-10-28T00:00:00Z
- **THEN** the event opens `acme-20261028.jsonl` with no roll number. The leaf of "One day has several size rolls" asserts it

### Requirement: R604 The text of the console and of readable log files

`Format.console` SHALL write one event as `[<time> <level>] <category>: <message>` and `Format.text` SHALL write it as `<timestamp> [<level>] <category>: <message>`, each with a final line feed. Each further line and each line of the error text SHALL start with four spaces. A control character but line feed and TAB SHALL be the text `\xNN`. The context SHALL be on the first line as `{Key=Value ...}`, only on request, with `\x0a` for a line feed.

#### Scenario: @j1.console @R604 plain console output matches the examples byte for byte

- **WHEN** the six pinned example events, from `TRC` to `CRT`, are written with `Theme.Plain`
- **THEN** the text is the pinned text, which starts with `[14:23:07.012Z TRC] workspace.discovery: Inspecting /work/acme/src`

#### Scenario: @j1.console @R604 a console event without a category has no category separator

- **WHEN** an event without a category has the message `Loaded 3 files from src`
- **THEN** the console line is `[14:23:07.024Z INF] Loaded 3 files from src` and the file line is `2026-10-27T14:23:07.024Z [INF] Loaded 3 files from src`

#### Scenario: @j1.console @R604 text file output matches the examples byte for byte

- **WHEN** the pinned file examples are written, with an error of two lines and a message of three lines
- **THEN** the text is the pinned text, and each further line starts with four spaces

#### Scenario: @j1.console @R604 control characters become visible text before any style

- **WHEN** the category, the template and a value hold ESC, BEL, CR, DEL, NUL and U+009B
- **THEN** each of them is the text `\xNN`, TAB stays, and the line with styles is the plain line when its styles are removed

#### Scenario: @j1.console @R604 an error with CR LF line ends shows the CR and indents each line

- **WHEN** the error text is `first`, CR, LF and `second`
- **THEN** the file text has the lines `    first\x0d` and `    second` after the message

#### Scenario: @j1.console @R604 a value with a line break continues on an indented line

- **WHEN** the template `Multi\nline {Value}\n` has the value `a\nb`
- **THEN** the lines after the first are `    line a`, `    b` and four spaces

#### Scenario: @j1.console @R604 console and text formatting omit context by default and render escaped context on opt-in

- **WHEN** an event has the context `RequestId=req-42` and `Note` with ESC and CR, and it is written without and with the context
- **THEN** the first text has no context, and the second ends its line with `{RequestId=req-42 Note=\x1b[2J\x0d}`

#### Scenario: @j1.console @R604 context block stays on first event line and escapes LF in context values

- **WHEN** the message has two lines and the context value `Note` has a line feed
- **THEN** the first line ends with `{Note=first\x0asecond RequestId=req-7}` and the second line is `    Line 2`

#### Scenario: @j1.console @R604 the context comes before the error text

- **WHEN** an event with an error and the context `RequestId=req-7` is written with the context
- **THEN** the first line ends with `{RequestId=req-7}` and the error text is on the next line

#### Scenario: @j1.console @R604 no input adds a style, a control character or a line without its indent

- **WHEN** a category, a value, a context property and an error have any text
- **THEN** the plain line has no control character but line feed and TAB, each further line has its indent, and the line with styles differs from it only in its styles

#### Scenario: @j1.console @R604 A property contains an ANSI sequence

- **WHEN** the property `Name` holds `ESC[2J ESC]0;title BEL`, and the event is written to a console with each theme, to a text file and to a JSON Lines file with each property layout
- **THEN** the console and the text file show `\x1b[2J\x1b]0;title\x07`, the only escape characters are those of the theme, no JSON line has a control character before its final line feed, and the decoded property is the original text

### Requirement: R605 The styles and the color policy of the console

`Theme.Literate` SHALL give the time, the category and the context names, each level, the literal text, each JSON type of a value and the error text the ANSI style of the pinned formatter, and SHALL end each style before a line feed. `Color.Auto` SHALL write styles only for a color terminal when `NO_COLOR` is empty or not set and `TERM` is not `dumb`. `Color.Always` SHALL write them for each stream, and `Color.Never` for none.

#### Scenario: @j1.console @R605 literate output styles each part and plain output has none

- **WHEN** the pinned event `Loaded 3 files from src` is written with each theme
- **THEN** the literate line is the pinned line with its codes, and the plain line has no ESC

#### Scenario: @j1.console @R605 each JSON type of a value has its own style

- **WHEN** an event has a number, a text, two booleans, a null, an array and an object
- **THEN** their styles are 95, 96, 94, 94, 34, 92 and 92

#### Scenario: @j1.console @R605 each level code has its own emphasis

- **WHEN** an event of each level is written with `Theme.Literate`
- **THEN** the styles of the codes are 90, 37, 97, 93, `97;41` and `1;97;41`, and each line of an error text has the style 91

#### Scenario: @j1.console @R605 literate output without styles equals plain output for each event

- **WHEN** the pinned events are written with each theme
- **THEN** the literate text without its styles is the plain text, and no style is open at a line end

#### Scenario: @j1.console @R605 Auto colors need a color terminal, no NO_COLOR and a terminal that is not dumb

- **WHEN** each color mode meets each kind of terminal, `NO_COLOR` with and without a value, and `TERM=dumb`
- **THEN** Auto permits styles only for a color terminal with nothing against it, Always permits them each time and Never does not

#### Scenario: @j1.console @R605 a console renders Literate only when its color mode permits styles

- **WHEN** a console asks for its theme with Auto, Always and Never
- **THEN** Auto gives `Literate` for a color terminal and `Plain` for a redirected and an unknown one, Always gives `Literate` and Never gives `Plain`

#### Scenario: @j1.console @R605 Styled values are distinct from text

- **WHEN** an event with a text, a number, a boolean and a null is written with each theme
- **THEN** the values have the styles 96, 95, 94 and 34, the words between them have 37, and the literate line without its styles is the plain line

#### Scenario: @j1.console @R605 Redirected and unknown terminals stay plain

- **WHEN** a console with the standard settings writes to a redirected stream and to one whose kind is unknown
- **THEN** the line has no escape character. The same console on a color terminal writes styles

#### Scenario: @j1.console @R605 NO_COLOR and explicit force

- **WHEN** `NO_COLOR` is `1` and a console writes with each color mode to each kind of terminal
- **THEN** Auto and Never write no style, and Always writes styles

### Requirement: R606 The console destination on each target

`ConsoleOutput.destination` SHALL write each event to the selected stream of a `ConsoleIo`, and to standard error by default. The JVM, Node.js and Scala Native SHALL each have an adapter that writes UTF-8, with half of a surrogate pair as U+FFFD, and that completes when the operating system has the text. Events of two sessions SHALL stay whole, also when they are written at the same time. A failed write SHALL stop only the console.

#### Scenario: @j1.console @R606 Application output stays separate: the default console writes to standard error

- **WHEN** a program writes `{"count":1}` to standard output and logs `Loaded 3` in the category `app`
- **THEN** standard output holds only the JSON text, and standard error holds only the event

#### Scenario: @j1.console @R606 a program can select standard output

- **WHEN** the console settings select standard output and the program logs `ready`
- **THEN** standard output holds the event and standard error is empty

#### Scenario: @j1.console @R606 redirected output is plain for Auto and has styles for Always

- **WHEN** the streams lead to files, and one session has Auto and one has Always
- **THEN** the first event has no ESC and the second has styles

#### Scenario: @j1.console @R606 text is UTF-8, and half of a surrogate pair is U+FFFD

- **WHEN** an event has characters of two, three and four bytes and half of a surrogate pair
- **THEN** the stream holds each character in UTF-8 and U+FFFD for the half

#### Scenario: @j1.console @R606 a large volume is complete and in order

- **WHEN** a session logs 2000 events and closes
- **THEN** the report counts 2000 written events, and the stream holds each one in its order

#### Scenario: @j1.console @R606 two sessions of a process write whole events

- **WHEN** two sessions each log 40 events of 20000 characters to one stream at the same time
- **THEN** each line is one whole event, and the events of each session keep their order

#### Scenario: @j1.console @R606 texts that are written at the same time stay whole

- **WHEN** 8 writes of 200000 equal characters and a line end go to one stream at the same time
- **THEN** each write succeeds, and each line holds the characters of one write

#### Scenario: @j1.console @R606 a console without a reader stops, and another destination goes on

- **WHEN** no reader is left for standard error, and a session with a console and a second destination logs two events
- **THEN** the report has one `Write` failure with the text of the platform and 2 lost records for the console, the second destination has both events, and the process goes on
