# Design

## Context

The pinned package `pkgs/logging/rolling` decides three things for a rolling log file: the
file name, the file action for the next record, and the files that retention deletes. It does
no I/O. Its inputs are the settings, a time, the byte size of the record and a list of
directory entries. Its tests are 37 tests in 4 files, and its README has 4 checked examples.

The Scala port has the same decisions in `RollingWriter`, a private class of `JvmLogging.scala`
in the JVM-only module `moon-lander`. See [proposal.md](proposal.md) for the motivation.

| Topic | Pinned upstream | Scala before this change |
| --- | --- | --- |
| Stem | `LogFileStem::parse`, 6 rules in `StemRule` | `Stem.parse`, 3 rules in `Stem.Invalid` |
| Size limit | `FileByteLimit` inside `Size` and `DailyAndSize` | `maxBytes: Long` next to `enum Rolling` |
| Retention | `Retention`: `KeepNewest(RetainedFileCount)`, `KeepAll` | `retained: Option[Int]` |
| File set | `FileSet` of stem, format and policy | Three fields of `FileSettings` |
| Owned name | `FileSet::parse_name` gives a `LogFileName` | A regular expression in `RollingWriter` |
| Next action | `RollingState::plan` gives a `FilePlan` | `RollingWriter.write`, mixed with `java.nio` |
| Retention selection | `FileSet::retention` gives the names | `RollingWriter.retain`, mixed with deletes |
| Settings in code | Public constructors with defaults | `FileSettings` only from the binder |
| Targets | Each target | JVM |
| Tests without a file | 37 tests, 4 README examples | None |

## Goals / Non-Goals

**Goals:**

- Each pinned test and each README example of the package has a Scala test with the pinned
  fixture values and the pinned expected texts.
- The rolling values and the plan are one portable source with no effect type and no
  `java.nio`. They run on JVM, Scala.js and Scala Native with the same leaf count.
- File settings hold values that are valid by construction, and a caller can make them in
  code.
- No bound setting, binding failure or written file changes.

**Non-Goals:**

- No writer on top of the plan. `RollingWriter` keeps its own rules in this slice (WRT-1).
- No file destination for Scala.js or Scala Native.
- No ownership marker, lock or stale marker rule in the pure package. Only the marker name.
- No change to the console sink, the text formats or the failure type of a session.

## Decisions

The worked example is the file set of the pinned tests: the stem `acme`, the format `Text` and
a policy. The fixture time is 2026-10-27T00:00:00Z, the epoch millisecond 1793059200000 and the
UTC day 20753.

### VAL-1. Each rolling number has its own type and a smart constructor

```scala
opaque type Stem = String
object Stem:
  def parse(text: String): Result[RollingError.InvalidStem, Stem]

opaque type ByteCount = Long
object ByteCount:
  val zero: ByteCount
  def of(bytes: Long): Result[RollingError.NegativeByteCount, ByteCount]
  def ofText(text: String): ByteCount

opaque type FileByteLimit = Long
object FileByteLimit:
  val default: FileByteLimit // 10485760
  def bytes(bytes: Long): Result[RollingError.NotPositiveByteLimit, FileByteLimit]

opaque type RetainedFileCount = Int
object RetainedFileCount:
  val default: RetainedFileCount // 31
  def count(count: Int): Result[RollingError.NotPositiveFileCount, RetainedFileCount]
```

Each constructor returns the precise case of `RollingError`, so a caller does not match a case
that cannot occur. Each type has an `Ordering` and a `value` extension. `Stem` and `LogFileName` sort texts with the shorter text first and then by UTF-16 code units, as `Compare for String` of the MoonBit core library does. `RollingError.message`
gives the pinned texts and writes each input through `moonrockz.lander.core.Quoted`.

`Stem.parse("a.b")` fails with `InvalidStem("a.b", StemRule.InvalidCharacter('.'))`, and its
message is `Invalid log file stem "a.b": the character "." is not an ASCII letter, an ASCII
digit, _ or -`.

