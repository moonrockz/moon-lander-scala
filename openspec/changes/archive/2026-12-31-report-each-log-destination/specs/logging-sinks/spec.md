## ADDED Requirements

### Requirement: R609 A typed report for each destination

`Session.status`, `drain` and `close` SHALL give a `Delivery` with the `SessionPhase` and one `DestinationReport` for each destination: its `SinkTarget`, its counts, the fault that stopped it and its latest warning. A fault SHALL have the `SinkOperation`, the subject and the error text. A warning SHALL not stop the destination and SHALL not make the delivery fail. A fault after the one that stopped the destination SHALL be a warning.

#### Scenario: @j1.report @R609 a warning does not stop a destination, and the report keeps the latest one

- **WHEN** a destination writes three records and gives a `DeleteOldFile` warning for the first and another one for the second
- **THEN** it has 3 confirmed records, no failure and the second warning, the observer gets the two warnings, the delivery is a success, and its one message names the operation, the destination, the file and the error text

#### Scenario: @j1.report @R609 a typed failure stops one destination and keeps its warning, its subject and its text

- **WHEN** a destination gives a warning and then fails its first write with a subject and a text, a second destination is healthy, and the session takes two events
- **THEN** the first has 2 lost records, that failure and that warning, the second has 2 confirmed records, and the delivery is not a success

#### Scenario: @j1.report @R609 a close that fails stops a healthy destination, and is a warning after an earlier failure

- **WHEN** two destinations fail their close with `CloseFile`, and one of them failed its write before
- **THEN** the healthy one has 1 confirmed record and the failure `CloseFile`, and the other one keeps its `Write` failure and has the warning `CloseFile`

#### Scenario: @j1.report @R609 the phase follows the session, and only a drain that timed out is overdue

- **WHEN** a write waits while a drain reaches its time limit, and then the session closes and the write completes
- **THEN** the status is `Open`, the result of the drain is `Overdue` and the status after it is `Open` again, the status is `Closing` during the close, and the close and a later drain give the same report with `Closed`

#### Scenario: @j1.report @R609 a fault after a close that timed out does not change the report

- **WHEN** a write never ends, the close reaches its time limit and interrupts the writer, the close of the destination then fails, and one more event comes
- **THEN** the observer gets the `CloseFile` fault, the status equals the report of the close with the phase `TimedOut`, and after the event only the count of rejected events is higher

## MODIFIED Requirements

### Requirement: R34 Finalize the selected destinations

The host SHALL close the session after its last event even on failure. A failed delivery SHALL turn success into exit 1 and preserve earlier failures, and a warning SHALL not. Drain SHALL wait for the accepted prefix. Explicit sink filters SHALL override inherited live rules. The JVM adapter SHALL reject ambiguous stems and duplicate normalized file sets and avoid following links during rotation.

#### Scenario: @j1.drain @R34 Account for all selected outputs

- **WHEN** any healthy destination enables an event
- **THEN** admission charges the sum of the selected UTF-8 payloads and counts oversized records separately from full-queue drops

#### Scenario: @j1.drain @R34 Failed delivery

- **WHEN** the command succeeds but the final write fails
- **THEN** the process reports a delivery fault and returns 1

#### Scenario: @j1.drain @R34 Failed maintenance

- **WHEN** the command succeeds, each record is written and the deletion of an old file fails
- **THEN** the process returns 0 and tells `Log maintenance failed` as the warning `logging.maintenance`, without the error text

### Requirement: R76 Multi-sink bounded overload and byte-budget isolation

When one destination stalls or fails under queue limits while another stays healthy, the session SHALL stay non-blocking, keep `enabled` true, drop newest overflow to `full`, count oversized separately, stop charging queue bytes for failed destinations, and report exact non-negative per-sink `SinkCounts` on close.

#### Scenario: @j1.overload @R76 Stalled sink fills queue alongside healthy sibling and recovers before deadline

- **WHEN** destination A stalls on the first event while destination B is healthy, additional events exceed the count or byte limit, an oversized event arrives, and destination A then releases before the drain deadline
- **THEN** both destinations receive the exact accepted prefix in identical capture sequence order, newest overflow events are counted in `full`, the oversized event is counted in `oversized`, and `close` gives the phase `Closed` with zero unsettled records per destination

#### Scenario: @j1.overload @R76 Second destination stalls under overload until close deadline

