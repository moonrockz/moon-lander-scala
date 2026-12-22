# logging-sinks Specification

## Purpose

Deliver accepted events in a configured headless application, and plan the names, the rolls and the retention of its log files with pure values.

## Requirements

### Requirement: R32 Deliver accepted events

When a session receives events, it SHALL capture time once, preserve order, limit both bytes and count including in-flight work, drop newest on overflow and isolate failed destinations. Close SHALL stop admission and report delivery, loss and failures with bounded waiting. The JVM adapter SHALL support safe console lines and exclusive lazy files with UTC or size rolling and retention restricted to owned files.

#### Scenario: @j1.drain @R32 Deliver accepted events

- **WHEN** one destination fails and another succeeds
- **THEN** the healthy destination continues, the failed destination stops and repeated close reports the outcome

### Requirement: R34 Finalize the selected destinations

The host SHALL close the session after its last event even on failure. Delivery faults SHALL turn success into exit 1 and preserve earlier failures. Drain SHALL wait for the accepted prefix. Explicit sink filters SHALL override inherited live rules. The JVM adapter SHALL reject ambiguous stems and duplicate normalized file sets and avoid following links during rotation.

#### Scenario: @j1.drain @R34 Account for all selected outputs

- **WHEN** any healthy destination enables an event
- **THEN** admission charges the sum of the selected UTF-8 payloads and counts oversized records separately from full-queue drops

#### Scenario: @j1.drain @R34 Failed delivery

- **WHEN** the command succeeds but the final write fails
- **THEN** the process reports a delivery fault and returns 1

### Requirement: R76 Multi-sink bounded overload and byte-budget isolation

When one destination stalls or fails under queue limits while another stays healthy, the session SHALL stay non-blocking, keep `enabled` true, drop newest overflow to `full`, count oversized separately, stop charging queue bytes for failed destinations, and report exact non-negative per-sink `SinkCounts` on close.

#### Scenario: @j1.overload @R76 Stalled sink fills queue alongside healthy sibling and recovers before deadline

- **WHEN** destination A stalls on the first event while destination B is healthy, additional events exceed the count or byte limit, an oversized event arrives, and destination A then releases before the drain deadline
- **THEN** both destinations receive the exact accepted prefix in identical capture sequence order, newest overflow events are counted in `full`, the oversized event is counted in `oversized`, and `closeSnapshot` returns `LogClose.Acknowledged` with zero unsettled records per destination

#### Scenario: @j1.overload @R76 Second destination stalls under overload until close deadline

- **WHEN** healthy destination A writes the first event, destination B stalls on the first event, additional events fill the queue and overflow, and `closeSnapshot` reaches `limits.deadline`
- **THEN** `closeSnapshot` returns `LogClose.TimedOut` at the virtual deadline with destination A reporting `confirmed = 1` and `unsettled = accepted - 1`, destination B reporting `confirmed = 0` and `unsettled = accepted`, and overflow events counted in `Delivery.full`

#### Scenario: @j1.overload @R76 Failed sink frees byte budget and preserves per-sink conservation

- **WHEN** a destination fails during write or render under tight byte limits (including while an earlier write is in flight or when all selected sinks fail in render) while a sibling destination stays healthy
- **THEN** the failed destination stops consuming queue byte budget for later events, healthy siblings continue delivering within their own byte budget, `confirmed + lost + unsettled == admitted` holds with `unsettled >= 0`, and lost events are recorded in `Delivery.undelivered`

### Requirement: R77 Reentrant logging guard and failure observer isolation

`Session.open` SHALL accept an optional Kyo-effectful failure observer invoked outside the session lock on each new `SinkFailure` without raising. Any same-thread reentrant log attempt from a renderer, error formatter, or failure observer SHALL be rejected without blocking concurrent threads, counted in `Delivery.reentrant`, and excluded from `Delivery.successful` failure flips.

#### Scenario: @j1.reentrant @R77 Observer logs back into the failing session

- **WHEN** a destination fails a write, the failure observer receives the `SinkFailure` and attempts to emit a log event through the same `Session.logger` while an unrelated producer thread logs concurrently
- **THEN** the session records the failure once, counts the observer's recursive attempt in `Delivery.reentrant`, admits unrelated producer events normally, and delivers accepted events to healthy siblings

#### Scenario: @j1.reentrant @R77 Renderer or error formatter logs back into the same session

