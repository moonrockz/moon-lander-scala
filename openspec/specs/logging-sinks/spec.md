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

### Requirement: R348 Failures of a file set

IF a write step fails, THEN the writer SHALL stop with one fault and keep only successful changes. A failed open SHALL keep the active name. A failed write SHALL count no bytes and replay none. A failed close SHALL drop the file. Close SHALL release ownership and report each fault. IF release fails, THEN the writer SHALL keep the handle for retry and refuse writes with that fault until close succeeds. The next write SHALL acquire ownership and plan from disk.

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

- **WHEN** the close of `acme-20261027.log` fails with `EIO: close failed` and the release fails with `EPERM: not permitted`, and a writer with one record closes three times with a write between the first two closes, and release succeeds on the second close
- **THEN** the first close gives `CloseFile` and `ReleaseOwnership` with the subject `/logs/acme.log.lock` and the marker stays, an intervening write gives the release fault without a file system call, the second close calls only the release and gives no fault, and the third close calls no step

#### Scenario: @j1.file-fail @R348 A JVM release retry protects the next writer

- **WHEN** a marker close releases its lock and reports an error, another writer acquires the marker, the first writer retries close and a third local writer tries to write
- **THEN** the first handle closes once. The local writer and a probe in a second JVM cannot take the lock. The probe can take it after the second writer closes.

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

- **WHEN** `JvmFileIoTest` runs `FileIoContract` with `JvmFiles.fileIo()` on a temporary directory of the process
- **THEN** each leaf of the contract passes, and the contract source has no `java.nio` call

### Requirement: R350 A file system adapter for Node.js

`NodeFiles.fileIo()` SHALL use Node.js `fs`. It SHALL create markers exclusively and delete only its proven inode. It SHALL check file kinds, never truncate, and encode U+FFFD for half a surrogate pair. Opens SHALL use `O_NONBLOCK` if available. It SHALL follow no log link except a Windows link swapped after the kind check. Tail reads SHALL match the output inode. Closed files SHALL refuse writes and reads; close SHALL be idempotent. Without `fs`, steps SHALL fail with `NodeFiles.unavailable`.

#### Scenario: @j1.files-node @R350 a directory with the name of a log file is not opened and not removed

- **WHEN** a directory holds the directory `acme_001.log`, and the Node.js adapter owns the marker `acme.log.lock`, opens `acme_001.log` to append and removes that name
- **THEN** each of the two steps fails with `not a regular log file`, and after the release the directory holds only `acme_001.log`

#### Scenario: @j1.files-node @R350 the second writer of a file set has the error of the exclusive create, and the release deletes the marker

- **WHEN** a writer of `acme` writes `first`, and a second writer with its own adapter value writes `second`
- **THEN** the second write fails with `AcquireOwnership`, the subject `<directory>/acme.log.lock` and the detail `Error: EEXIST: file already exists, open '<directory>/acme.log.lock'`, the directory holds `acme.log` and `acme.log.lock`, and after the close of the first writer it holds only `acme.log`

#### Scenario: @j1.files-node @R350 a missing marker ends ownership

- **WHEN** an owned marker is removed before release
- **THEN** release succeeds, deletes nothing, and the adapter can acquire again

#### Scenario: @j1.files-node @R350 a replacement marker stays owned

- **WHEN** writer A's marker is removed, writer B creates a marker, and A releases
- **THEN** B's marker stays, B still owns it, and writer C is refused

#### Scenario: @j1.files-node @R350 a replacement directory keeps its marker

- **WHEN** A's directory moves away, B acquires in a new directory at the old path, and A releases
- **THEN** B's marker stays, B still owns it, and writer C is refused

#### Scenario: @j1.files-node @R350 inode zero cannot prove ownership

- **WHEN** bigint fstat gives inode 0 for the exclusive create and the owner releases
- **THEN** release succeeds without deletion, the marker stays, and the adapter can serve another set

#### Scenario: @j1.files-node @R350 a real unlink failure keeps ownership

- **WHEN** unlink fails with EACCES and the owner retries after the failure is removed
- **THEN** the first release fails and blocks another ownership, and the retry succeeds

#### Scenario: @j1.files-node @R350 a closed appender never touches a reused descriptor

- **WHEN** a file is closed, another file opens, and the old appender takes writes, a tail read and a second close
- **THEN** writes and the read fail with `the log file is closed`, close succeeds, and the other file stays open and empty

#### Scenario: @j1.files-node @R350 a FIFO cannot block append or tail read

- **WHEN** a real FIFO takes the log name just before append or tail read on POSIX
- **THEN** O_NONBLOCK prevents a wait, append fails with ENXIO, and the tail read refuses a nonregular descriptor

#### Scenario: @j1.files-node @R350 EMLINK and ELOOP refuse a log link

- **WHEN** append or the read-only tail open reports EMLINK or ELOOP after the kind check
- **THEN** the step fails with `not a regular log file`

#### Scenario: @j1.files-node @R350 a second release deletes nothing, and the marker of the next writer stays

- **WHEN** an adapter releases its ownership of `acme.log.lock`, a second adapter takes the ownership of the same file set, and the first ownership is released again
- **THEN** the second release succeeds, the directory still holds `acme.log.lock`, and the release of the second adapter deletes it

#### Scenario: @j1.files-node @R350 a step for a directory that the adapter did not make is refused