- **WHEN** healthy destination A writes the first event, destination B stalls on the first event, additional events fill the queue and overflow, and `close` reaches `limits.deadline`
- **THEN** `close` gives the phase `TimedOut` at the virtual deadline with destination A reporting `confirmed = 1` and `unsettled = accepted - 1`, destination B reporting `confirmed = 0` and `unsettled = accepted`, and overflow events counted in `Delivery.full`

#### Scenario: @j1.overload @R76 Failed sink frees byte budget and preserves per-sink conservation

- **WHEN** a destination fails during write or render under tight byte limits (including while an earlier write is in flight or when all selected sinks fail in render) while a sibling destination stays healthy
- **THEN** the failed destination stops consuming queue byte budget for later events, healthy siblings continue delivering within their own byte budget, `confirmed + lost + unsettled == admitted` holds with `unsettled >= 0`, and lost events are in `Delivery.lost`

### Requirement: R77 Reentrant logging guard and failure observer isolation

`Session.open` SHALL accept an optional Kyo-effectful failure observer invoked outside the session lock on each new `SinkFailure`, also for a warning, without raising. Any same-thread reentrant log attempt from a renderer, error formatter, or failure observer SHALL be rejected without blocking concurrent threads, counted in `Delivery.reentrant`, and excluded from `Delivery.successful` failure flips.

#### Scenario: @j1.reentrant @R77 Observer logs back into the failing session

- **WHEN** a destination fails a write, the failure observer receives the `SinkFailure` and attempts to emit a log event through the same `Session.logger` while an unrelated producer thread logs concurrently
- **THEN** the session records the failure once, counts the observer's recursive attempt in `Delivery.reentrant`, admits unrelated producer events normally, and delivers accepted events to healthy siblings

#### Scenario: @j1.reentrant @R77 Renderer or error formatter logs back into the same session

- **WHEN** a destination renderer or a `Throwable.toString` error formatter passed to `Logger.write` attempts to emit a log event through the same `Session.logger`
- **THEN** the recursive call returns without blocking or deadlocking, increments `Delivery.reentrant`, and preserves monotonic sequence numbers for accepted records

### Requirement: R78 Immediate post-timeout drain and independent parity record

After `Session.close` finishes with the phase `TimedOut`, any concurrent or later `Session.drain` SHALL return immediately with `timedOut = true` instead of waiting for another deadline. Multi-sink overload behavior SHALL be verified in `logging-tck` with Kyo virtual time, and upstream comparison plus missing shared-kit cases SHALL be recorded independently of `conformance/lock.json`.

#### Scenario: @j1.drain @R78 Concurrent and subsequent drains return immediately on timed-out close

- **WHEN** a stalled destination blocks an in-flight record while a concurrent `Session.drain` awaits it, a second record is queued, `Session.close` times out, and the caller invokes `Session.drain` again
- **THEN** both the concurrent drain and the subsequent drain complete immediately with `timedOut = true` without consuming another virtual deadline

#### Scenario: @j1.overload @R78 Record upstream comparison independently of virtual-time suites

- **WHEN** Scala overload delivery order, drop counts, and close outcomes are compared against the pinned upstream `logging-hosting-async/session` suite
- **THEN** `PORTING.md`, `openspec/port.yaml`, and the documentation site record the verified parity observations and missing shared-kit reference cases separately from the shared kit pinned by `conformance/lock.json`

### Requirement: R344 One file system port and a typed fault

The file writer SHALL reach the file system only through `FileIo[P]`: make a directory, take the ownership, open, list and remove. IF a step fails, THEN it SHALL give an error text and SHALL NOT raise, and the writer SHALL give a `SinkFault` of the `SinkOperation`, the subject and the detail. The message of its `SinkFailure` SHALL be `logging: <operation> failed for <target>[ (<subject>)]: <detail>`.

#### Scenario: @j1.file-fail @R344 Each sink operation has its text (pinned source)

- **WHEN** a caller reads the text of each `SinkOperation` in the order of the cases
- **THEN** the texts are `create directory`, `acquire ownership`, `list directory`, `plan file`, `open file`, `write`, `close file`, `release ownership`, `delete old file`, `render` and `drain`

#### Scenario: @j1.file-fail @R344 A fault message names the operation, the target, the subject and the detail (pinned source)