- **WHEN** a destination renderer or a `Throwable.toString` error formatter passed to `Logger.write` attempts to emit a log event through the same `Session.logger`
- **THEN** the recursive call returns without blocking or deadlocking, increments `Delivery.reentrant`, and preserves monotonic sequence numbers for accepted records

### Requirement: R78 Immediate post-timeout drain and independent parity record

After `Session.close` or `Session.closeSnapshot` finishes with `TimedOut`, any concurrent or later `Session.drain` SHALL return immediately with `timedOut = true` instead of waiting for another deadline. Multi-sink overload behavior SHALL be verified in `logging-tck` with Kyo virtual time, and upstream comparison plus missing shared-kit cases SHALL be recorded independently of `conformance/lock.json`.

#### Scenario: @j1.drain @R78 Concurrent and subsequent drains return immediately on timed-out close

- **WHEN** a stalled destination blocks an in-flight record while a concurrent `Session.drain` awaits it, a second record is queued, `Session.close` times out, and the caller invokes `Session.drain` again
- **THEN** both the concurrent drain and the subsequent drain complete immediately with `timedOut = true` without consuming another virtual deadline

#### Scenario: @j1.overload @R78 Record upstream comparison independently of virtual-time suites

- **WHEN** Scala overload delivery order, drop counts, and close outcomes are compared against the pinned upstream `logging-hosting-async/session` suite
- **THEN** `PORTING.md`, `openspec/port.yaml`, and the documentation site record the verified parity observations and missing shared-kit reference cases separately from the shared kit pinned by `conformance/lock.json`

### Requirement: R338 Typed rolling values

WHEN a caller makes a file stem, a byte count, a file byte limit or a retained file count, the smart constructor SHALL give the value or a `RollingError` that holds the input and the broken rule. A stem SHALL have 1 to 64 characters: an ASCII letter, then ASCII letters, ASCII digits, `_` and `-`. It SHALL NOT end with `_` or `-` and digits and SHALL NOT be a Windows device name. The defaults SHALL be `DailyAndSize` at 10485760 bytes, `KeepNewest(31)` and `Text`.

#### Scenario: @j1.roll-name @R338 a stem has 1 to 64 characters (pinned test)

- **WHEN** a caller parses the stems `` (empty), `a`, 64 times `a` and 65 times `a`
- **THEN** the empty text fails with `Empty`, `a` and the text of 64 characters parse, and the text of 65 characters fails with `TooLong`, and each error holds its input

#### Scenario: @j1.roll-name @R338 a stem starts with an ASCII letter (pinned test)

- **WHEN** a caller parses `acme`, `Zeta`, `1acme`, `_acme`, `-acme` and `éacme`
- **THEN** `acme` and `Zeta` parse and each other text fails with `NotLetterStart`

#### Scenario: @j1.roll-name @R338 a stem holds only ASCII letters, digits, _ and - (pinned test)

- **WHEN** a caller parses `my_app-2b`, `a.b`, `a b`, `a/b` and `café`
- **THEN** `my_app-2b` parses, and the others fail with `InvalidCharacter` of `.`, the space, `/` and `é`

#### Scenario: @j1.roll-name @R338 a stem does not end with _ or - and digits (pinned test)

- **WHEN** a caller parses `acme_001`, `acme-20261027`, `acme-1`, `acme2`, `acme-v1`, `acme_` and `acme-`
- **THEN** the first three fail with `NumericSuffix` and the last four parse

#### Scenario: @j1.roll-name @R338 a stem is not a Windows device name in any letter case (pinned test)

- **WHEN** a caller parses `CON`, `con`, `Con`, `PRN`, `aux`, `NUL`, `COM1`, `com9`, `COM0`, `lpt1`, `LPT9` and `Lpt0`, and then `CONX`, `cons`, `COM10`, `COMA`, `LPT`, `nulls` and `AUXI`
- **THEN** each text of the first list fails with `ReservedDeviceName` and each text of the second list parses

#### Scenario: @j1.roll-name @R338 a stem error names the input and the rule (pinned test)

- **WHEN** a caller reads the message of the failure of the stem `a.b`
- **THEN** the message is `Invalid log file stem "a.b": the character "." is not an ASCII letter, an ASCII digit, _ or -`

#### Scenario: @j1.roll-name @R338 a file byte limit is greater than zero (pinned test)