- **WHEN** a new adapter lists an existing directory, takes the ownership there, opens `acme.log` and removes `acme.log`, with no `makeDirectory` before
- **THEN** each step fails with `the log directory was not created through this adapter`, and the directory stays empty

#### Scenario: @j1.files-node @R350 a foreign path is refused before mkdir

- **WHEN** a test replaces mkdir with a failing call and supplies an absolute path of another platform
- **THEN** the adapter gives `the log directory is not an absolute path of this platform` before mkdir

#### Scenario: @j1.files-node @R350 a log directory that is not an absolute path of the platform is refused

- **WHEN** an adapter makes the log directory `/lander-no-drive/logs` on Windows, or `C:/lander-drive/logs` on a different platform, and a writer writes one record there
- **THEN** the step fails with `the log directory is not an absolute path of this platform`, the write fails with `CreateDirectory` and that text, and no directory appears

#### Scenario: @j1.files-node @R350 a symbolic log directory is refused, and no file follows it

- **WHEN** `logs` is a symbolic link to an empty directory, and a writer of `acme` in `logs` writes one record
- **THEN** the write fails with `CreateDirectory`, the path of `logs` and the detail `symbolic log directory`, and the directory behind the link stays empty

#### Scenario: @j1.files-node @R350 a write to a file below a log directory that was replaced is refused

- **WHEN** an adapter has `acme.log` open in `logs` and wrote `one`, the directory `logs` moves to `moved`, a new directory takes the path `logs`, and the open file takes the write `two` and the question about whole lines
- **THEN** the two steps fail with `logging directory changed`, `moved/acme.log` holds only `one`, and the new `logs` stays empty. After close, a write and a tail read both fail with `the log file is closed`. On Windows, which does not move a directory with an open file, the write succeeds and `logs/acme.log` holds the two lines

#### Scenario: @j1.files-node @R350 a log directory that was replaced is refused at each step

- **WHEN** an adapter made the directory `logs`, which holds `acme.log` with `one`, the directory moves to `moved`, a new directory takes the path, and the adapter takes the ownership, lists, opens `acme.log`, removes `acme.log` and makes the directory again
- **THEN** the first four steps fail with `logging directory changed`, the fifth succeeds, the new `logs` stays empty, and `moved/acme.log` holds `one`

#### Scenario: @j1.files-node @R350 a symbolic link with the name of a log file is not opened and not removed

- **WHEN** `acme_001.log` is a symbolic link to the file `other.txt` with the text `keep`, and the adapter that owns the set opens `acme_001.log`, removes it and lists the directory
- **THEN** the open and the removal fail with `not a regular log file`, the listing gives `acme.log.lock` as regular and `acme_001.log` as not regular, the link stays, and `other.txt` holds `keep`

#### Scenario: @j1.files-node @R350 a log file that became a symbolic link is not opened

- **WHEN** `acme.log` is a symbolic link to the file `other.txt` with the text `keep`, and a writer of `acme` writes `one`
- **THEN** the write has no fault, `other.txt` holds `keep`, and `acme_001.log` holds `one`

#### Scenario: @j1.files-node @R350 one adapter value serves one writer in one directory

- **WHEN** one adapter value makes a first directory, makes a second directory, takes the ownership `acme.log.lock`, takes the ownership `other.log.lock`, releases, and takes `other.log.lock` again
- **THEN** the second directory fails with `this adapter serves another log directory`, the second ownership fails with `this adapter serves one writer`, the first directory holds only `acme.log.lock` while the writer owns it, the last ownership succeeds, and the directory is empty after its release

#### Scenario: @j1.files-node @R350 half of a surrogate pair is written as three bytes, as the byte count of the plan

- **WHEN** a writer writes the text `a`, U+D800, `b` and a line feed
- **THEN** `acme.log` holds the bytes `61 EF BF BD 62 0A`, and their number is `ByteCount.ofText` of the text

#### Scenario: @j1.files-node @R350 a runtime with no Node.js module fails each write with one error text

- **WHEN** an adapter for a runtime with no `process` and no `require`, and one for a runtime whose `process` has no `getBuiltinModule`, each make the directory `logs`, and a writer on the first writes one record
- **THEN** each step fails with `the Node.js file system is not available: this runtime has no process.getBuiltinModule and no require`, the write fails with `CreateDirectory` and that text, and no directory `logs` appears

#### Scenario: @j1.files-node @R350 the module comes from process.getBuiltinModule, or from require where the process has none

- **WHEN** one adapter has the `process` of Node.js and no `require`, a second has a `process` with no `getBuiltinModule` and the `require` of Node.js, and each writer writes one record
- **THEN** the two writes have no fault, and the two files hold `one` and `two`

#### Scenario: @j1.files-node @R350 a partial write names the bytes that the file has, and the writer does not write them again

- **WHEN** the module takes 5 bytes in all and then fails each write with `ENOSPC: no space left`, and a writer writes `abc`, `defgh` and `ijk`, each with a line feed
- **THEN** the second write fails with `Write` and `Error: ENOSPC: no space left (after 1 bytes)`, the third fails with `Error: ENOSPC: no space left` and no byte count, and the file holds `abc`, a line feed and `d`

#### Scenario: @j1.files-node @R350 a write that takes no byte is a short write

- **WHEN** the module takes 3 bytes in all and then takes no byte and raises nothing, and a writer writes `abcdef` with a line feed
- **THEN** the write fails with `Write` and `short log write (after 3 bytes)`, and the file holds `abc`

