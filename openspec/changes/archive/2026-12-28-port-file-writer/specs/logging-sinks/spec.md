# Spec Delta

## ADDED Requirements

### Requirement: R344 One file system port and a typed fault

The file writer SHALL reach the file system only through `FileIo[P]`: make a directory, take the ownership, open, list and remove. IF a step fails, THEN it SHALL give an error text and SHALL NOT raise, and the writer SHALL give a `FileFault` of the `SinkOperation`, the subject and the detail, with the message `logging: <operation> failed for <target>[ (<subject>)]: <detail>`. The session SHALL record a stopping fault as `Write`, a close fault as `Close` and a retention fault as `Retention`.

#### Scenario: @j1.file-fail @R344 Each sink operation has its text (pinned source)

- **WHEN** a caller reads the text of each `SinkOperation` in the order of the cases
- **THEN** the texts are `create directory`, `acquire ownership`, `list directory`, `plan file`, `open file`, `write`, `close file`, `release ownership`, `delete old file` and `drain`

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

#### Scenario: @j1.file-fail @R344 The session records a stopping fault as a write, a retention fault as retention and a close fault as a close (Scala only)

- **WHEN** a session writes two events to `acme` with `KeepNewest(1)`, where the deletion of `acme-20261020.log` fails with `EBUSY`, the close of `acme-20261027.log` fails with `EIO` and the release fails with `EPERM`, and to `other`, where the open of `other-20261027.log` fails with `EACCES`
- **THEN** the failures are `Retention` and `Close` for `file.acme.log` and `Write` for `file.other.log`, the counts are 2 confirmed for `acme` and 2 lost for `other`, the retention fault is raised one time, and each raised `FileFaultException` has the message of its faults, one line for each fault

#### Scenario: @j1.file-fail @R344 A write that fails after a retention fault raises the two faults in one exception (Scala only)

- **WHEN** a session writes one event to `acme` with `KeepNewest(1)`, where the deletion of `acme-20261020.log` fails with `EBUSY` and the disk has no space for the record
- **THEN** the session records one `Write` failure for `file.acme.log` and 1 lost record, and the one raised `FileFaultException` has the message of the `delete old file` fault on its first line and the message of the `write` fault with `ENOSPC: no space left on device (after 0 bytes)` on its second line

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
- **THEN** each refused write fails with `AcquireOwnership` and the path of the marker, the session records a `Write` failure, the directory holds only `acme.log` with `first` and the marker, the close of a refused writer releases nothing, and at the end `acme.log` holds `first`, `more` and `fourth`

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

### Requirement: R346 Roll files through the plan

WHEN a record arrives, the writer SHALL read the writer clock one time, list the directory only when `RollingState.needsListing` says so, and follow `RollingState.plan`: append, open or roll. A failure of the plan SHALL be a `PlanFile` fault. The writer SHALL write each record whole to one file and SHALL NOT truncate a file. WHEN an existing JSON Lines file does not end with a line feed, the writer SHALL NOT continue it and SHALL open the next name of its period.

#### Scenario: @j1.file-roll @R346 a restart appends to the newest file of the period and keeps its bytes (pinned test)

- **WHEN** `/logs` holds `acme-20261027.log` with `old line`, and a session takes the event `new` at 2026-10-27T14:23:07.024Z
- **THEN** the file holds `old line` and then `2026-10-27T14:23:07.024Z [INF] new`

#### Scenario: @j1.file-roll @R346 a size roll writes whole records, exact fits stay, and one byte more rolls (pinned test)

- **WHEN** a session with `DailyAndSize` at 68 bytes takes the events `aa`, `aa` and `a`, where the line of `aa` has 34 bytes
- **THEN** `acme-20261027.log` holds the two lines of `aa`, and `acme-20261027_001.log` holds the line of `a`

#### Scenario: @j1.file-roll @R346 a record larger than the file limit goes whole into an empty file (pinned test)

- **WHEN** a session with `Size` at 10 bytes takes the events `larger than ten bytes` and `next`
- **THEN** `acme.log` holds the whole line of the first event, and `acme_001.log` holds the line of `next`

#### Scenario: @j1.file-roll @R346 the writer period does not move back with the clock (pinned test)