- **WHEN** a caller makes a file byte limit of 1, 0 and -1 bytes
- **THEN** 1 gives a limit of 1 byte, 0 fails with `NotPositiveByteLimit(0)`, -1 fails with `NotPositiveByteLimit(-1)`, and the default limit is 10485760 bytes

#### Scenario: @j1.roll-name @R338 a retained file count is greater than zero (pinned test)

- **WHEN** a caller makes a retained file count of 1, 0 and -1
- **THEN** 1 gives a count of 1, 0 fails with `NotPositiveFileCount(0)`, -1 fails with `NotPositiveFileCount(-1)`, and the default count is 31

#### Scenario: @j1.roll-name @R338 the defaults (pinned test)

- **WHEN** a caller reads the default policy, retention and format
- **THEN** the policy is `DailyAndSize` with the default limit, the retention is `KeepNewest` with the default count, the format is `Text`, and the extensions are `log` for `Text` and `jsonl` for `JsonLines`

#### Scenario: @j1.roll-name @R338 Each rolling error has its message (pinned source)

- **WHEN** a caller reads the message of a failure of each stem rule, of `NotPositiveByteLimit(0)`, `NotPositiveFileCount(-1)`, `NegativeByteCount(-1)` and `SequenceExhausted("acme_2147483647.log")`
- **THEN** each message is the text of the pinned source, for example `Invalid log file stem "Con": the text is a reserved Windows device name` and `No file name after "acme_2147483647.log": the sequence number is at its largest value`, and a `"` or a line feed in a stem is written with a backslash escape

#### Scenario: @j1.roll-name @R338 The first broken stem rule follows the order of the cases (pinned source)

- **WHEN** a caller parses `1` with 70 times `.`, then `1.b-1`, `a.b-1` and `com1-1`
- **THEN** the failures are `TooLong`, `NotLetterStart`, `InvalidCharacter` of `.` and `NumericSuffix`

#### Scenario: @j1.roll-name @R338 Rolling values compare by their numbers (pinned source)

- **WHEN** a caller sorts the byte counts 2, 0 and 1, takes the larger of the limits 100 and 1 and the smaller of the counts 31 and 1, sorts the stems `b`, `a2` and `a`, sorts `acme-20261027.jsonl` and `acme-20261027.log` of two file sets, and counts the bytes of `a` with half of a surrogate pair
- **THEN** the results are 0, 1, 2, then 100, then 1, then `a`, `b`, `a2` with the shorter text first, then the `.log` name before the `.jsonl` name, then 4

#### Scenario: @j1.roll-name @R338 A stem counts Unicode code points (pinned source)

- **WHEN** a caller parses `a` with U+1F600, 33 times U+1F600, `a` with 63 times U+1F600 and `a` with 64 times U+1F600
- **THEN** the failures are `InvalidCharacter(0x1F600)`, `NotLetterStart`, `InvalidCharacter(0x1F600)` and `TooLong`, and the message of the first holds the character one time in quotation marks

### Requirement: R339 Owned file names

A file set SHALL name a file `<stem>-<YYYYMMDD>` for a daily policy and `<stem>` for a size-only policy, then `_` and a sequence number of three digits or more from the second file, then `.log` or `.jsonl`. `parseName` SHALL give a name only for a text with this complete form, a real UTC date from 1970-01-01 to 9999-12-31 and the one text form of its number. The marker name SHALL be `<stem>.<extension>.lock` and SHALL NOT be an owned name. Names SHALL sort by day and then by number.

#### Scenario: @j1.roll-name @R339 dated names parse with their day and sequence (pinned test)

- **WHEN** the set `acme`, `Text`, `Daily` parses `acme-20261027.log`, `acme-20261027_001.log`, `acme-20261027_999.log`, `acme-20261027_1000.log`, `acme-19700101.log`, `acme-99991231.log` and `acme-20240229.log`
- **THEN** the days are 20753 for the first four, then 0, 2932896 and 19782, and the sequence numbers are 0, 1, 999, 1000, 0, 0 and 0

#### Scenario: @j1.roll-name @R339 names without a date belong to a size-only set (pinned test)

- **WHEN** the set `acme`, `JsonLines`, `Size` at the default limit parses `acme.jsonl`, `acme_001.jsonl`, `acme_2147483647.jsonl`, `acme-20261027.jsonl` and `acme.log`
- **THEN** the first three are owned with no day and the sequence numbers 0, 1 and 2147483647, and the last two are not owned