#### Scenario: @j1.files-node @R350 a log file that becomes a symbolic link after the check of its kind is not followed, where the platform has O_NOFOLLOW

- **WHEN** the module replaces `acme.log` by a symbolic link to the file `other.txt` with the text `keep` just before the open of `acme.log`, on a platform whose `fs.constants` has `O_NOFOLLOW`
- **THEN** the open fails with `not a regular log file`, and `other.txt` holds `keep`. Windows has no `O_NOFOLLOW`, and the scenario asserts there only that `other.txt` holds `keep`

#### Scenario: @j1.files-node @R350 a regular replacement cannot approve a truncated output

- **WHEN** the open truncated file `acme.jsonl` moves to `saved.jsonl` and a regular file ending in LF takes its old name before the tail reopen
- **THEN** the write fails with `logging file changed`, `saved.jsonl` keeps its truncated bytes, and no record is appended to either file

### Requirement: R351 A file system adapter for Scala Native

On Scala Native, `NativeFiles.fileIo()` SHALL give a `FileIo[LogDirectory]` on the calls of POSIX or of Windows. Its ownership SHALL be a lock of the operating system on the marker: the marker SHALL stay after the release, and a second open file SHALL fail with `another writer has the lock`. It SHALL follow no link for a log file or the marker, SHALL open and remove only a regular file, SHALL never truncate, and SHALL write half of a surrogate pair as U+FFFD. A closed file SHALL take no call.

#### Scenario: @j1.files-native @R351 a directory with the name of a log file is not opened and not removed

- **WHEN** a directory holds the directory `acme_001.log`, and the Scala Native adapter owns the marker `acme.log.lock`, opens `acme_001.log` to append and removes that name
- **THEN** each of the two steps fails with `not a regular log file`, and after the release the directory holds `acme.log.lock` and `acme_001.log`

#### Scenario: @j1.files-native @R351 the second writer of a file set has the detail of the lock, and the marker stays after the release

- **WHEN** a writer of `acme` writes `first`, and a second writer with its own adapter value writes `second`
- **THEN** the second write fails with `AcquireOwnership`, the subject `<directory>/acme.log.lock` and the detail `another writer has the lock`, and the directory holds `acme.log` and `acme.log.lock` before and after the close of the first writer

#### Scenario: @j1.files-native @R351 the ownership is the lock of the operating system on the marker file

- **WHEN** the test takes the lock of the pinned adapter on `acme.log.lock` from its own open file, which is the lock of `flock(2)` on a POSIX platform and one byte near the end of the lock range on Windows, the adapter takes the ownership, the test closes its file, the adapter takes the ownership again, the test tries the lock two times from new open files, the adapter releases, and the test tries the lock once more
- **THEN** the first ownership fails with `another writer has the lock`, the second succeeds, the two tries of the test get no lock, and the last try gets the lock

#### Scenario: @j1.files-native @R351 a symbolic link with the name of the marker is not followed

- **WHEN** `acme.log.lock` is a symbolic link to the file `other.txt` with the text `keep`, the adapter takes the ownership, and a writer of `acme` writes `one`
- **THEN** the ownership fails with a text that starts with `open: `, the write fails with `AcquireOwnership`, the test gets the lock on `other.txt`, which holds `keep`, and the directory holds only the link

#### Scenario: @j1.files-native @R351 a FIFO with the name of the marker fails the ownership and does not stop the writer

- **WHEN** `acme.log.lock` is a FIFO with no reader on a POSIX platform, and the adapter takes the ownership
- **THEN** the step returns with a failure whose text starts with `open: `, and the directory holds only the FIFO

#### Scenario: @j1.files-native @R351 a junction with the name of the marker or of the log directory is refused

- **WHEN** on Windows `acme.log.lock` and `logs` are junctions to an empty directory, and the adapter takes the ownership, lists the directory and makes the directory `logs`
- **THEN** the ownership fails with a text that starts with `open: `, the listing gives each junction as not regular, `logs` fails with `symbolic log directory`, and the directory behind the junctions stays empty

#### Scenario: @j1.files-native @R351 the lock of the marker also stops a JVM writer

- **WHEN** on Windows the test has the lock that `FileChannel.tryLock` of a JVM takes on `acme.log.lock`, and the adapter takes the ownership, and then the two change their roles
- **THEN** the ownership fails with `another writer has the lock`, and the test gets no lock while the adapter has the ownership

#### Scenario: @j1.files-native @R351 a log directory on a network share is used

- **WHEN** on Windows a writer of `acme` writes `one` in `var/logs` below a path that starts with `//localhost/C$`, and a second writer writes there
- **THEN** the first write creates the directories and has no fault, and the second one fails with `another writer has the lock`

#### Scenario: @j1.files-native @R351 a log directory whose path has more than 260 characters is used

- **WHEN** a writer of `acme` with a limit of 4 bytes writes `one` and `two` in a log directory with such a path, and an adapter lists the directory and removes `acme.log`
- **THEN** each step succeeds, and the directory holds `acme.log.lock` and `acme_001.log` with `two`

#### Scenario: @j1.files-native @R351 a step for a directory that the adapter did not make is refused

- **WHEN** a new adapter lists an existing directory, takes the ownership there, opens `acme.log` and removes `acme.log`, with no `makeDirectory` before
- **THEN** each step fails with `the log directory was not created through this adapter`, and the directory stays empty

#### Scenario: @j1.files-native @R351 a foreign path is refused before mkdir