- **WHEN** a session with `Daily` takes `day two` at 2026-10-28T00:00:01.000Z, drains, and takes `clock moved back` at 2026-10-27T23:59:58.000Z
- **THEN** `/logs` holds only `acme-20261028.log`, and it holds `2026-10-27T23:59:58.000Z [INF] clock moved back`

#### Scenario: @j1.file-roll @R346 a new day continues a file of that day from an earlier run (pinned test)

- **WHEN** `/logs` holds `acme-20261028.log` with `earlier run`, and a session with `Daily` takes `day one` at 2026-10-27T23:59:58.000Z, drains, and takes `day two` at 2026-10-28T00:00:01.000Z
- **THEN** `/logs` holds `acme-20261027.log` and `acme-20261028.log`, the second file starts with `earlier run` and holds `[INF] day two`, and the writer lists, closes `acme-20261027.log` and then opens `acme-20261028.log`

#### Scenario: @j1.file-roll @R346 The file comes from the writer clock, and the record keeps its captured time (pinned source)

- **WHEN** a session accepts the event `late` at 2026-10-27T23:59:58.000Z, and the writers of the text set and the JSON Lines set of `acme` write it at 2026-10-28T00:00:01.000Z
- **THEN** `/logs` holds `acme-20261028.jsonl` and `acme-20261028.log`, the text line is `2026-10-27T23:59:58.000Z [INF] late`, and the JSON record has the timestamp `2026-10-27T23:59:58.000Z`

#### Scenario: @j1.file-roll @R346 A restart counts only the files of the day of the record (pinned source)

- **WHEN** `/logs` holds `acme-20261028.log` and `acme-20261026_003.log`, and a writer with `DailyAndSize` at 100 bytes writes a record at 2026-10-27
- **THEN** the record is in the new file `acme-20261027.log`, and the two other files keep their texts

#### Scenario: @j1.file-roll @R346 A directory or a link with an owned name is counted, and the next name opens (pinned source)

- **WHEN** `/logs` holds `acme.log`, the directory `acme_001.log`, `acme-20261027.jsonl` and the link `acme-20261027_001.jsonl`, and a writer with `Size` at 100 bytes and a JSON Lines writer with `Daily` each write one record
- **THEN** the records are in `acme_002.log` and `acme-20261027_002.jsonl`, the files `acme.log` and `acme-20261027.jsonl` keep their texts, and no writer opens the directory or the link

#### Scenario: @j1.file-roll @R346 No next file name is a plan file fault (pinned source)

- **WHEN** `/logs` holds `acme_2147483647.log` with 10 bytes, and a writer with `Size` at 10 bytes writes a record of 2 bytes
- **THEN** the write fails with `PlanFile`, no subject and the detail `No file name after "acme_2147483647.log": the sequence number is at its largest value`, and the writer opens no file

#### Scenario: @j1.file-roll @R346 The size of a record is the count of its UTF-8 bytes (pinned source)

- **WHEN** a writer with `Size` at 8 bytes writes two times the record `éé` with a line feed, which has 3 characters and 5 bytes
- **THEN** the second record rolls, and `/logs` holds `acme.log`, `acme.log.lock` and `acme_001.log`

#### Scenario: @j1.file-roll @R346 A time outside 1970 to 9999 writes the file of the nearest day (Scala only)

- **WHEN** a writer with `Daily` writes at 1 millisecond before 1970-01-01T00:00:00Z, and a second writer writes at 10000-01-01T00:00:00Z
- **THEN** the files are `acme-19700101.log` and `acme-99991231.log`

#### Scenario: @j1.file-roll @R346 A JSON Lines file with a broken last line is not continued (Scala only)

- **WHEN** `/logs` holds `acme.jsonl` with `{"schema` and no line feed, `acme.log` with `a line with no end` and `whole.jsonl` with `{}` and a line feed, and a writer of each file set with `Size` at 4096 bytes writes
- **THEN** `acme.jsonl` keeps `{"schema`, the writer closes it and opens `acme_001.jsonl` for its two records, `acme.log` takes its record after the line with no end, and `whole.jsonl` takes its record after `{}`

#### Scenario: @j1.file-roll @R346 A broken JSON Lines file of a new day is not continued (Scala only)