#### Scenario: @j1.roll-name @R339 names with a similar form are not owned (pinned test)

- **WHEN** the set `acme`, `Text`, `DailyAndSize` parses each of the 32 names of the pinned test, among them `acme-old.log`, `acme-20261027.log.bak`, `acmex.log`, `ACME-20261027.log`, `acme.log.lock`, `acme-20260231.log`, `acme-19691231.log`, `acme-20261027_000.log`, `acme-20261027_01.log`, `acme-20261027_0001.log`, `acme-20261027_2147483648.log` and `acme-+0261027.log`
- **THEN** no name is owned

#### Scenario: @j1.roll-name @R339 the marker name has the stem and the format (pinned test)

- **WHEN** a caller reads the marker name of the set `acme`, `Text`, `Daily` and of the set `acme`, `JsonLines`, `Size`
- **THEN** the names are `acme.log.lock` and `acme.jsonl.lock`

#### Scenario: @j1.roll-name @R339 names of one set sort by day and then by sequence (pinned test)

- **WHEN** a caller sorts `acme-20261028.log`, `acme-20261027_1000.log`, `acme-20261027_999.log` and `acme-20261027.log`
- **THEN** the order is `acme-20261027.log`, `acme-20261027_999.log`, `acme-20261027_1000.log`, `acme-20261028.log`

#### Scenario: @j1.roll-name @R339 the file set owns only its exact names (pinned README)

- **WHEN** the set `acme`, `Text` with the default policy parses `acme-20261027_001.log`, `acme-old.log`, `acme-20261027.log.bak`, `acme-20261027.jsonl` and its marker name
- **THEN** only `acme-20261027_001.log` is owned, and the marker name is `acme.log.lock`

#### Scenario: @j1.roll-name @R339 An owned name holds its text, and equal texts give equal names (Scala only)

- **WHEN** two sets with the stem `acme`, the format `Text` and the policies `Daily` and `DailyAndSize` parse `acme-20261027_001.log`, and the first set parses `acme-20000229.log`, `acme-20000301.log`, `acme-21000229.log`, `acme-20261131.log`, `acme-20261027_010.log`, `acme-20261027_099.log`, `acme-20261027_100.log`, `acme-20261027_0010.log`, `acme-20261027_0100.log`, `acmx-20261027.log` and `Acme-20261027.log`
- **THEN** the two names are equal and hold the text, the day 20753 and the sequence number 1, the days of the two dates of 2000 are 11016 and 11017, the three names with `_010`, `_099` and `_100` have the sequence numbers 10, 99 and 100, and `acme-21000229.log`, `acme-20261131.log`, the two names with four digits and the two names of another stem are not owned

#### Scenario: @j1.roll-name @R339 UtcFormat gives the UTC day of a time and the date digits of a day (Scala only)

- **WHEN** a caller asks for the UTC day of the epoch milliseconds 0, 86399999, 86400000, -1, 1793059200000 and 253402300799999, and for the date digits of the days 0, 11016, 20753 and 2932896
- **THEN** the days are 0, 0, 1, -1, 20753 and 2932896, the digits are `19700101`, `20000229`, `20261027` and `99991231`, and each date gives its day back

### Requirement: R340 The file plan

WHEN a writer asks for the plan of a record, the state SHALL give `Open`, `Append` or `Roll` with a file name. A nonempty file SHALL roll before a record that does not fit. An empty file SHALL take any record. A daily policy SHALL roll at a later UTC day and SHALL stay when the clock moves back. A first plan or a later day SHALL continue the newest owned entry of the period only if it is a regular file with room, else SHALL open the next name. IF no next name exists, THEN the plan SHALL fail.

#### Scenario: @j1.roll-plan @R340 the first record opens the first file of the day (pinned test)

- **WHEN** a new state of the set `acme`, `Text` plans a record of 10 bytes at 2026-10-27T00:00:00Z with an empty listing, with the default policy and with `Size` at the default limit
- **THEN** the plans are `open acme-20261027.log at 0` and `open acme.log at 0`

#### Scenario: @j1.roll-plan @R340 an exact fit appends and one byte over rolls (pinned test)

- **WHEN** a state with `DailyAndSize` at 100 bytes writes records of 60, 40 and 1 bytes, and a second state writes 60 and 41 bytes
- **THEN** the first plans are `open acme-20261027.log at 0`, `append acme-20261027.log` and `roll acme-20261027_001.log` and the last size is 1, and the second plans are `open acme-20261027.log at 0` and `roll acme-20261027_001.log`