- **WHEN** a test replaces mkdir with a failing call and supplies an absolute path of another platform
- **THEN** the adapter gives `the log directory is not an absolute path of this platform` before mkdir

#### Scenario: @j1.files-native @R351 a log directory that is not an absolute path of the platform is refused

- **WHEN** an adapter makes the log directory `C:/lander-drive/logs` on a POSIX platform, or `/lander-no-drive/logs` on Windows, and a writer writes one record there
- **THEN** the step fails with `the log directory is not an absolute path of this platform`, the write fails with `CreateDirectory` and that text, and no directory appears

#### Scenario: @j1.files-native @R351 a symbolic log directory is refused, and no file follows it

- **WHEN** `logs` is a symbolic link to an empty directory, and a writer of `acme` in `logs` writes one record
- **THEN** the write fails with `CreateDirectory`, the path of `logs` and the detail `symbolic log directory`, and the directory behind the link stays empty

#### Scenario: @j1.files-native @R351 a log directory below a parent that is a symbolic link is created

- **WHEN** `var` is a symbolic link to a directory, and a writer of `acme` in `var/app/logs` writes `one`
- **THEN** the write has no fault, and `app/logs/acme.log` below the directory behind the link holds `one`

#### Scenario: @j1.files-native @R351 a write to a file below a log directory that was replaced is refused

- **WHEN** an adapter has `acme.log` open in `logs` and wrote `one`, the directory `logs` moves to `moved`, a new directory takes the path `logs`, and the open file takes the write `two` and the question about whole lines
- **THEN** the two steps fail with `logging directory changed`, `moved/acme.log` holds only `one`, and the new `logs` stays empty. After close, a write and a tail read both fail with `the log file is closed`. On Windows, which does not move a directory with an open file, the write succeeds and `logs/acme.log` holds the two lines

#### Scenario: @j1.files-native @R351 a log directory that was replaced is refused at each step

- **WHEN** an adapter made the directory `logs`, which holds `acme.log` with `one`, the directory moves to `moved`, a new directory takes the path, and the adapter takes the ownership, lists, opens `acme.log`, removes `acme.log` and makes the directory again
- **THEN** the first four steps fail with `logging directory changed`, the fifth succeeds, the new `logs` stays empty, and `moved/acme.log` holds `one`

#### Scenario: @j1.files-native @R351 a symbolic link with the name of a log file is not opened and not removed

- **WHEN** `acme_001.log` is a symbolic link to the file `other.txt` with the text `keep`, and the adapter that owns the set opens `acme_001.log`, removes it and lists the directory
- **THEN** the open and the removal fail with `not a regular log file`, the listing gives `acme.log.lock` as regular and `acme_001.log` as not regular, the link stays, and `other.txt` holds `keep`

#### Scenario: @j1.files-native @R351 a log file that became a symbolic link is not opened

- **WHEN** `acme.log` is a symbolic link to the file `other.txt` with the text `keep`, and a writer of `acme` writes `one`
- **THEN** the write has no fault, `other.txt` holds `keep`, and `acme_001.log` holds `one`

#### Scenario: @j1.files-native @R351 one adapter value serves one writer in one directory

- **WHEN** one adapter value makes a first directory, makes a second directory, takes the ownership `acme.log.lock`, takes the ownership `other.log.lock`, releases, and takes `other.log.lock` again
- **THEN** the second directory fails with `this adapter serves another log directory`, the second ownership fails with `this adapter serves one writer` and makes no marker, the last ownership succeeds, and the first directory holds `acme.log.lock` and `other.log.lock` at the end

#### Scenario: @j1.files-native @R351 a closed file and a released ownership take no call of the operating system again

- **WHEN** an adapter closes `acme.log` after the write `one`, the test opens and locks `other.txt`, the closed file takes the write `two`, the question about whole lines and a second close, the adapter releases, the test opens and locks `acme.log.lock`, and the adapter releases a second time
- **THEN** the write and the question fail with `the log file is closed`, the second close and the second release succeed, each descriptor of the test still has its lock, `acme.log` holds only `one`, and `other.txt` is empty

#### Scenario: @j1.files-native @R351 half of a surrogate pair is written as three bytes, as the byte count of the plan

- **WHEN** a writer writes the text `a`, U+D800, `b` and a line feed
- **THEN** `acme.log` holds the bytes `61 EF BF BD 62 0A`, and their number is `ByteCount.ofText` of the text

#### Scenario: @j1.files-native @R351 a partial write names the bytes that the file has, and the writer does not write them again

- **WHEN** the disk takes 5 bytes in all and is full after that, and a writer writes `abc`, `defgh` and `ijk`, each with a line feed
- **THEN** the second write fails with `Write` and `write: No space left on device (after 1 bytes)`, the third fails with `write: No space left on device` and no byte count, and the file holds `abc`, a line feed and `d`. On Windows the reason is `write: There is not enough space on the disk.`

#### Scenario: @j1.files-native @R351 a write that takes no byte is a short write

- **WHEN** the disk takes 3 bytes in all and then takes no byte and reports no error, and a writer writes `abcdef` with a line feed
- **THEN** the write fails with `Write` and `short log write (after 3 bytes)`, and the file holds `abc`

#### Scenario: @j1.files-native @R351 a write that a signal stops before its first byte is tried again

- **WHEN** the first 2 calls of `write` fail with `EINTR`, each later call takes 4 bytes at most, and a writer writes `abcdef` with a line feed
- **THEN** the write has no fault, the file holds the 7 bytes, and the adapter called `write` 4 times

