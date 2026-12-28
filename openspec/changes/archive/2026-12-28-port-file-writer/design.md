# Design

## Context

The pinned `FileOutput` of `pkgs/logging-hosting-async/runtime/destinations.mbt` writes the
files of one file set. It takes the ownership of the set, follows `RollingState::plan`, runs
`FileSet::retention` after each open, and gives a `SinkFailure` with a `SinkOperation` for
each failed step. It reaches the file system through the struct `FileIo`, which each target
fills. Its tests are the 17 tests of `runtime/files_wbtest.mbt`, on the in-memory `FakeFs`.

The Scala port has `RollingWriter`, a private class of `JvmLogging.scala` in the JVM-only
module `moon-lander`. See [proposal.md](proposal.md) for the motivation.

| Topic | Pinned upstream | Scala before this change |
| --- | --- | --- |
| Writer | `FileOutput`, one source for each target | `RollingWriter`, JVM only |
| File system | The port `FileIo` | `java.nio` calls in the writer |
| Rolling rules | `RollingState::plan` | A copy in the writer, with eight differences |
| Retention | `FileSet::retention` after each open | A copy in the writer |
| A failed step | `SinkFailure(operation, subject, detail)` | An exception of `java.io` |
| Tests with a failed open, write or close | 17 tests on `FakeFs` | None |
| Targets | Each target | JVM |

## Goals / Non-Goals

**Goals:**

- Each of the 17 pinned tests has a Scala test with the pinned name, the pinned fixture values
  and the pinned expected values. Two expected values differ, because the text format and the
  session report are other slices: the context block of a text line has no braces, and a
  retention fault is one of the failures of the delivery. `PORTING.md` lists the two.
- The writer and its port are one portable source. They run on JVM, Scala.js and Scala Native
  with the same leaf count.
- The JVM file destination is the portable writer over an adapter that keeps each check of
  `RollingWriter`.
- Seven of the eight differences of the J1.17 record are removed. In the eighth, the Scala
  rule is kept and listed.

**Non-Goals:**

- No file system adapter for Scala.js or Scala Native.
- No change to `SinkFailure`, `Operation`, `Delivery`, `LogClose` or a different type of
  `Session.scala`.
- No change to the console sink or the text formats.

## Decisions

The worked example is the file set of the pinned tests: the directory `/logs`, the stem
`acme`, the format `Text` and the default policy. The fixture time is
2026-10-27T14:23:07.024Z, the epoch millisecond 1793110987024. The text line of an
information event `first` at that time is `2026-10-27T14:23:07.024Z [INF] first`.

### PRT-1. The port gives a result for each step and raises nothing

```scala
trait FileIo[P]:
  def path(directory: P): String
  def path(directory: P, entry: String): String
  def makeDirectory(directory: P): Result[String, Unit] < Async
  def takeOwnership(directory: P, markerName: String): Result[String, Ownership] < Async
  def removeFile(directory: P, name: LogFileName): Result[String, Unit] < Async
  def openAppend(directory: P, name: LogFileName): Result[String, OpenedFile] < Async
  def listDirectory(directory: P): Result[String, Seq[ListedFile]] < Async

trait Ownership:
  def release: Result[String, Unit] < Async

trait OpenFile:
  def write(text: String): Result[String, Unit] < Async
  def wholeLines: Result[String, Boolean] < Async
  def close: Result[String, Unit] < Async

final case class OpenedFile(file: OpenFile, size: ByteCount)
```

The five steps are the five functions of the pinned `FileIo`. The failure of a step is its
error text, as in the pinned port, where a step gives `String?` or `Result[A, String]`. `removeFile` and
`openAppend` take a `LogFileName`, so an adapter cannot be asked for a name that the file set
does not own.

Two parts are not in the pinned port:

- `path(directory)` and `path(directory, entry)`. `FileSettings[P]` holds a directory of the
  type `P`, and the writer needs its text for the subject of a fault and for the target. The
  pinned port takes a `String` path.
- `OpenFile.wholeLines`. It is true when the file is empty or its last byte is a line feed.
  The writer needs it for WRT-3, and asks it only for a JSON Lines file that held bytes at
  its open. So an adapter reads no text file, and a text log that the process can append to
  and cannot read still takes records. The pinned open file has `write` and `close`.

Each step has the effect `Async`, which the session writer already has. A narrower effect
for a step gives no caller a benefit, because the writer calls each step from `write` or
`close`.

Rejected:

- A step that fails with `Abort[String]`. A caller that forgets to handle the failure gets a
  compile error only when the effect is in the type of each caller. A `Result` in the value
  keeps the port a plain record of functions, as upstream.
- A port over a `String` path. `FileSettings[P]` exists so that the JVM holds a `Path`. A text
  path would let a writer open a path that the binder did not check.