#### Scenario: @j1.roll-plan @R340 a record larger than the limit goes whole into an empty file (pinned test)

- **WHEN** a state with `Size` at 10 bytes writes records of 25, 1, 25 and 25 bytes
- **THEN** the plans are `open acme.log at 0`, `roll acme_001.log`, `roll acme_002.log` and `roll acme_003.log`, and the last size is 25

#### Scenario: @j1.roll-plan @R340 multibyte text counts UTF-8 bytes (pinned test)

- **WHEN** a caller counts the text of U+00E9, U+2713, U+1F600 and a line feed, and a state with `Size` at 20 bytes writes three records of that size
- **THEN** the count is 10 bytes and the plans are `open acme.log at 0`, `append acme.log` and `roll acme_001.log`

#### Scenario: @j1.roll-plan @R340 a new UTC day rolls to the first file of that day (pinned test)

- **WHEN** a state with `DailyAndSize` at 100 bytes writes two records of 90 bytes on 2026-10-27 and then plans a record of 5 bytes at 23:59:59.999 of that day and at 2026-10-28T00:00:00Z
- **THEN** the active file is `acme-20261027_001.log`, and the plans are `append acme-20261027_001.log` and `roll acme-20261028.log`

#### Scenario: @j1.roll-plan @R340 a clock that moves back stays in the day of the active file (pinned test)

- **WHEN** a state with `Daily` writes a record on 2026-10-28 and then plans a record on 2026-10-27 and on 2026-10-29
- **THEN** the plans are `append acme-20261028.log` and `roll acme-20261029.log`

#### Scenario: @j1.roll-plan @R340 a size-only policy does not roll at a new day (pinned test)

- **WHEN** a state with `Size` at 100 bytes writes 10 bytes on 2026-10-27 and plans 10 bytes on 2026-11-01
- **THEN** the plan is `append acme.log`

#### Scenario: @j1.roll-plan @R340 a daily-only policy does not roll at any size (pinned test)

- **WHEN** a state with `Daily` writes three records of 100000000 bytes on one day
- **THEN** the plans are `open acme-20261027.log at 0` and two times `append acme-20261027.log`, and the last size is 300000000

#### Scenario: @j1.roll-plan @R340 an open file does not read the listing (pinned test)

- **WHEN** a state with `Daily` and the open file `acme-20261027.log` plans a record on the same day with a listing that holds `acme-20261027_005.log`
- **THEN** the plan is `append acme-20261027.log`

#### Scenario: @j1.roll-plan @R340 a restart appends to the newest file of the day when it has room (pinned test)

- **WHEN** a new state with `DailyAndSize` at 100 bytes plans with the listing `acme-20261027_001.log` of 50 bytes, `acme-20261026_007.log` of 1 byte, `acme-20261027.log` of 100 bytes and `acme-old.log` of 1 byte: 50 bytes on 2026-10-27, 51 bytes on 2026-10-27 and 51 bytes on 2026-10-28
- **THEN** the plans are `open acme-20261027_001.log at 50`, `open acme-20261027_002.log at 0` and `open acme-20261028.log at 0`

#### Scenario: @j1.roll-plan @R340 a restart puts an oversized record in an empty newest file (pinned test)

- **WHEN** a new state with `Size` at 10 bytes plans a record of 50 bytes with the listing `acme.log` of 10 bytes and `acme_001.log` of 0 bytes
- **THEN** the plan is `open acme_001.log at 0`

#### Scenario: @j1.roll-plan @R340 a restart of a daily-only set appends at any size (pinned test)

- **WHEN** a new state with `Daily` plans a record of 50 bytes with the listing `acme-20261027.log` of 999999999 bytes
- **THEN** the plan is `open acme-20261027.log at 999999999`

#### Scenario: @j1.roll-plan @R340 a restart does not append to a directory or a link (pinned test)

- **WHEN** a new state with `Size` at 100 bytes plans a record of 1 byte with the listing `acme.log`, a regular file of 1 byte, and `acme_001.log`, an entry that is not a regular file
- **THEN** the plan is `open acme_002.log at 0`

#### Scenario: @j1.roll-plan @R340 A dated set does not continue a directory or a link (pinned source)