The names `Stem` and `FileFormat` stay. Upstream calls the stem `LogFileStem`. The Scala names
are in use in `moon-lander` and in the tests of earlier slices, and the package name already
says `logging`.

A character is a Unicode code point, as upstream `Char` is. `StemRule.InvalidCharacter` holds
the code point as an `Int`, because a Scala `Char` cannot hold U+1F600. The length of a stem
and the UTF-8 width of a text are counted by code point.

Alternative: keep `Stem.Invalid` with three rules. Rejected: the pinned tests assert six rules
and their order.

### VAL-2. The size limit is inside the policy, and retention is a sum type

```scala
enum RollingPolicy:
  case Daily
  case Size(limit: FileByteLimit)
  case DailyAndSize(limit: FileByteLimit)

enum Retention:
  case KeepNewest(count: RetainedFileCount)
  case KeepAll
```

`RollingPolicy.default` is `DailyAndSize(FileByteLimit.default)` and `Retention.default` is
`KeepNewest(RetainedFileCount.default)`. `Daily` has no limit, so a daily file cannot roll at a
size by mistake. `enum Rolling`, `maxBytes` and `retained` go away.

`RollingPolicy` has two members for the JVM adapter, `dated` and `byteLimit`. They are
`private[lander]`. They go away when the adapter reads the plan.

Alternative: keep `retained: Option[Int]`. Rejected: `None` for "all files" and a count that
can be zero are two states that the type should not hold.

### NAM-1. A file set owns only names that it can make

```scala
final case class FileSet(
    stem: Stem,
    format: FileFormat = FileFormat.default,
    policy: RollingPolicy = RollingPolicy.default
):
  def markerName: String
  def parseName(text: String): Option[LogFileName]

final case class LogFileName private (epochDay: Option[Long], sequence: Int, value: String)
```

`LogFileName` has a private constructor. A caller gets a name from `parseName` or from a plan.
The names of one set sort by day and then by sequence number.

For the set `acme`, `Text`, `DailyAndSize`, `parseName("acme-20261027_001.log")` gives the day
20753 and the sequence number 1. `acme-old.log`, `acme-20261027.log.bak`, `acmex.log`,
`acme-20260231.log`, `acme-20261027_01.log`, `acme-20261027_0001.log` and `acme.log.lock` are
not owned. Each sequence number has one text form: `_001` to `_999`, then `_1000` up to
`_2147483647`.

The date arithmetic is in `UtcFormat` next to the timestamp formatter: `epochDay`,
`compactDate`, `daysInMonth` and `daysFromCivil`. They share one conversion from a day to a
civil date with `formatEpochSecond`. `epochDay` reads the epoch second of the `Instant`
through `toJava`, as the timestamp formatter does, and uses no `java.time` formatter.

Alternative: a regular expression, as `RollingWriter` has. Rejected: a regular expression does
not check the date or the text form of the number, so a second check must follow it.

### PLN-1. The plan is a method of an immutable state

```scala
enum FilePlan:
  case Append(name: LogFileName)
  case Open(name: LogFileName, existingSize: ByteCount)
  case Roll(name: LogFileName, existingSize: ByteCount)

final case class RollingState private (fileSet: FileSet, active: Option[LogFileName], size: ByteCount):
  def needsListing(now: Instant): Boolean
  def plan(now: Instant, recordBytes: ByteCount, listing: Seq[ListedFile])
      : Result[RollingError.SequenceExhausted, FilePlan]
  def opened(name: LogFileName, size: ByteCount): RollingState
  def wrote(bytes: ByteCount): RollingState
```

The adapter reads the clock, asks `needsListing`, lists the directory when the answer is true,
and asks for the plan. It does the action and then calls `opened` and `wrote`. A failed action
does not move the state, because the adapter holds the old value.

With `DailyAndSize` at 100 bytes, records of 60, 40 and 1 bytes on 2026-10-27 give
`Open(acme-20261027.log, 0)`, `Append(acme-20261027.log)` and `Roll(acme-20261027_001.log, 0)`.
A record on 2026-10-28 gives `Roll(acme-20261028.log, 0)`.