#### Scenario: @j1.files-native @R351 a log file that becomes a symbolic link after the check of its kind is not followed

- **WHEN** the entry `acme.log` becomes a symbolic link to the file `other.txt` with the text `keep` just before the adapter opens `acme.log`
- **THEN** the open fails with `not a regular log file`, and `other.txt` holds `keep`

#### Scenario: @j1.files-native @R351 a log file that becomes a FIFO after the check of its kind is not written

- **WHEN** on a POSIX platform the entry `acme.log` becomes a FIFO just before the adapter opens `acme.log`
- **THEN** the open fails with `not a regular log file`, and the FIFO stays

#### Scenario: @j1.files-native @R351 no descriptor of the adapter stays open in a program that the process starts

- **WHEN** an adapter takes the ownership and opens `acme.log`, and the test reads the flags of each file that an open gave
- **THEN** the adapter opened 2 files. On a POSIX platform each one has `O_NONBLOCK` and `FD_CLOEXEC`, and on Windows no handle can be inherited

#### Scenario: @j1.files-native @R351 a failed marker close cannot authorize a roll

- **WHEN** closing the marker releases the lock and reports EIO, another writer takes the lock and the first writer tries to roll
- **THEN** the first writer reports the release fault and creates no file. After a close retry it must acquire the lock again. The other writer creates `acme_001.log` and releases. The next record goes there and `acme.log` stays unchanged.

#### Scenario: @j1.files-native @R351 a competing mkdir succeeds

- **WHEN** another process creates the last directory name before mkdir, so that the call fails
- **THEN** makeDirectory succeeds for a directory, and refuses a symbolic link

#### Scenario: @j1.files-native @R351 each error of an open that meets a link is a nonregular file refusal

- **WHEN** the open reports ELOOP or EMLINK, or on Windows `ERROR_STOPPED_ON_SYMLINK`, after the kind check
- **THEN** append fails with `not a regular log file`

### Requirement: R352 One contract for the two ownership rules

`FileIoContract[P]` SHALL take the `OwnershipRule` of its adapter, `Lock` or `Marker`, and SHALL have the same number of leaves for each rule. WHILE no writer is active, the directory of a file set SHALL hold the marker under `Lock` and SHALL NOT hold it under `Marker`. A marker with no owner SHALL NOT stop a writer under `Lock` and SHALL stop it under `Marker`. The JVM, Node.js and Scala Native adapters SHALL each pass the contract in a real directory.

#### Scenario: @j1.files-contract @R352 a second writer fails while the first one is active, and works after it (adapted from ownership_wbtest.mbt)

- **WHEN** a writer of `acme` writes `first`, a second writer and a session write to the same set, the first writer writes `more` and closes, and a later writer writes `fourth` and closes
- **THEN** each refused write fails with `AcquireOwnership` and the path of the marker, the directory holds `acme.log` and `acme.log.lock` while the first writer is active, after each close it holds `acme.log` and the marker under `Lock` and only `acme.log` under `Marker`, and `acme.log` holds `first`, `more` and `fourth`

#### Scenario: @j1.files-contract @R352 a lock file without an owner does not stop the next writer (adapted from ownership_wbtest.mbt)

- **WHEN** the rule is `Lock`, the directory holds `acme.log.lock` with the text `left by a crash`, a writer writes `after the crash` and closes, and a second writer writes `next` and closes
- **THEN** the four steps have no fault, the directory holds `acme.log` and `acme.log.lock` after each close, and `acme.log` holds the two lines

#### Scenario: @j1.files-contract @R352 a marker file that exists stops the next writer, and a close deletes the marker of its writer

- **WHEN** the rule is `Marker`, the directory holds `acme.log.lock` with the text `left by a crash`, and a writer writes `after the crash`. In a second directory a writer writes `one` and closes, and a second writer writes `two` and closes
- **THEN** the first write fails with `AcquireOwnership` and the path of the marker, the first directory holds only the marker with its text, the second directory holds `acme.log` and `acme.log.lock` while its writer is active and only `acme.log` after each close, and `acme.log` holds `one` and `two`

#### Scenario: @j1.files-contract @R352 The contract runs for each adapter with the same leaf count

- **WHEN** `JvmFileIoTest`, `NodeFileIoTest` and `NativeFileIoTest` run `FileIoContract` in a temporary directory, the first and the third with the rule `Lock` and the second with the rule `Marker`
- **THEN** each one passes 9 leaves of the contract, and the leaves that need a symbolic link fail on a POSIX platform that makes no link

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

### Requirement: R607 The console of Node.js

On Scala.js, `NodeConsole.consoleIo` SHALL write through `process.stdout` and `process.stderr`, and a write SHALL complete with the callback of the stream. It SHALL read the kind of a terminal from `isTTY` and `hasColors()`. An `error` event of a stream SHALL not end the process. In a runtime without process streams, each write SHALL fail with `NodeConsole.unavailable` and the terminal SHALL be unknown.

#### Scenario: @j1.console @R607 a stream is a color terminal, a plain terminal, redirected or unknown

- **WHEN** `isTTY` is true, false, missing or no boolean, and `hasColors` gives true, gives false or is missing
- **THEN** a terminal with colors is `ColorTerminal`, one without is `PlainTerminal`, a stream that is no terminal is `Redirected`, and each other one is `Unknown`