- **WHEN** the listing of a daily and size set holds `acme-20261027.log` with 1 byte and a directory `acme-20261027_001.log`, and a record of 1 byte arrives on 2026-10-27 with no open file, and then with `acme-20261026.log` open
- **THEN** the plans are `open acme-20261027_002.log at 0` and `roll acme-20261027_002.log`

#### Scenario: @j1.roll-plan @R340 the state counts the existing size after a restart (pinned test)

- **WHEN** a new state with `Size` at 100 bytes writes 30 bytes with the listing `acme.log` of 60 bytes, and then plans records of 10 and of 11 bytes
- **THEN** the size is 90 bytes, and the plans are `append acme.log` and `roll acme_001.log`

#### Scenario: @j1.roll-plan @R340 the last sequence number is exhausted, not used again (pinned test)

- **WHEN** a state with `Size` at 10 bytes has the open file `acme_2147483647.log` with 10 bytes and plans records of 1 and of 0 bytes, and a new state plans 1 byte with that file of 10 bytes in the listing
- **THEN** the plan of 1 byte fails with `SequenceExhausted("acme_2147483647.log")`, the plan of 0 bytes is `append acme_2147483647.log`, and the restart fails with the same error

#### Scenario: @j1.roll-plan @R340 a byte count is zero or more (pinned test)

- **WHEN** a caller makes the byte counts -1 and 0, counts the text of U+00E9 and a line feed, and a new state with `Daily` plans a record of 0 bytes
- **THEN** -1 fails with `NegativeByteCount(-1)`, 0 is the zero count, the text has 3 bytes, and the plan is `open acme-20261027.log at 0`

#### Scenario: @j1.roll-plan @R340 a new day reads the listing and continues the files of an earlier run (pinned test)

- **WHEN** a state with `DailyAndSize` at 100 bytes has the open file `acme-20261027.log` and plans on 2026-10-28 with the listing `acme-20261028.log` of 100 bytes and `acme-20261028_002.log` of 40 bytes: 10 bytes, 70 bytes, and 10 bytes with an empty listing
- **THEN** the state needs the listing on 2026-10-28 and not on 2026-10-27, a new state needs it, and the plans are `roll acme-20261028_002.log at 40`, `roll acme-20261028_003.log` and `roll acme-20261028.log`

#### Scenario: @j1.roll-plan @R340 a day with two size rolls (pinned README)

- **WHEN** a state of the set `acme`, `JsonLines`, `DailyAndSize` at 100 bytes writes records of 60, 40, 1, 99 and 1 bytes at the epoch millisecond 1793110987024
- **THEN** the plans are `open acme-20261027.jsonl at 0`, `append acme-20261027.jsonl`, `roll acme-20261027_001.jsonl`, `append acme-20261027_001.jsonl` and `roll acme-20261027_002.jsonl`

#### Scenario: @j1.roll-plan @R340 a restart appends to the newest file of the day (pinned README)

- **WHEN** a new state with the default policy plans a record of 120 bytes with the listing `acme-20261027.log` of 10485760 bytes, `acme-20261027_001.log` of 2048 bytes and `acme.log.lock`
- **THEN** the plan is `Open` of `acme-20261027_001.log` with the existing size 2048

#### Scenario: @j1.roll-plan @R340 A new state has its file set, no active file and no bytes (pinned source)

- **WHEN** a caller makes a state of a set, and then opens `acme-20261027.log` with 7 bytes and writes 5 bytes
- **THEN** the new state has the set, no active file and the size 0, the later state has the active file and the size 12, and the first state did not change

#### Scenario: @j1.roll-plan @R340 A size-only set needs the listing only before the first open (pinned source)

- **WHEN** a state with `Size` has an open file and the day changes, and a state with `Daily` has the open file `acme-20261028.log` and the clock shows 2026-10-27, the end of 2026-10-28 and 2026-10-29
- **THEN** the size-only state needs no listing, and the daily state needs the listing only on 2026-10-29

#### Scenario: @j1.roll-plan @R340 A roll gives the next sequence number in its one text form (Scala only)

- **WHEN** a state with `Size` at 10 bytes has a full open file `acme.log`, `acme_009.log`, `acme_099.log`, `acme_999.log` or `acme_2147483646.log` and plans a record of 1 byte, and a new state plans 1 byte with a full `acme_099.log` in the listing
- **THEN** the plans are `roll acme_001.log`, `roll acme_010.log`, `roll acme_100.log`, `roll acme_1000.log` and `roll acme_2147483647.log`, and the restart gives `open acme_100.log at 0`