- **WHEN** a caller reads the message of a `Write` fault with the subject `acme-20261027.log` and the detail `disk full` for the target `files /logs/acme.log.lock`, and of a `CloseFile` fault with no subject and the detail `EIO` for the target `stderr`
- **THEN** the messages are `logging: write failed for files /logs/acme.log.lock (acme-20261027.log): disk full` and `logging: close file failed for stderr: EIO`, and the targets of the writers of `acme` in `/logs` are `files /logs/acme.log.lock` and `files /logs/acme.jsonl.lock`

#### Scenario: @j1.file-fail @R344 The first record calls each step of the port in the pinned order (pinned source)

- **WHEN** a writer of `acme` with `KeepNewest(2)` writes two records at 2026-10-27T14:23:07.024Z and closes
- **THEN** the first record calls `mkdir /logs`, `take acme.log.lock`, `list /logs`, `open acme-20261027.log`, `list /logs` and `write acme-20261027.log`, the second record calls only `write acme-20261027.log`, and the close calls `close acme-20261027.log` and `release acme.log.lock`

#### Scenario: @j1.file-fail @R344 live FilterSwitch updates an inheriting file sink without reopening the file (pinned test)

- **WHEN** a session at `Warning` with the daily file set `acme` takes a debug event and a warning of `morphir.build`, drains, sets the rule `morphir.build` at `Debug`, and takes one more debug event
- **THEN** the session accepts 2 events, the file `acme-20261027.log` holds `[WRN] morphir.build: first kept` and `[DBG] morphir.build: kept after switch` and not `dropped before switch`, and the writer opened one file

#### Scenario: @j1.file-fail @R344 file sinks respect include_context for Text and include context in JSONL v1 and v2 (pinned test)

- **WHEN** a session with the daily file sets `plain`, `withctx` with context, `jsonone` in JSON Lines and `jsontwo` in JSON Lines with named properties takes `Built {Target}` with `wasm` below the properties `Target=native` and `RequestId=req-7`
- **THEN** `plain-20261027.log` has no `RequestId`, `withctx-20261027.log` has `Target=native RequestId=req-7`, `jsonone-20261027.jsonl` has the three properties in order, and `jsontwo-20261027.jsonl` has `"Target":"wasm"`, `"RequestId":"req-7"` and `"duplicateProperties":{"Target":["native","wasm"]}`

#### Scenario: @j1.file-fail @R344 The report keeps the fault that stopped a file set apart from its latest warning (pinned source)

- **WHEN** a session writes two events to `acme` with `KeepNewest(1)`, where the deletion of `acme-20261020.log` fails with `EBUSY`, the close of `acme-20261027.log` fails with `EIO` and the release fails with `EPERM`, and to `other`, where the open of `other-20261027.log` fails with `EACCES`
- **THEN** `acme` has 2 confirmed records, the failure `CloseFile` and the warning `ReleaseOwnership`, `other` has 2 lost records and the failure `OpenFile` with its file name, the observer gets each of the four faults one time, and the messages name the two failures before the warning

#### Scenario: @j1.file-fail @R344 A file set that stopped keeps the release as its latest warning after a failed close (pinned source)

- **WHEN** the disk has no space for the one record of `acme`, and then the close of `acme-20261027.log` fails with `EIO` and the release fails with `EPERM`
- **THEN** `acme` has 1 lost record, the failure `Write` and the warning `ReleaseOwnership`, and the observer gets the faults in the order `Write`, `CloseFile`, `ReleaseOwnership`

#### Scenario: @j1.file-fail @R344 A failed release is a warning of a healthy file set (pinned source)

- **WHEN** a session writes one event to `acme`, and the release at the close fails with `EPERM`
- **THEN** `acme` has 1 confirmed record, no failure and the warning `ReleaseOwnership`, and the delivery is a success

#### Scenario: @j1.file-fail @R344 A write that fails after a retention fault reports the two faults (pinned source)

- **WHEN** a session writes one event to `acme` with `KeepNewest(1)`, where the deletion of `acme-20261020.log` fails with `EBUSY` and the disk has no space for the record
- **THEN** `acme` has 1 lost record, the failure `Write` with `ENOSPC: no space left on device (after 0 bytes)` and the warning `DeleteOldFile` with `EBUSY`, and the observer gets the warning before the failure

#### Scenario: @j1.file-fail @R344 each step gives an error text for a failure and raises nothing