#### Scenario: @j1.console @R607 the hint comes from the environment of the process

- **WHEN** `process.env` has `NO_COLOR=1`, `TERM=dumb`, an empty `NO_COLOR` or no variable
- **THEN** the first two refuse colors and the last two permit them

#### Scenario: @j1.console @R607 a runtime without process streams has an unknown terminal and a failed write

- **WHEN** `process` is not defined, is null, or has no streams
- **THEN** the terminal is `Unknown` and a write fails with `the console is not available: this runtime has no process streams`

#### Scenario: @j1.console @R607 a write completes with the callback, and a failure has the text of Node.js

- **WHEN** one stream holds its callback, one calls it with the error `write EPIPE` and one raises `closed`
- **THEN** the first write waits for the callback, the others fail with `Error: write EPIPE` and `TypeError: closed`, and each stream has one `error` listener

### Requirement: R608 The console of Scala Native

On Scala Native, `NativeConsole.consoleIo` SHALL write to the standard streams of Linux, macOS and Windows. A pipe without a reader SHALL give a failed write, and SHALL leave no SIGPIPE and no changed signal action. A stream that cannot take all bytes at once SHALL get the rest later. A terminal SHALL count as a color terminal, and a Windows console SHALL get its ANSI mode and the characters as UTF-16, whatever its code page is.

#### Scenario: @j1.console @R608 a write to a pipe without a reader leaves no signal and changes no action

- **WHEN** no reader is left for standard error and a text is written
- **THEN** the write fails, and SIGPIPE has its default action, does not wait and is not blocked

#### Scenario: @j1.console @R608 a real terminal shows colors and each character

- **WHEN** standard error is a pseudoterminal, or on Windows a console with code page 437, and characters of two, three and four bytes are written
- **THEN** the stream is a color terminal, and the terminal has the characters

#### Scenario: @j1.console @R608 a stream that cannot take all bytes at once gets the rest later

- **WHEN** a text of 1 MiB goes to a pipe with a slow reader, which is nonblocking on a POSIX platform
- **THEN** the write succeeds and the reader gets each byte in its order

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

### Requirement: R613 Programs that write logs in a process of their own

A program on the JVM, on Node.js and on Scala Native that opens a log session SHALL have each accepted record on its console and in its files when its process ends. The process SHALL leave no ownership after a clean close. A file failure SHALL NOT stop the console. On the JVM and on Scala Native the ownership of a file set SHALL end with a killed process. On Linux and Windows a writer of one of these two targets SHALL stop a writer of the other one.

#### Scenario: @j1.programs @R613 a standalone session writes the console and both files, then drains before exit

- **WHEN** a program writes an event with two properties, an event with the text `é 😀 ✓` and an error of two lines to the console, to text files and to JSON Lines files, and closes its session
- **THEN** the exit code is 0, each of the three outputs has the three records in order, the report counts 3 accepted events and 3 written ones for each destination, and no writer owns the files

#### Scenario: @j1.programs @R613 No event means no file output

- **WHEN** a program writes one information event, and the filter of its text file takes errors only
- **THEN** the console has the event, and the program makes no log directory, log file or ownership marker

#### Scenario: @j1.programs @R613 a large volume reaches the pipe and the file completely and in order

- **WHEN** a program writes 4000 events of 72 characters to a console that is a pipe and to a text file
- **THEN** each of the two has the 4000 lines in order and no other line of the log

#### Scenario: @j1.programs @R613 File output fails but console output survives

- **WHEN** the parent of the log directory is a file, or the program has no write permission for the log directory on a POSIX platform, and the program writes three events
- **THEN** the exit code is 0, the console has the three events, the report has 0 written records and a failure for the files, and the directory has no new entry

#### Scenario: @j1.programs @R613 a burst, size rolls, retention and a restart through the public API

- **WHEN** a program writes events on two days of its clock to a colored console, to text files with a limit of 400 bytes that keep 3 files, and to daily JSON Lines files, then writes 500 events while the console waits and the queue takes 64, and a second process does the same in that directory
- **THEN** the report counts 436 events for which the queue was full, each output has the first 64 events of the burst, the JSON Lines files hold one file for each day, 3 text files of at most 400 bytes stay, the second process continues the files of the first one, and entries with similar names and the target of a symbolic link do not change

#### Scenario: @j1.programs @R613 Per-sink rules route one event differently to console and file

- **WHEN** a program writes a debug event in a category that only the file rules take, switches the filter of the session, and writes a second one, and a critical event comes in a category that the rules turn off
- **THEN** the console has only the event after the switch, the file has the two debug events, and no output has the critical event

#### Scenario: @j1.programs @R613 context enrichment reaches the outputs that ask for it

- **WHEN** a program writes an event with the property `Target` and two context properties, one of them with that name, to a console and a text file that show the context, to a text file that does not, and to JSON Lines files of named properties
- **THEN** the first two outputs have `{Target=native RequestId=req-99}` after the message, the second text file has only the message, and the JSON record has the value of the event in `properties` and the two values in `duplicateProperties`

#### Scenario: @j1.programs @R613 Restart after a killed process on native and wasm

- **WHEN** a process on the JVM or on Scala Native is killed while it writes to a file set, a second process wrote an event to that set before the kill, and a third one writes an event after it
- **THEN** the second process fails with `another writer has the lock`, the third one writes its event after the records of the killed process, and the files have no event of the second one, for each pair of the two targets on Linux and Windows