### FLT-1. A fault is a value, and the session sees a failed step

```scala
enum SinkOperation(val text: String):
  case CreateDirectory, AcquireOwnership, ListDirectory, PlanFile, OpenFile, Write, CloseFile,
    ReleaseOwnership, DeleteOldFile, Drain

final case class FileFault(operation: SinkOperation, subject: Option[String], detail: String):
  def message(target: String): String

final class FileFaultException private[logging] (val target: String, val faults: Vector[FileFault])
    extends Exception
```

`SinkOperation` has the ten pinned cases and their pinned texts. `FileFault.message` gives the
pinned text of `SinkFailure::message`:
`logging: write failed for files /logs/acme.log.lock (acme-20261027.log): disk full`. The
target of a writer is the word `files` and the path of its marker, as upstream.

The session of this module knows a failed write, a failed close and a failed maintenance
step, and records `Operation.Write`, `Operation.Close` or `Operation.Retention`. This change
does not touch those types. `FileOutput.destination` maps the faults:

| Fault | Step of the destination | The session records |
| --- | --- | --- |
| A fault that stops a write | `write` raises `FileFaultException` | `Operation.Write`, and the destination stops |
| A retention fault of a write that succeeded | `maintain` raises `FileFaultException` | `Operation.Retention`, and the destination stays healthy |
| Each fault of the close | `close` raises `FileFaultException` | `Operation.Close` |

The message of the exception has the message of each fault on its own line, so the text is
not lost before the session report has a typed failure.

The session stops a destination after a failed write and calls no maintenance step. So a
write that stops after its retention gave a warning raises one exception with the retention
faults first and the stopping fault last. The session records one `Operation.Write`, where
the pinned report has the write failure and the retention failure. `FileOutput.write` gives
the warning to a direct caller in each case.

Rejected:

- Change `SinkFailure` to the pinned shape now. The session report, the host and the TCK
  read it. That is a slice of its own.
- A callback for warnings, as the pinned `warn` parameter. A returned value
  (`FileOutput.Written`) needs no mutable test double and has the order of the faults.

### WRT-1. The writer is the pinned writer, step for step

```scala
final class FileOutput[P] private (settings: FileSettings[P], io: FileIo[P]):
  val target: String
  def write(text: String): FileOutput.Written < Async
  def close: Vector[FileFault] < Async
  def destination: Destination

object FileOutput:
  final case class Written(warnings: Vector[FileFault], fault: Option[FileFault])
  def apply[P](settings: FileSettings[P], io: FileIo[P]): FileOutput[P]
  def destination[P](settings: FileSettings[P], io: FileIo[P]): Destination
```

`write` does the pinned steps in the pinned order:

1. **Acquire**, one time: `makeDirectory`, then `takeOwnership`. A failure is
   `CreateDirectory` with the directory, or `AcquireOwnership` with the marker path. The next
   record tries again.
2. Count the UTF-8 bytes of the record with `ByteCount.ofText`, and read `kyo.Clock` one time.
3. List the directory only when `RollingState.needsListing(now)` is true. A failure is
   `ListDirectory` with the directory.
4. `RollingState.plan(now, bytes, listing)`. A failure is `PlanFile` with the message of the
   `RollingError`.
5. Follow the plan. `Append` does nothing. `Open` opens the name. `Roll` closes the open file
   and then opens the name. A failed close is `CloseFile`, a failed open is `OpenFile` with
   the name.
6. After an open that succeeded, **retain**: with `KeepNewest`, list the directory and remove
   each name of `FileSet.retention`. A failed listing is a `ListDirectory` warning and a
   failed removal is a `DeleteOldFile` warning with the name.
7. Append the record. A failure is `Write`. With no open file the fault is `Write` with the
   detail `no file is open`.

`close` closes the open file and then releases the ownership, and gives each fault. A failed
release is `ReleaseOwnership` with the marker path, and the writer still owns the set.

The state is one immutable value of the rolling state, the ownership and the open file. The
writer changes it only after a step succeeded:

| Step | State after success | State after failure |
| --- | --- | --- |
| `takeOwnership` | Holds the ownership | No change |
| `openAppend` | Holds the file, and `RollingState.opened(name, size)` | No change |
| `write` of a file | `RollingState.wrote(bytes)` | No change |
| `close` of a file | Holds no file | Holds no file |
| `release` | Holds no ownership | No change |

The close of a file is the one step that changes the state before it runs, as upstream: a
file that failed to close is not closed a second time.

The file of a record comes from the writer clock at the write. The record keeps the time
that the session captured for its text. Upstream does the same.

Rejected:

- Kyo `AtomicRef` for the state. Only the session writer calls `write` and `close`, so there
  is no race. A reference of the platform library is the form of the other session code.