- **WHEN** an adapter under `FileIoContract` makes a directory that holds the directory `acme_001.log`, takes the ownership, lists, opens `acme_001.log`, removes the missing `acme_002.log`, and a new adapter lists a missing directory
- **THEN** the listing gives the marker as a regular entry and `acme_001.log` as not regular, and the open, the removal and the listing of the missing directory each give a failure with a text

#### Scenario: @j1.file-fail @R344 an open gives the size in UTF-8 bytes and whether the file ends with a line feed

- **WHEN** an adapter under `FileIoContract` opens `acme.log` four times, asks each open file whether it has whole lines, and writes `é界`, a line feed and `ab`, `c` and a line feed, and the empty text
- **THEN** the opens see 0 bytes with whole lines, 5 bytes with a broken line, 8 bytes with a broken line and 10 bytes with whole lines, the file holds `é界`, a line feed, `abc` and a line feed, and the listing gives 10 bytes

#### Scenario: @j1.file-fail @R344 a directory with the name of a log file is not opened and not removed

- **WHEN** a directory holds the directory `acme_001.log`, and the JVM adapter opens that name to append and removes that name
- **THEN** each step fails with `not a regular log file`, and the directory `acme_001.log` stays

### Requirement: R345 One writer owns a file set

WHEN a file set receives no record, the writer SHALL create no directory, marker or file. WHEN the first record arrives, the writer SHALL create the directory and take the ownership of the file set one time, before it lists or opens a file. WHILE another writer owns the file set, a write SHALL fail with `AcquireOwnership` and the path of the marker and SHALL change no file. WHEN the writer closes, it SHALL release the ownership.

#### Scenario: @j1.file-own @R345 no file-directed event creates no directory, marker or file (pinned test)

- **WHEN** a session with the file set `acme` in `/logs` takes one debug event below the minimum level and closes
- **THEN** the file system has no entry, the writer called no step, and the session accepted 0 events

#### Scenario: @j1.file-own @R345 the first event creates the directory, marker and file; close releases the marker (pinned test)

- **WHEN** a session with the file set `acme` takes the event `first` at 2026-10-27T14:23:07.024Z, drains and closes
- **THEN** after the drain `/logs` holds `acme-20261027.log` and `acme.log.lock`, after the close it holds only `acme-20261027.log` with `2026-10-27T14:23:07.024Z [INF] first`, and the delivery has no failure

#### Scenario: @j1.file-own @R345 a file set that another writer owns fails, and no file changes (pinned test)

- **WHEN** `/logs` holds `acme.log.lock` and `acme-20261027.log` with `old`, and a session takes two events
- **THEN** the write fails with `AcquireOwnership`, the subject `/logs/acme.log.lock` and the detail `EEXIST: file already exists`, the two entries stay with the text `old`, and the two records are lost and counted as undelivered

#### Scenario: @j1.file-own @R345 two formats in one directory keep their own markers and files (pinned test)

- **WHEN** a session with the file sets `acme` in the text format and `acme` in JSON Lines takes the event `both`, drains and closes
- **THEN** after the drain `/logs` holds `acme-20261027.jsonl`, `acme-20261027.log`, `acme.jsonl.lock` and `acme.log.lock`, after the close the two markers are gone, and each set confirmed 1 record

#### Scenario: @j1.file-own @R345 The writer takes the ownership one time (pinned source)

- **WHEN** a writer of `acme` with a size limit of 40 bytes writes three records
- **THEN** it calls `mkdir` one time and `take` one time, and `/logs` holds `acme.log`, `acme.log.lock`, `acme_001.log` and `acme_002.log`

#### Scenario: @j1.file-own @R345 A writer with no record calls no step, also at its close (pinned source)

- **WHEN** a writer with no record closes, and its destination closes and runs its maintenance step
- **THEN** the close gives no fault, the writer called no step, and the file system has no entry

#### Scenario: @j1.file-own @R345 a file set with no event has no lock file (adapted from ownership_wbtest.mbt)

- **WHEN** a writer and a session of `acme` on an adapter under `FileIoContract` close with no record for the missing directory `var/logs`, and then a writer writes `one`
- **THEN** the directory `var/logs` does not exist after the closes and the root is empty, and after the record `var/logs` holds `acme.log` with `one` and `acme.log.lock`

#### Scenario: @j1.file-own @R345 a second writer fails while the first one is active, and works after it (adapted from ownership_wbtest.mbt)