Time is `kyo.Instant`. The plan reads no clock.

Alternative: a mutable planner. Rejected: the state after a failed write would need a rule of
its own.

### PLN-2. A time outside 1970 to 9999 plans the nearest day (Scala addition)

Upstream takes a `LogTimestamp`, which holds only 1970-01-01 to 9999-12-31. `kyo.Instant` holds
a larger range. The plan clamps the UTC day to 0..2932896. A time before 1970-01-01 plans as
that day, and a time after 9999-12-31 plans as that day. So each planned name has a date of
eight digits and is a name that `parseName` owns.

Alternative: a new case of `RollingError`. Rejected: `plan` would return a wider error type
than `SequenceExhausted`, and each caller would match a case that only a broken clock gives.

Alternative: a second time type with the upstream range. Rejected: the record already holds an
`Instant`.

### PLN-3. The size of the active file stops at the largest number (Scala addition)

`wrote` adds two `ByteCount` values. A sum above the largest `Long` is the largest `Long`.
Upstream adds two `Int64` values with no check. A byte count below zero would break the rule of
the type, so the Scala sum does not wrap.

### RET-1. Retention is a selection, not a deletion

```scala
final case class ListedFile(name: String, size: ByteCount, regular: Boolean)

// in FileSet
def retention(retention: Retention, listing: Seq[ListedFile], active: LogFileName): Vector[LogFileName]
```

The result holds regular entries with an owned name, without the active file and with no name
two times, oldest first. `KeepNewest(n)` keeps the active file and the newest `n - 1` other
files.

With the files of 2026-10-24 to 2026-10-27 and the file of 2026-10-27 active, `KeepNewest(3)`
gives `acme-20261024.log`.

### SET-1. File settings hold a `FileSet` and a `Retention`

```scala
final case class FileSettings[P](
    name: SinkName,
    directory: P,
    files: FileSet,
    retention: Retention = Retention.default,
    properties: JsonProperties = JsonProperties.OrderedArray,
    context: Boolean = false,
    filter: Option[FilterRules] = None
):
  def stem: Stem
  def format: FileFormat
```

The constructor is public. `FileSettings(name, directory, FileSet(stem))` has the pinned
defaults.

The binder makes the typed values. It reads the keys in the same order: `stem`, `format`,
`json_properties`, `max_bytes`, `rolling`, `retain_files`. A `max_bytes` value of zero or less
fails for each policy, also for `daily`, as before. Each failure keeps its path and its text.
The binder maps the six stem rules to the three texts that it had:

| Stem rule | Binding failure text after `invalid log file stem: ` |
| --- | --- |
| `Empty`, `TooLong`, `NotLetterStart`, `InvalidCharacter` | `expected an ASCII letter and then at most 63 ASCII letters, ASCII digits, _ or -` |
| `NumericSuffix` | `the text must not end with _ or - and digits` |
| `ReservedDeviceName` | `the text is a reserved Windows device name` |

Upstream writes `RollingError::message` into the binding failure, and that text holds the
stem. The Scala binder never writes a configured value into a failure, so its texts stay.

The old parser checked the device name before the numeric suffix, and the pinned order is the
reverse. No text breaks both rules, so no input gets a different failure.

### WRT-1. `RollingWriter` reads the new values and keeps its rules

`RollingWriter` reads `settings.files.policy.dated`, `settings.files.policy.byteLimit` and
`settings.retention`. It has no other change. `PORTING.md` lists each place where its behavior
differs from the plan, with the line of the code. The next slice puts the writer on the plan.

Alternative: put the writer on the plan in this slice. Rejected: five of the differences change
which file a record goes to or which files retention deletes. Each one needs a decision and
tests with real files.

### EVD-1. Three suites and one feature

- `RollingParityTest` (`moon-lander-logging`, three targets): one group for each of R338 to
  R343. A leaf has the name of its pinned test and the suffix `(pinned test)`, `(pinned
  README)` or `(pinned source)`. A leaf for a Scala addition has `(Scala only)`.