#### Scenario: @j1.roll-plan @R340 A time outside 1970 to 9999 plans the nearest day (Scala only)

- **WHEN** a new state with `Daily` plans at one millisecond before 1970-01-01, at the earliest `Instant`, at 10000-01-01T00:00:00Z and at the latest `Instant`
- **THEN** the plans are `open acme-19700101.log at 0` for the two early times and `open acme-99991231.log at 0` for the two late times, the file set owns both names, and a writer in `acme-19700101.log` appends at an earlier time and rolls to `acme-19700102.log` on 1970-01-02

#### Scenario: @j1.roll-plan @R340 The size of the active file stops at the largest number (Scala only)

- **WHEN** a state with `Size` at 10 bytes has an open file of 9223372036854775807 bytes and writes 1 byte
- **THEN** the size is 9223372036854775807 and the next plan is `roll acme_001.log`

### Requirement: R341 Retention selection

WHEN a caller asks which files retention deletes, the file set SHALL give only regular entries of the listing whose names it owns, without the active file and with no name two times. `KeepNewest(n)` SHALL keep the active file and the newest `n - 1` other owned files, by UTC day and then by sequence number, and SHALL give each other owned file, oldest first. `KeepAll` SHALL give no file.

#### Scenario: @j1.roll-retain @R341 retention keeps the newest files including the active file (pinned test)

- **WHEN** the listing holds `acme-20261027_001.log`, `acme-20261025.log`, `acme-20261028.log`, `acme-20261027.log` and `acme-20261026.log`, and `acme-20261028.log` is active
- **THEN** `KeepNewest(3)` gives `acme-20261025.log` and `acme-20261026.log`, `KeepNewest(1)` gives the four other files oldest first, and `KeepNewest(5)`, `KeepNewest(31)` and `KeepAll` give no file

#### Scenario: @j1.roll-retain @R341 retention counts the active file when the listing does not have it (pinned test)

- **WHEN** the listing holds `acme-20261027.log` and `acme-20261028.log`, and the active file is `acme-20261029.log`
- **THEN** `KeepNewest(2)` gives `acme-20261027.log`

#### Scenario: @j1.roll-retain @R341 retention never deletes the active file, even when it is not newest (pinned test)

- **WHEN** the listing holds `acme-20261027.log`, `acme-20261028.log` and `acme-20261026.log`, and `acme-20261027.log` is active
- **THEN** `KeepNewest(2)` gives `acme-20261026.log`

#### Scenario: @j1.roll-retain @R341 retention sorts by sequence number, not by name text (pinned test)

- **WHEN** the listing holds `acme-20261027_1000.log`, `acme-20261027_999.log` and `acme-20261027_998.log`, and `acme-20261027_1001.log` is active
- **THEN** `KeepNewest(3)` gives `acme-20261027_998.log`

#### Scenario: @j1.roll-retain @R341 retention deletes only regular files of the complete owned form (pinned test)

- **WHEN** the listing holds `acme-old.log`, `acme-20261027.log.bak`, `acmex.log`, `other-20261020.log`, `acme-20261020.jsonl`, `acme.log.lock`, `acme.log`, `notes.txt`, the entries `acme-20261021.log` and `acme-20261022.log` that are not regular files, and `acme-20261023.log` two times, and `acme-20261028.log` is active
- **THEN** `KeepNewest(1)` gives `acme-20261023.log` one time and no other name

#### Scenario: @j1.roll-retain @R341 two formats of one stem keep their own files (pinned test)

- **WHEN** the listing holds `acme-20261026.log`, `acme-20261027.log`, `acme-20261026.jsonl` and `acme-20261027.jsonl`, and each of the sets `Text` and `JsonLines` has its file of 2026-10-27 active
- **THEN** `KeepNewest(1)` gives `acme-20261026.log` for the text set and `acme-20261026.jsonl` for the JSON Lines set

#### Scenario: @j1.roll-retain @R341 keep the newest three files (pinned README)

- **WHEN** the listing holds `acme-20261024.log`, `acme-20261025.log`, `acme-20261026.log`, `acme-20261027.log` and `acme-20261027.log.bak`, and `acme-20261027.log` is active
- **THEN** `KeepNewest(3)` gives `acme-20261024.log`