- Read the clock in the plan and in the retention. One read for a record is the rule of
  `needsListing`, and two reads can fall on two days.

### WRT-2. The eight differences of J1.17 follow the plan

| Case | Behavior after this change | Test |
| --- | --- | --- |
| A restart when the directory holds a file of a later day | The writer counts only the files of the day of the record | R346 "A restart counts only the files of the day of the record" |
| A new day with an open file, when files of the new day exist | The writer lists the directory and continues the newest file of the new day | R346 "a new day continues a file of that day from an earlier run", and the law |
| An owned name that is a directory or a link | The entry is counted, and the next name opens | R346 "A directory or a link with an owned name is counted, and the next name opens", and `FileIoContract` |
| Retention when the active file is not among the newest files | The active file and the newest `n - 1` other files stay | R347 "Retention keeps the active file and the newest n - 1 other files" |
| The largest sequence number | A `PlanFile` fault with the message of `SequenceExhausted` | R346 "No next file name is a plan file fault" |
| A time outside 1970 to 9999 | The file of the nearest day | R346 "A time outside 1970 to 9999 writes the file of the nearest day" |
| A JSON Lines file whose last line has no line feed | Stays a Scala rule. See WRT-3. | R346, four leaves |
| Retention after an open | After each open that succeeded, also the first open after a restart, and before the write. Never after a failed open. | R347 "Retention runs after each open and before the write, also at a restart" |

The last row is the pinned behavior: the pinned `open` calls `retain` after each open. The
pinned documentation of `FilePlan` names only `Roll`.

### WRT-3. A broken JSON Lines file is not continued

When `openAppend` gives a JSON Lines file that is not empty and does not end with a line
feed, the writer closes it, takes `FileSet.after(name)` and opens that name. It repeats this
for the next file. A record after a broken line would be a part of that line, and a reader
would lose two records. A failed close is `CloseFile`. No next name is `PlanFile`.

```scala
final case class FileSet(...):
  def after(name: LogFileName): Result[RollingError.SequenceExhausted, LogFileName]
```

The rule holds at each open of an existing file: the first open after a restart, and the
first open of a new day. `RollingWriter` had the rule at its first open and at the first
file of a new day, and not at a later name. A text file keeps the pinned rule: the record
goes after the line with no end.

When the end of the file cannot be read, the writer closes the file and gives an `OpenFile`
fault with the name and the error text. It does not know whether the last line is whole.

Upstream has no such rule, and no pinned test opens a file with a broken last line. So this
is a Scala addition (rule 4 of `PORTING.md`), not a difference.

Rejected:

- Drop the rule. `FileDeliveryTest` "preserve a truncated tail and resume on a clean JSON
  line" asserts it, and a crash in the middle of a write is the case that a restart is for.
- Put the rule in `RollingState.plan`. The plan has no input for the content of a file, and
  the 37 pinned tests of the plan would need a new argument.

### JVM-1. The JVM adapter keeps each check of `RollingWriter`

`JvmLogging.fileIo()` gives a `FileIo[Path]`. One value serves one writer, because it keeps
what it learned about the directory. The value refuses a second log directory with
`this adapter serves another log directory`, and a second ownership while it has one with
`this adapter serves one writer`.

| Check | Where |
| --- | --- |
| A log directory that is a symbolic link is refused | `makeDirectory` |
| The real path and the file key of the directory are kept, and each later step and each write checks them | `verified` |
| Files are opened and deleted through a handle of the directory where the platform has `SecureDirectoryStream` | `takeOwnership`, `openAppend`, `removeFile` |
| No step follows a link | `NOFOLLOW_LINKS` in each open and each attribute read |
| A name that is a directory or a link is not opened and not removed | `openAppend`, `removeFile` |
| One writer for a marker in this process | `Markers`, a list of the held markers |
| One writer for a marker on this machine | A lock of the operating system on the marker file |
| The marker file stays after the release | `Ownership.release` closes the channel and deletes nothing |

The text of a failure is the reason of a refusal, for example `another writer has the lock`
and `not a regular log file`, or the class name and the message of the exception. A write
that stopped after some bytes ends its text with `(after N bytes)`, as the pinned Node.js
adapter.

The adapter writes UTF-8. Half of a surrogate pair is written as U+FFFD, which has three
bytes, so the file grows by the number of bytes that `ByteCount.ofText` counts.

`Markers` now treats a held marker whose file was deleted as not equal to a different marker.
Before, the comparison raised, and each later writer of a different file set in the process
failed.

`JvmLogging.file(settings)` and `JvmLogging.outputs` keep their signatures.
`JvmLogging.fileWithRetention(settings, delete)` stays private to `moonrockz.lander` and
gives the adapter a deletion for a test.

### TCK-1. A contract for an adapter with a lock of the operating system