- **WHEN** `/logs` holds `acme-20261028.jsonl` with `{"cut` and no line feed, and a JSON Lines writer with `Daily` and `KeepNewest(2)` writes at 2026-10-27 and then at 2026-10-28T00:00:01.000Z
- **THEN** the second record is in `acme-20261028_001.jsonl`, `acme-20261028.jsonl` keeps `{"cut`, and the retention deletes `acme-20261027.jsonl` one time

#### Scenario: @j1.file-roll @R346 A broken JSON Lines file with no next name is a fault, and its failed close is a fault (Scala only)

- **WHEN** `/logs` holds `acme_2147483647.jsonl` and `other.jsonl`, each with `{"cut` and no line feed, the close of `other.jsonl` fails with `EIO`, and a writer of each set writes
- **THEN** the write of `acme` fails with `PlanFile` and `No file name after "acme_2147483647.jsonl": the sequence number is at its largest value`, the write of `other` fails with `CloseFile` and `EIO`, and no new file appears

#### Scenario: @j1.file-roll @R346 A JSON Lines file whose end cannot be read is an open file fault, and a text file is never read (Scala only)

- **WHEN** `/logs` holds `acme.jsonl` with `{}` and a line feed and `acme.log` with `text` and a line feed, the read of the end of each fails with `EACCES`, a JSON Lines writer of `acme` writes, the read of `acme.jsonl` works again and that writer writes again, a text writer of `acme` writes `more`, and a JSON Lines writer of the new set `fresh` writes
- **THEN** the first write fails with `OpenFile`, the subject `acme.jsonl` and the detail `EACCES`, and the writer closed that file; each other write succeeds; `acme.jsonl` holds `{}` and the second record, `acme.log` holds `text` and `more`; and the writers read only the end of `acme.jsonl`, two times

#### Scenario: @j1.file-roll @R346 FileSet.after gives the next name of the period (Scala only)

- **WHEN** a caller asks for the name after `acme-20261027.log`, `acme-20261027_999.log`, `acme.jsonl`, `acme_2147483646.jsonl` and `acme_2147483647.jsonl`
- **THEN** the names are `acme-20261027_001.log`, `acme-20261027_1000.log`, `acme_001.jsonl` and `acme_2147483647.jsonl`, each in the day of its input, and the last input fails with `SequenceExhausted`

#### Scenario: @j1.file-roll @R346 a run with rolls, restarts and a clock that moves back writes the files of a model directory

- **WHEN** a generated run of up to 24 records of 6 to 60 bytes, with moves of the clock by -3 to 2 days and restarts of the writer, writes under each policy and retention to a directory that holds seven entries of other names
- **THEN** after each record the owned files equal the files of a model that knows no plan, each record is whole in at most one file, the records of a file are in the order of the writes, no file is truncated, the other entries keep their kind and text, and the retention count holds

#### Scenario: @j1.file-roll @R346 the rolls and a restart keep the contents of each file

- **WHEN** a writer on an adapter under `FileIoContract` with a limit of 8 bytes writes `aaaa` and `bbbb` and closes, and a second writer writes `cc` and `dddd`
- **THEN** `acme.log` holds `aaaa`, `acme_001.log` holds `bbbb` and `cc`, and `acme_002.log` holds `dddd`

#### Scenario: @j1.file-roll @R346 a directory with an owned name is not written to, and the next name opens

- **WHEN** a directory on an adapter under `FileIoContract` holds the directories `acme.log` and `acme_001.log`, and a writer writes `one`
- **THEN** the record is in `acme_002.log`, and the two directories stay

#### Scenario: @j1.file-roll @R346 half of a surrogate pair is written as three bytes, as the byte count of the plan

- **WHEN** a writer on the JVM adapter writes `a`, the character U+D800, `b` and a line feed
- **THEN** the file holds the bytes `61 EF BF BD 62 0A`, the same number of bytes as `ByteCount.ofText` counts

#### Scenario: @j1.file-roll @R346 Roll at the size limit and continue the newest file after a restart

- **WHEN** a JVM writer with a limit of 8 bytes writes `aaaa` and `bbbb` and closes, and a second writer writes `cc` and `dddd`
- **THEN** `acme.log` holds `aaaa`, `acme_001.log` holds `bbbb` and `cc`, and `acme_002.log` holds `dddd`