- `RollingLaws` (`moon-lander-logging`, three targets): five laws. A stem parses when a model
  by regular expression says so. `ByteCount.ofText` equals the length of the UTF-8 bytes. A
  name made by a model is owned, and a name of another stem, format or scheme is not. The plans
  of generated runs with restarts and a clock that moves back equal the plans of a model
  directory. The retention selection equals a model that removes names from a pool.
- `TextEncodingTest` (`moon-lander-logging`, three targets): one leaf and one law for the date
  functions of `UtcFormat`. The law compares them with `java.time`.
- `rolling_plan.feature` (`acceptance`, JVM): the operator's view of the journey.

The upstream scenario names of `openspec/specs/logging-sinks/spec.md` are not used here. They
assert written files, and this change asserts the plan.

### EVD-2. Seeded faults

Each fault goes into the code one at a time, and at least one test must fail. The run seeded
70 faults, and each one failed a test:

- `Rolling.scala` (57): the order of stems and the order of names of two file sets by text
  only; the exact fit; the empty-file rule; the day comparison, two ways; the
  text form of a sequence number, five ways; a real date, four ways; retention that keeps one
  file too many or too few, deletes the active file, a non-regular entry or the newest file,
  gives a name two times or gives no order; the order of the stem rules; device names in one
  letter case; `COM0` and `LPT0`; the marker without the format; a restart that takes the
  oldest file, drops the existing size, appends to a non-regular entry or counts earlier days;
  a next name after the last sequence number; the listing rule; the largest stem; a stem that
  ends with `-` and digits; the three smart constructors; the UTF-8 width of U+00E9 and of
  U+1F600; no clamp of the day; no saturation of the size; a dated name for `Size`; a limit for
  `Daily`; the extension; the name order; the four defaults; the size of a file of the new day;
  a size roll to the same name; a first open as a roll; `opened` that adds the old size; a
  message without quotation marks; the first name with `_001`; a stem that is a prefix; text
  after the extension.
- `TextEncoding.scala` (4): century leap years; the day of a date off by one; the day of a
  time before 1970; the day before the month in the date digits.
- `Settings.scala` (6): `size` bound as `DailyAndSize`; `all` bound as the default retention;
  `max_bytes` not read; the texts of two stem rules swapped; the stem written into the failure;
  `KeepAll` as the default of the settings.
- `JvmLogging.scala` (3): the JVM writer keeps one file too many; it dates the names of a
  size-only set; it has no size limit.

### STA-1. The capability stays `partial`

This slice is the pure part of `logging-sinks`. The pinned requirements about written files,
ownership markers, the console sink and the file sinks of each target are open. The JVM writer
does not read the plan yet.

## Risks / Trade-offs

- The plan and `RollingWriter` are two copies of the rules until the next slice → `PORTING.md`
  lists each difference with the line of the code, and the guide says which one writes files.
- A model in a law could have the same fault as the code → each model is written in a
  different way: a regular expression for the stem, a walk over years and months for the
  dates, and a map of file sizes for the directory. The 70 seeded faults check that the tests
  fail.
- `Stem.parse` and `FileSettings` change their public shape → the migration plan names each
  member that moved.
- A lone surrogate in a text counts three bytes in `ByteCount.ofText`, as upstream
  `utf8_length` counts it. No test asserts this, and no claim is made.

## Migration Plan

A caller that reads `FileSettings.rolling`, `maxBytes` or `retained` reads
`FileSettings.files.policy` and `FileSettings.retention`. A caller of `Stem.parse` matches
`RollingError.InvalidStem` and reads its `rule`. No configuration file changes.

## Open Questions

- Which behavior the JVM writer takes where it differs from the plan. The recommendation is
  the plan in each case, because it is the pinned behavior. The owner decides in the next
  slice.
- Whether a time outside 1970 to 9999 should fail in the adapter, as `RollingWriter` does
  today, or use the nearest day, as the plan does (PLN-2).