```scala
abstract class FileIoContract[P] extends Test[Async]:
  def fileIo: FileIo[P]
  def emptyDirectory: P < (Async & Scope)
  def child(parent: P, name: String): P
  def names(directory: P): Option[Vector[String]] < Async
  def read(directory: P, name: String): Option[String] < Async
  def putFile(directory: P, name: String, text: String): Unit < Async
  def putDirectory(directory: P, name: String): Unit < Async
```

The contract writes only through `FileOutput` and `FileIo`. It reads the directory through
the five other functions, so it does not trust the adapter about what the adapter wrote. It
has no `java.nio` call. It never reads the marker file, because an operating system can
refuse to read a locked file.

Its nine leaves: the error text of each failed step, the size and the line state of an open,
three leaves adapted from the pinned tests of `runtime/ownership_wbtest.mbt`, the rolls and a restart, a directory
with an owned name, the retention, and a failed open.

The contract is for an adapter where the marker stays and the lock is the ownership, as the
pinned native adapter. The pinned Node.js adapter has a second rule: the marker file is the
ownership. That adapter needs a second form of two leaves, in the slice that adds it.

`moon-lander` runs the contract in `JvmFileIoTest`, with eight more leaves for the rules that
only the JVM adapter has.

Rejected:

- Only "a way to make an empty directory" as the input of the contract. The contract must
  read a file, make a file of a name that the set does not own, and make a directory with an
  owned name. The port has no step for these.

### EVD-1. One leaf for each pinned test, on an in-memory file system

`MemoryFiles` in the tests of `moon-lander-logging` is the pinned `FakeFs`: entries by path,
with a kind of regular file, directory or link, and failures on request for the directory
creation, an open by name, a removal by name, a listing by its number, a close by name and a
write budget in characters. As `FakeFs`, the marker is the ownership: `takeOwnership` fails
with `EEXIST: file already exists` when the marker exists, and the release removes it. It
records each step that the writer calls.

`FileWriterParityTest` has one group for each of R344 to R349. A leaf marked `(pinned test)`
has the name, the fixture values and the expected values of one of the 17 pinned tests, with
the two exceptions that the goals name. A
leaf marked `(pinned source)` asserts a rule read in the pinned `destinations.mbt`. A leaf
marked `(Scala only)` asserts a rule that the port adds.

A pinned test reads the `SessionReport`. The Scala leaf reads the same facts from two
places: the delivery counts of the session, and the `FileFaultException` values that a
wrapper around the destination notes. Where a pinned test needs each event accepted before
the first write, the wrapper holds the writes until the test opens a gate.

`FileWriterLaws` has one law. A generated run has up to 24 records, moves of the clock by -3
to 2 days and restarts of the writer, under five policies and four retentions, in a directory
with seven entries that the set does not own. A model directory, written apart from the
writer, gives the expected files. The model knows no plan, no listing and no step of the
port.

`file_writer.feature` has six scenarios on the JVM adapter with real temporary directories.

### EVD-2. Seeded faults

Each fault is one change of `FileWriter.scala` or `JvmLogging.scala`. A script applies one
fault, runs the smallest sbt target, and restores the file in a `finally`. The run is
`loggingJVM/testOnly` of `FileWriterParityTest` and `FileWriterLaws` for a fault of the
writer, and `lander/testOnly` of `JvmFileIoTest`, `FileDeliveryTest` and `ObjectJsonFilesTest`
for a fault of the adapter. `PORTING.md` has the table of the faults and the first test that
each one fails.

## Risks / Trade-offs

- **A behavior change on the JVM.** A directory that held files written by `RollingWriter`
  is read by the plan after an upgrade. The names have the same form, so no file is lost.
  Retention keeps `n` files where it kept `n + 1` in one case.
- **One failure for two faults.** FLT-1 says when the session records one failed write for a
  retention fault and a stopping fault. The text of each is in the exception.
- **Old files are deleted before the write.** `RollingWriter` deleted old files only after
  the write to the new file was complete. The writer deletes them after the open, as
  upstream. A write that fails after its roll leaves the old files deleted.
- **A roll closes the open file first.** `RollingWriter` opened the next file before it
  closed the earlier one. After a failed open at a roll the writer has no open file. The
  session stops the destination then.
- **The lock across two processes has no test.** `Markers` refuses a second writer of the
  process before the lock of the operating system is asked. No test starts a second process
  for the same file set. `RollingWriter` had the same gap.
- **A directory that is replaced during a write.** The check of the real path is asserted
  only where a directory with open files can be moved, which is not Windows.

## Migration Plan

No data migration. A caller of `JvmLogging.file` changes nothing.

## Open Questions

- The typed failure in the session report (`SinkFailure` with a `SinkOperation`), and the
  maintenance step for the warning of a write that failed.
- A file system adapter for Scala.js on Node.js and for Scala Native.