#### Scenario: @j1.file-roll @R346 Leave a JSON Lines file with a broken last line as it is

- **WHEN** the log directory holds `audit.jsonl` with `{"schema` and no line feed, and a JVM writer of the JSON Lines set `audit` writes `{"a":1}` and `{"a":2}`
- **THEN** `audit.jsonl` holds `{"schema`, and `audit_001.jsonl` holds the two records

### Requirement: R347 Retention at each open

WHEN an open succeeds, also the first open after a restart, the writer SHALL delete the files that `FileSet.retention` selects, before it writes the record. WHEN an open fails, the writer SHALL delete nothing. WHEN a record is appended, the writer SHALL NOT list or delete. IF the listing or a deletion fails, THEN the writer SHALL report a `ListDirectory` or `DeleteOldFile` fault as a warning, keep the record in the open file and stay healthy.

#### Scenario: @j1.file-retain @R347 a replacement that cannot open stops the file and skips retention (pinned test)

- **WHEN** `/logs` holds `acme-20261020.log` and `acme-20261021.log`, the open of `acme-20261027_001.log` fails with `EACCES: permission denied`, and a session with `DailyAndSize` at 40 bytes and `KeepNewest(2)` takes three events
- **THEN** `/logs` holds `acme-20261021.log` and `acme-20261027.log`, the fault is `OpenFile` with the subject `acme-20261027_001.log`, and the counts are 1 confirmed and 2 lost

#### Scenario: @j1.file-retain @R347 a deletion failure is reported and the active file keeps the event (pinned test)

- **WHEN** `/logs` holds the files of 2026-10-20, 21 and 22, the deletion of `acme-20261020.log` fails with `EBUSY: resource busy`, and a session with `KeepNewest(2)` takes the event `kept`
- **THEN** `/logs` holds `acme-20261020.log`, `acme-20261022.log` and `acme-20261027.log` with the line of `kept`, the warning is `DeleteOldFile` with the subject `acme-20261020.log`, the session records one `Retention` failure, and no record is lost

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

### Requirement: R348 Failures of a file set

IF a step of a write fails, THEN the writer SHALL stop that write with one fault and SHALL change its state only for the steps that succeeded: a failed open keeps the active name, a failed write does not count its bytes, and a failed close drops the file. The writer SHALL NOT write a part of a record a second time. WHEN it closes, it SHALL close the open file, release the ownership and give each fault, and it SHALL keep the ownership when the release fails.

#### Scenario: @j1.file-fail @R348 a full disk stops the file and a partial write is not replayed (pinned test)

- **WHEN** the disk takes 10 more characters, and a session with the file set `acme` takes two events
- **THEN** the writer calls one write, `acme-20261027.log` holds `2026-10-27`, the fault is `Write` with `ENOSPC: no space left on device (after 10 bytes)`, the two records are lost, and the close releases the marker

#### Scenario: @j1.file-fail @R348 a directory that cannot be created is a create directory failure (pinned test)

- **WHEN** the creation of `/logs` fails with `EACCES: permission denied`, and a session takes one event
- **THEN** the fault is `CreateDirectory` with the subject `/logs`, its message is `logging: create directory failed for files /logs/acme.log.lock (/logs): EACCES: permission denied`, and the writer called only `mkdir /logs`

#### Scenario: @j1.file-fail @R348 A listing failure before the plan is a list directory fault, and the next record lists again (pinned source)

- **WHEN** the first listing fails with `EIO: listing failed`, and a writer writes the records `lost` and `kept`
- **THEN** the first write fails with `ListDirectory` and the subject `/logs`, `/logs` holds only the marker, the second write lists again and succeeds, and `acme-20261027.log` holds only `kept`

#### Scenario: @j1.file-fail @R348 A failed open does not move the state (pinned source)

- **WHEN** a writer with `Size` at 40 bytes writes while the open of `acme.log` fails with `EACCES`, writes again, writes while the open of `acme_001.log` fails with `EMFILE`, and writes again
- **THEN** the first and the third write fail with `OpenFile` and the name of the file, the second and the fourth succeed, and the opens and closes are `open acme.log`, `open acme.log`, `close acme.log`, `open acme_001.log` and `open acme_001.log`