#### Scenario: @j1.programs @R613 a second writer in the process of the owner does not end its lock

- **WHEN** a process on the JVM or on Scala Native owns a file set, a second session of that process writes an event to the set and closes, and then another process on one of the two targets writes an event to it
- **THEN** the second session and the other process each fail with `another writer has the lock`, and the files have no event of the two

#### Scenario: @j1.programs @R613 A file without a lock

- **WHEN** an empty file has the name of the ownership marker and no process has a lock on it, and a program on the JVM or on Scala Native writes its first event
- **THEN** the program owns the file set and writes each event

#### Scenario: @j1.programs @R613 Concurrent owner or stale ownership marker

- **WHEN** a process on Node.js owns a file set or was killed while it owned the set, and another process writes an event to that set and to a second file set
- **THEN** the writes to the first set fail with `EEXIST`, the marker stays, the second set and the console have each event, and a program can write again after someone deletes the marker

### Requirement: R620 The log of a host stays open until its faults are reported

On the JVM, on Node.js and on Scala Native a host with a log session SHALL keep the session open through the command, the stop hooks, its last event and the reports of its faults, and SHALL then close it once within the drain limit of the session. Each fault SHALL go through the logger, and also to standard error when no console of the session wrote it there. A failed delivery SHALL go to standard error and SHALL change only the exit code 0, to 1.

#### Scenario: @j1.hosted-logs @R620 Shutdown hook and final report are logged

- **WHEN** a program logs from each hook of two services and from its command to a console on standard output and to a file, and its command succeeds or fails with a usage error
- **THEN** the two outputs have each hook in order and, after the last hook, the line `command.usage Invalid command usage` of the failed one, the exit code is 0 or 2, and no writer owns the files

#### Scenario: @j1.hosted-logs @R620 Drain failure preserves the primary exit reason

- **WHEN** a destination fails, and the command succeeds or fails with a usage error
- **THEN** the exit code is 1 or 2, a healthy console has each event, and standard error ends with `Log delivery failed` and a line with the destination and the failed step, and has no error text of the destination

#### Scenario: @j1.hosted-logs @R620 Cancellation or timeout before service startup

- **WHEN** the configuration fails in the factory, a start hook fails, the stop hooks take longer than the shutdown limit, or the caller cancels the run
- **THEN** the session is closed once, its file has the events from before and the fault, if there is one, and the exit code of a run that was not cancelled is 2 for the configuration and 1 for the other faults

#### Scenario: @j1.hosted-logs @R620 a fault goes directly to standard error when the console there does not show it

- **WHEN** a command fails, and the session has no console, a console on standard output, a console whose filter refuses the event, a console that failed before, a console that fails for that line alone or beside one whose filter refuses it, or a hook closed the session
- **THEN** standard error has the fault one time, as it has with a healthy console on standard error

#### Scenario: @j1.hosted-logs @R620 standard error has JSON records only when a program asks for them

- **WHEN** a host with the direct format JSON Lines and a console on standard error has a command that fails
- **THEN** standard error has one JSON record and no line of the log

#### Scenario: @j1.hosted-logs @R620 a standard error that is stalled ends the wait of the host at its limit

- **WHEN** a command fails and a write to standard error does not end
- **THEN** the run ends after 1 second with the exit code 2

### Requirement: R621 The signals of a parent and the log of its child

A host with a log session SHALL take the signals that a parent reads and hands to it, and SHALL keep the first one as its stop reason through the close of the session, a failed delivery and the result. A fault after the close of the session SHALL go to standard error one time.

#### Scenario: @j1.hosted-logs @R621 Signal remains authoritative during finalization

- **WHEN** the reader of a parent gives Interrupt one time while the command reads the stop request without giving up its thread, and the log file can be made or not
- **THEN** the stop hook reads `Signal(Interrupt)`, and the exit code is 0 when each record is written and 1 when the file failed

#### Scenario: @j1.hosted-logs @R621 a fault after the close of the session goes to standard error

- **WHEN** a stop hook closes the session and a later stop hook fails
- **THEN** standard error has the fault one time, the file does not have it, and the exit code is 1

### Requirement: R622 A hook can close the log session of its host

A program SHALL be able to close the log session of its host in a hook, so that a later hook finds each accepted record written. Each close SHALL give the same report. An event after the close SHALL be rejected and counted. The host SHALL close the session also when that hook does not run, fails or runs out of time, and when the factory raises an exception or the caller cancels the run.

#### Scenario: @j1.hosted-logs @R622 Diagnostic drain precedes telemetry flush

- **WHEN** the stop hook of a diagnostic service closes the session two times, before the stop hook of the telemetry service that started first, after a normal end or after a signal
- **THEN** the two closes give one equal report, and the telemetry hook sees the phase `Closed` and each accepted record confirmed

#### Scenario: @j1.hosted-logs @R622 Records after hosted close

- **WHEN** a hook gives an event to the logger after the close
- **THEN** no output has the event, and the report counts one rejected event

#### Scenario: @j1.hosted-logs @R622 Cleanup cannot depend on a successful stop hook

- **WHEN** the start hook of the service that closes the session fails, a stop hook before it takes all the time, or its own stop hook runs out of time before the close
- **THEN** the host closes the session, the file has the events from before and the fault, the fault is one line on standard error, and the exit code is 1

#### Scenario: @j1.hosted-logs @R622 an exception of the factory closes the session and passes out without a result