- **WHEN** a first writer on an adapter under `FileIoContract` wrote `first`, and a second writer, a session and a third writer write to the same file set, and then the first writer writes `more` and closes, and a later writer writes `fourth`
- **THEN** each refused write fails with `AcquireOwnership` and the path of the marker, the session records an `AcquireOwnership` failure, the directory holds only `acme.log` with `first` and the marker, the close of a refused writer releases nothing, and at the end `acme.log` holds `first`, `more` and `fourth`

#### Scenario: @j1.file-own @R345 a lock file without an owner does not stop the next writer (adapted from ownership_wbtest.mbt)

- **WHEN** a directory on an adapter under `FileIoContract` holds `acme.log.lock` with the text `left by a crash`, and a writer writes `after the crash` and closes, and a second writer writes `next` and closes
- **THEN** each write and each close succeeds, the marker stays after each close, and `acme.log` holds `after the crash` and `next`

#### Scenario: @j1.file-own @R345 the second writer of a file set has the detail of the lock

- **WHEN** a first writer on the JVM adapter wrote `first`, and a second writer writes to the same file set
- **THEN** the second write fails with `AcquireOwnership`, the path of `acme.log.lock` and the detail `another writer has the lock`

#### Scenario: @j1.file-own @R345 a step for a directory that the adapter did not make is refused

- **WHEN** a new JVM adapter lists a directory and takes the ownership in it before it made the directory
- **THEN** each step fails with `the log directory was not created through this adapter`, and the directory stays empty

#### Scenario: @j1.file-own @R345 a symbolic log directory is refused, and no file follows it

- **WHEN** the log directory of a writer on the JVM adapter is a symbolic link to another directory, on a platform that can make the link
- **THEN** the write fails with `CreateDirectory`, the path of the link and the detail `symbolic log directory`, and the other directory stays empty

#### Scenario: @j1.file-own @R345 a log file that became a symbolic link is not opened

- **WHEN** the name `acme.log` in the log directory of a writer on the JVM adapter is a symbolic link to the file `other.txt` with `keep`, on a platform that can make the link, and the writer writes `one`
- **THEN** the write succeeds, `other.txt` holds `keep`, and `acme_001.log` holds `one`

#### Scenario: @j1.file-own @R345 a symbolic link with the name of a log file is not opened and not removed

- **WHEN** the name `acme_001.log` in a directory is a symbolic link to the file `other.txt` with `keep`, on a platform that can make the link, and the JVM adapter lists the directory, opens that name to append and removes that name
- **THEN** the open and the removal each fail with `not a regular log file`, the listing gives `acme_001.log` as not regular, and `other.txt` holds `keep`

#### Scenario: @j1.file-own @R345 one adapter value serves one writer in one directory

- **WHEN** one JVM adapter value made a directory and took the ownership of `acme.log.lock` in it, and a caller asks the same value to make a second directory and to take the ownership of `other.log.lock`
- **THEN** the second directory is refused with `this adapter serves another log directory` and stays empty, the second ownership is refused with `this adapter serves one writer` and makes no marker, and after the release the value gives the ownership of `other.log.lock`

#### Scenario: @j1.file-own @R345 Create nothing before the first event

- **WHEN** a session of the JVM file destination for `acme` opens and closes with no event, and then a writer writes `one`
- **THEN** the log directory does not exist after the session, and after the record it holds only `acme.log` and `acme.log.lock`

#### Scenario: @j1.file-own @R345 Refuse a second writer while the first writer owns the file set

- **WHEN** a first JVM writer wrote `first`, a second writer writes `second`, the first writer closes, and a third writer writes `third`
- **THEN** the second write fails with `logging: acquire ownership failed for files <marker> (<marker>): another writer has the lock`, where `<marker>` is the path of `acme.log.lock`, and `acme.log` holds `first` and `third`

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

### Requirement: R606 The console destination on each target

`ConsoleOutput.destination` SHALL write each event to the selected stream of a `ConsoleIo`, and to standard error by default. The JVM, Node.js and Scala Native SHALL each have an adapter that writes UTF-8, with half of a surrogate pair as U+FFFD, and that completes when the operating system has the text. Events of two sessions SHALL stay whole, also when they are written at the same time. A failed write SHALL stop only the console.

#### Scenario: @j1.console @R606 the default console writes to standard error, and standard output stays free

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