#### Scenario: @j1.roll-retain @R341 Retention of a size-only set sorts by sequence number (Scala only)

- **WHEN** the listing of a size-only set holds `acme_1000.log`, `acme.log`, `acme_999.log` and `acme_002.log`, `acme_1000.log` is active, and a second listing also holds `acme-20261027.log`
- **THEN** `KeepNewest(2)` gives `acme.log` and `acme_002.log`, and `KeepNewest(1)` on the second listing gives `acme.log`, `acme_002.log` and `acme_999.log` and not the dated name

### Requirement: R342 Settings hold the typed rolling values

`FileSettings` SHALL hold a `FileSet` and a `Retention`. A caller SHALL be able to make file settings in code, with the defaults `Text`, `RollingPolicy.default`, `Retention.default`, `OrderedArray`, no context and no filter. The binder SHALL give the same typed values from the keys `stem`, `format`, `rolling`, `max_bytes` and `retain_files`. Each binding failure SHALL keep its path, its text and its place in the order of the checks.

#### Scenario: @j1.roll-name @R342 File settings made in code hold the defaults (Scala only)

- **WHEN** a caller makes `FileSettings` from the sink name `file.audit`, the directory `/var/log/acme` and `FileSet(stem)` of the stem `audit`
- **THEN** the file set is `audit`, `Text`, `DailyAndSize` at 10485760 bytes, the retention is `KeepNewest(31)`, the properties are `OrderedArray`, the context is off, there is no filter, the value equals the bound settings of `[logging.files.audit]` with only that directory, and its plan at 2026-10-27 is `open audit-20261027.log at 0`

#### Scenario: @j1.roll-name @R342 File settings made in code take each typed value (Scala only)

- **WHEN** a caller makes `FileSettings` with the set `traces`, `JsonLines`, `Size` at 4096 bytes, `KeepAll`, `NamedObject`, context on and a filter at `Warning`
- **THEN** the settings hold each value, `stem` is `traces`, `format` is `JsonLines`, the minimum level is `Warning` and the marker name is `traces.jsonl.lock`

#### Scenario: @j1.roll-name @R342 The binder gives the file set and the retention of a file (Scala only)

- **WHEN** the binder reads the named file fixture of the pinned binder tests, a file with `rolling = "size"` and `max_bytes = 4096`, and a file with `rolling = "daily"` and `max_bytes = 4096`
- **THEN** `main` has the set `main`, `JsonLines`, `DailyAndSize` at 2048 bytes and `KeepNewest(7)`, `trace` has the set `traces`, `Text`, `Daily` and `KeepAll`, the size file has `Size` at 4096 bytes, and the daily file has `Daily`

#### Scenario: @j1.roll-name @R342 Binding failures keep their paths and texts (Scala only)

- **WHEN** the binder reads a file with the stem `` (empty), 65 times `a`, `1acme`, `a.b`, `acme-1` or `con`, with `max_bytes = 0`, with `rolling = "daily"` and `max_bytes = -1`, with `retain_files = 0` or `-1`, and with more than one invalid key
- **THEN** the first four stems fail at `logging.files.main.stem` with `invalid log file stem: expected an ASCII letter and then at most 63 ASCII letters, ASCII digits, _ or -`, `acme-1` with `invalid log file stem: the text must not end with _ or - and digits`, `con` with `invalid log file stem: the text is a reserved Windows device name`, a limit with `invalid file byte limit: the value must be greater than zero`, a count with `invalid retained file count: the value must be greater than zero`, and `max_bytes` fails before `rolling` and `rolling` before `retain_files`

### Requirement: R343 One rolling suite on each target

The rolling values and the plan SHALL be one portable source for JVM, Scala.js and Scala Native, with no file system call and no clock read. WHEN the rolling suite runs on each target, each target SHALL pass the same tests with the same leaf count.

#### Scenario: @j1.roll-parity @R343 The rolling plan runs on all targets

- **WHEN** the rolling suite runs on JVM, Scala.js and Scala Native
- **THEN** each target gives `open acme-20261027.jsonl at 0` and `roll acme-20261027_001.jsonl` for records of 60 and 41 bytes at a limit of 100 bytes, `roll acme-20261028.jsonl` on the next day, `acme-20261026.jsonl` for `KeepNewest(2)`, and the same message for the stem `acme-1`, with the same leaf count