#### Scenario: @j1.file-fail @R348 A failed write does not count its bytes (pinned source)

- **WHEN** a writer with `Size` at 68 bytes writes a record of 34 bytes, a record that fails with a full disk, a record of 34 bytes and a record of 33 bytes
- **THEN** `acme.log` holds the first and the third record, which is an exact fit, and the fourth record is in `acme_001.log`

#### Scenario: @j1.file-fail @R348 A failed close at a roll drops the file, and a record with no open file is a write fault (pinned source)

- **WHEN** the close of `acme.log` fails with `EIO: close failed`, and a writer with `Size` at 40 bytes writes a record of 35 bytes, a second one, a record of 2 bytes and a fourth record
- **THEN** the second write fails with `CloseFile`, the third fails with `Write` and `no file is open`, the fourth opens `acme_001.log` and succeeds, and `acme.log` is closed one time

#### Scenario: @j1.file-fail @R348 Close gives each fault, keeps the ownership after a failed release, and a later close is safe (pinned source)

- **WHEN** the close of `acme-20261027.log` fails with `EIO: close failed` and the release fails with `EPERM: not permitted`, and a writer with one record closes three times, where the release succeeds from the second close
- **THEN** the first close gives `CloseFile` and `ReleaseOwnership` with the subject `/logs/acme.log.lock` and the marker stays, the second close calls only the release and gives no fault, and the third close calls no step

#### Scenario: @j1.file-fail @R348 A failed step of the acquisition is tried again at the next record (pinned source)

- **WHEN** a writer writes while the creation of `/logs` fails with `EACCES`, writes while `acme.log.lock` exists, and writes two times after the marker is gone
- **THEN** the first write fails with `CreateDirectory`, the second with `AcquireOwnership` and `EEXIST: file already exists`, the others succeed, and the writer called `mkdir` 3 times and `take` 2 times

#### Scenario: @j1.file-fail @R348 a failed open stops the write, deletes nothing and leaves the earlier file

- **WHEN** a writer on an adapter under `FileIoContract` with a limit of 4 bytes and `KeepNewest(1)` writes `aaaa`, a directory takes the name `acme_001.log`, and the writer writes `bbbb` and `cccc`
- **THEN** each of the two writes fails with `OpenFile` and the subject `acme_001.log`, `acme.log` holds `aaaa`, and nothing is deleted

#### Scenario: @j1.file-fail @R348 Report a failed open with its file and delete nothing

- **WHEN** a JVM writer with a limit of 4 bytes and `KeepNewest(1)` writes `aaaa`, a directory takes the name `acme_001.log`, and the writer writes `bbbb`
- **THEN** the write fails with `logging: open file failed for files <marker> (acme_001.log): not a regular log file`, where `<marker>` is the path of `acme.log.lock`, and `acme.log` holds `aaaa`

### Requirement: R349 One file writer on each target

The file writer and its test file system SHALL be one portable source for JVM, Scala.js and Scala Native, with no `java.nio` call. WHEN the file writer suite runs on each target, each target SHALL pass the same tests with the same leaf count. The JVM file destination SHALL be `FileOutput` over a `FileIo[Path]` adapter, and that adapter SHALL pass `FileIoContract` of `moon-lander-logging-tck`.

#### Scenario: @j1.file-parity @R349 The file writer runs on all targets

- **WHEN** the file writer suite runs on JVM, Scala.js and Scala Native, and a session with the JSON Lines set `acme`, `DailyAndSize` at 150 bytes and `KeepNewest(2)` takes two events at 2026-10-27 and one event at 2026-10-28, in a directory that holds the files of 2026-10-25 and 26 and `acme-old.jsonl`
- **THEN** each target confirms 3 records and leaves `acme-20261027_001.jsonl`, `acme-20261028.jsonl` and `acme-old.jsonl`, with the same leaf count

#### Scenario: @j1.file-parity @R349 The JVM adapter passes the file system contract

- **WHEN** `JvmFileIoTest` runs `FileIoContract` with `JvmLogging.fileIo()` on a temporary directory of the process
- **THEN** each leaf of the contract passes, and the contract source has no `java.nio` call
