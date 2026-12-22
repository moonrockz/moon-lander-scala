# Plan the next log file

An operator keeps rolling log files in one directory. Each record goes to
one file. A new file starts at a new UTC day or at a size limit, and old
files are deleted. This is journey J1.17. It gives these decisions as pure
values: the file name, the file action for the next record, and the files
that retention deletes. The code does no I/O and reads no clock, and it is
the same source on the JVM, Scala.js and Scala Native.

The plan gives the same results as the `rolling` package of Moon-Lander for
MoonBit for each of its 37 tests and 4 README examples.
[Parity with Moon-Lander](#parity-with-moon-lander) says what the evidence
covers and what stays open.

[Configure logging settings](log-settings.md) covers the keys of a log file
in configuration.

## The file set

A file set is a stem, a format and a rolling policy. Each part is a value
that is valid by construction:

```scala
import kyo.{Instant, Result}
import moonrockz.lander.logging.*

val files: Result[RollingError, FileSet] =
  for
    stem <- Stem.parse("acme")
    limit <- FileByteLimit.bytes(100L)
  yield FileSet(stem, FileFormat.JsonLines, RollingPolicy.DailyAndSize(limit))
```

`FileSet(stem)` has the defaults: the `Text` format and
`RollingPolicy.default`, which is a new file for each UTC day and at 10 MiB.

A stem has 1 to 64 characters: an ASCII letter, then ASCII letters, ASCII
digits, `_` and `-`. It does not end with `_` or `-` and digits, and it is
not a Windows device name such as `CON` or `LPT1`. `Stem.parse` gives the
broken rule and the input:

```scala
Stem.parse("a.b") match
  case Result.Failure(error) => error.message
  case _ => ""
// Invalid log file stem "a.b": the character "." is not an ASCII letter, an ASCII digit, _ or -
```

| Value | Constructor | Rule | Default |
| --- | --- | --- | --- |
| `Stem` | `Stem.parse(text)` | The stem rules above | None |
| `FileByteLimit` | `FileByteLimit.bytes(n)` | Greater than zero | 10485760 |
| `RetainedFileCount` | `RetainedFileCount.count(n)` | Greater than zero | 31 |
| `ByteCount` | `ByteCount.of(n)`, `ByteCount.ofText(text)` | Zero or more | `ByteCount.zero` |

| Policy | A new file starts |
| --- | --- |
| `RollingPolicy.Daily` | At each UTC day. The size has no effect. |
| `RollingPolicy.Size(limit)` | When the next record does not fit. The day has no effect. |
| `RollingPolicy.DailyAndSize(limit)` | At each UTC day, and in a day when the next record does not fit. |

## File names

For the stem `acme` and the `Text` format:

| Policy | First file | Next files |
| --- | --- | --- |
| `Daily` or `DailyAndSize` | `acme-20261027.log` | `acme-20261027_001.log`, `acme-20261027_002.log` |
| `Size` | `acme.log` | `acme_001.log`, `acme_002.log` |

`JsonLines` uses `.jsonl`. A sequence number has three digits up to `_999`
and then more digits: `_1000`. The date is the UTC day of the record.

`FileSet.parseName(text)` gives a `LogFileName` only for a name that the set
can make. `acme-old.log`, `acme-20261027.log.bak`, `acmex.log`,
`acme-20260231.log`, `acme-20261027_01.log` and a name of another format are
not owned. A file that is not owned is never appended to and never deleted.

`FileSet.markerName` is the name of the ownership marker, for example
`acme.log.lock`. It is not an owned name. It does not depend on the policy.

## Plan a record

`RollingState` holds the open file and its size. `plan` gives the action for
the next record. The adapter does the action and then tells the state:

```scala
def write(
    state: RollingState,
    now: Instant,
    record: String,
    listing: Seq[ListedFile]
): Result[RollingError.SequenceExhausted, RollingState] =
  val bytes = ByteCount.ofText(record)
  state.plan(now, bytes, listing).map {
    case FilePlan.Append(_) => state.wrote(bytes)
    case FilePlan.Open(name, existing) => state.opened(name, existing).wrote(bytes)
    case FilePlan.Roll(name, existing) => state.opened(name, existing).wrote(bytes)
  }
```

- `Append(name)`: write to the open file.
- `Open(name, existingSize)`: no file is open. Open this file to append.
- `Roll(name, existingSize)`: close the open file and open this file to
  append. Then run retention.

`RollingState(files)` is the state with no open file. The state is
immutable. Call `opened` and `wrote` only after the I/O succeeds, so a
failed action does not move the state.

With `DailyAndSize` at 100 bytes and the `JsonLines` format, records of 60,
40, 1, 99 and 1 bytes on 2026-10-27 give:

| Record bytes | Plan |
| --- | --- |
| 60 | `Open(acme-20261027.jsonl, 0)` |
| 40 | `Append(acme-20261027.jsonl)` |
| 1 | `Roll(acme-20261027_001.jsonl, 0)` |
| 99 | `Append(acme-20261027_001.jsonl)` |
| 1 | `Roll(acme-20261027_002.jsonl, 0)` |

The rules:

- A record that fits exactly is appended. One byte more rolls.
- A record is never split. An empty file takes a record that is larger than
  the limit, and the next record rolls.
- `ByteCount.ofText` counts UTF-8 bytes. Count the record with its line
  feed.
- A daily policy rolls when the UTC day of `now` is later than the day of
  the open file. When the clock moves back, the writer stays in the day of
  the open file.
- A time before 1970-01-01 plans as that day, and a time after 9999-12-31
  plans as that day.
- The largest sequence number is 2147483647. After it, `plan` fails with
  `RollingError.SequenceExhausted`. A name is never used again.

## After a restart

The plan reads the directory listing in two cases: when no file is open, and
when a daily policy moves to a later day. `needsListing(now)` tells which,
so an adapter lists the directory only then. Give the same `now` to
`needsListing` and to `plan`.

A `ListedFile` is one directory entry: its name, its size and whether it is
a regular file. The plan finds the newest owned file of the period. The
period is the UTC day of `now` for a daily policy, and all files for `Size`.

- When the newest file is a regular file with room for the record, the plan
  opens it with its size.
- When it is full, or it is a directory or a link, the plan opens the next
  sequence number.
- With no owned file in the period, the plan opens the first name.

With the default policy, a listing of `acme-20261027.log` with 10485760
bytes, `acme-20261027_001.log` with 2048 bytes and `acme.log.lock` gives
`Open(acme-20261027_001.log, 2048)` for a record on 2026-10-27.

## Retention

`FileSet.retention(retention, listing, active)` gives the files to delete,
oldest first:

```scala
def expired(files: FileSet, listing: Seq[ListedFile], active: LogFileName): Vector[LogFileName] =
  RetainedFileCount.count(3) match
    case Result.Success(count) => files.retention(Retention.KeepNewest(count), listing, active)
    case _ => Vector.empty
```

With the files of 2026-10-24 to 2026-10-27, the file `acme-20261027.log.bak`
and the file of 2026-10-27 active, the result is `acme-20261024.log`.

- `KeepNewest(n)` keeps the active file and the newest `n - 1` other owned
  files. `Retention.default` keeps 31 files.
- `KeepAll` deletes nothing.
- The order is the UTC day and then the sequence number of the name. The
  modification time has no effect.
- The active file is never in the result, also when it is not the newest.
- Only a regular file with an owned name is in the result. A directory, a
  link, the marker and a name with a similar form stay.

## Settings

`FileSettings` holds the file set and the retention:

```scala
def settings[P](name: SinkName, directory: P, stem: Stem): FileSettings[P] =
  FileSettings(SinkName.file(name), directory, FileSet(stem))
```

`SinkName.file` gives the sink name of a file, for example `file.audit`. The
value has the defaults: `Text`, `RollingPolicy.default`,
`Retention.default`, the ordered array for JSON properties, no context and
the session rules. The binder gives the same value for a file with only a
`directory`:

| Key | Value in `FileSettings` |
| --- | --- |
| `stem` | `files.stem` |
| `format` | `files.format` |
| `rolling` and `max_bytes` | `files.policy` |
| `retain_files` | `retention`: a number is `KeepNewest`, `"all"` is `KeepAll` |

The keys, their texts and each binding failure are the same as before
J1.17.

## What writes the files

On the JVM, `JvmLogging.file` writes rolling files. Its writer has its own
copy of the rules and does not call the plan yet. A reading of its code
finds the same rule for an exact fit, for an oversized record in an empty
file and for a clock that moves back. It finds a different result in these
cases:

- A new day when files of that day already exist.
- A restart when the directory holds a file of a later day.
- An owned name that is a directory or a link.
- Retention when the active file is not among the newest files.
- A time outside 1970 to 9999, and the end of the sequence numbers: the
  writer fails with an exception.
- A JSON Lines file whose last line has no line feed: the writer starts the
  next file. The plan has no input for the content of a file.

[PORTING.md](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md)
lists each case with the line of the code. Scala.js and Scala Native have
the plan and no file destination.

## Parity with Moon-Lander

The pinned package
[`pkgs/logging/rolling`](https://github.com/moonrockz/moon-lander/tree/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging/rolling)
has 37 tests in 4 files and 4 checked examples in its README.
`RollingParityTest` has one test for each, with the name of the upstream
test, its fixture values and its expected texts. It is a portable source for
the JVM, Scala.js and Scala Native. `RollingLaws` holds five generated laws
that compare the stem, the byte count, the names, the plans of a run and the
retention selection with models written apart from the code. Six scenarios
in `rolling_plan.feature` run on the JVM.

Scala additions, each with a test: a time outside 1970 to 9999 plans the
nearest day, the size of the open file stops at the largest `Long`, and a
stem is counted in Unicode code points.

`logging-sinks` stays `partial` in `openspec/port.yaml`. This slice is its
pure part. The writer on the plan, the file and console sinks of each target
and the failure type of a session are open.