- **WHEN** a factory writes an event and then raises an exception
- **THEN** the destination has the event and is closed, the caller gets the exception, and the completion function does not run

#### Scenario: @j1.hosted-logs @R622 a resource of the factory lives until the result is reported

- **WHEN** a factory opens a resource in the scope of the run
- **THEN** the resource is released after the close of the session and after the completion function

### Requirement: R623 The result of a hosted run comes after its log

A host with a log session SHALL give the outcome, the exit code and the final report of the session to a completion function one time, after the close of the session. This SHALL also happen for a signal before the start and for a start that failed. A completion function that fails SHALL change only the exit code 0, to 1. Without that function the host SHALL write nothing to standard output.

#### Scenario: @j1.hosted-logs @R623 completion reports a pending signal before any hook or command

- **WHEN** Interrupt or Terminate waits before the run starts
- **THEN** the completion function prints one record with the reason `signal`, the code 0, no hook and no command, after the file has the event of the factory

#### Scenario: @j1.hosted-logs @R623 completion retains real lifecycle outcomes and closes before reporting

- **WHEN** a run ends with a signal during its start or its command, with a clean end, with a failed command, with a failed configuration, with a shutdown that timed out or with a session that the command closed
- **THEN** the completion function prints one record with the reason, the code, and the number of started hooks and commands, and its report has the phase `Closed` and each accepted record confirmed

#### Scenario: @j1.hosted-logs @R623 a completion function that fails changes the code 0 to 1

- **WHEN** the completion function prints its record and then fails, after a clean end or after a signal
- **THEN** standard output has that one record and the exit code is 1

#### Scenario: @j1.hosted-logs @R623 omitting completion preserves empty stdout and final drain on early signals

- **WHEN** a program without a completion function gets a signal before its start
- **THEN** standard output is empty, the file has the event of the factory, and the exit code is 0

### Requirement: R624 An interrupted fiber does not stop the log

A session SHALL write each event that it accepted, also when the fiber that logged it is interrupted in the same moment, such as by a shutdown limit. Later events of other fibers SHALL be written too, and the close SHALL NOT wait for its time limit.

#### Scenario: @j1.hosted-logs @R624 a fiber that is interrupted while it logs does not stop the writer

- **WHEN** the writer of a session has no work, a fiber logs an event and is interrupted in the step that takes the event, and then another fiber logs an event and closes the session
- **THEN** the destination has the two events in order, and the phase of the report is `Closed`

### Requirement: R625 A signal of the system and the log of a host

On the JVM, on Node.js and on Scala Native a host with a log session SHALL stop at the first signal that the system sends to its process, run its stop hooks and write the accepted records before the process ends. The exit code SHALL be 0 when no fault came. A second signal SHALL end the process at once with the status of that signal.

#### Scenario: @j1.hosted-logs @R625 a first signal stops gracefully and the stop hook logs reach the outputs

- **WHEN** a program on Linux or macOS waits in its command and gets a signal that the target can receive
- **THEN** the command ends, the console and the file have each stop hook in order, the exit code is 0, and no writer owns the files

#### Scenario: @j1.hosted-logs @R625 a second signal still ends the process at once

- **WHEN** a stop hook waits after the first signal and a second one comes
- **THEN** the process ends with 130, 131 or 143, and no later hook runs

#### Scenario: @j1.hosted-logs @R625 Parent-owned non-yielding worker

- **WHEN** SIGINT or SIGTERM comes while a command reads the stop request without giving up its thread, on Node.js in a worker whose parent thread has the listeners
- **THEN** the program stops with that signal as its reason, writes its records before the telemetry stops, and the listeners of the parent are the same ones as before

### Requirement: R628 A host takes its log session from its configuration

On the JVM, on Node.js and on Scala Native a host SHALL parse its arguments and load its configuration before it opens the log session that the configuration describes. A run that ends before that SHALL write no log file, SHALL write only its usage to standard output, and SHALL write a problem to standard error. Such a run SHALL end with 0 after `--help` and with 2 after wrong usage or a refused configuration.

#### Scenario: @j1.configured-logs @R628 Help and invalid config create no log files or lock markers

- **WHEN** a program gets `--help` beside a malformed file, or a file that is malformed or has the unknown key `logging.console.colour` beside a file output
- **THEN** help shows `--log-level` and ends with 0, each other run ends with 2 and names `acme.toml` or the key on standard error, and the directory has no new entry

#### Scenario: @j1.configured-logs @R628 CLI override controls session filtering and file output end to end

- **WHEN** the file has the level `Warning` and a JSON Lines file output, and the program gets `--log-level Debug` and writes a debug event
- **THEN** the console and the file have the event with its context, the exit code is 0, and no writer owns the files

#### Scenario: @j1.configured-logs @R628 Post-config session preserves drain, signal, and completion guarantees

- **WHEN** a configured run gets a signal while its command runs, its factory or a hook fails, or its shutdown runs out of time
- **THEN** its session is closed with each accepted record written, the code is that of a run with no configuration, and the completion function gets the result and the report one time

#### Scenario: @j1.configured-logs @R628 a refused run has one report in the chosen format

- **WHEN** a run is refused before its session opens, with the direct format text or JSON Lines
- **THEN** standard error has one text, or one JSON record in each line, and the completion function gets no report of a session

#### Scenario: @j1.configured-logs @R628 a stalled output does not keep a program that only shows its usage

- **WHEN** a write of the usage does not end
- **THEN** the run ends after 1 second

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

