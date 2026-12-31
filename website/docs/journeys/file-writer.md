# Write rolled log files

An operator keeps rolling log files in one directory. One writer owns a file
set. It starts a new file at a new UTC day or at a size limit, deletes old
files of the set, and reports each failure with the operation and the file.
This is journey J1.18. The writer is one source for the JVM, Scala.js and
Scala Native. It reaches the file system through a small port. The JVM has an
adapter for that port, and since J1.19 Node.js and Scala Native have one
each.

The writer has a test for each of the 17 tests of the file writer of
Moon-Lander for MoonBit.
[Parity with Moon-Lander](#parity-with-moon-lander) says what the evidence
covers and what stays open.

[Plan the next log file](rolling-plan.md) covers the file names, the rule
for a new file and the rule for the files that retention deletes.
[Configure logging settings](log-settings.md) covers the keys of a log file
in configuration.

## Write to a file set on the JVM

`JvmLogging.file` gives the destination of a file set for a session:

```scala
import java.nio.file.Path
import kyo.{Async, Scope, <}
import moonrockz.lander.JvmLogging
import moonrockz.lander.logging.*

def audit(directory: Path, name: SinkName, stem: Stem): Delivery < (Async & Scope) =
  val settings = FileSettings(SinkName.file(name), directory, FileSet(stem))
  for
    session <- Session.open(Vector(JvmLogging.file(settings)))
    _ <- session.logger.info("started")
    delivery <- session.close
  yield delivery
```

With the stem `audit` and the defaults, the first event on 2026-10-27
creates the directory, the marker `audit.log.lock` and the file
`audit-20261027.log`. A session that takes no event for the file set creates
nothing.

## Write to a file set on Node.js or Scala Native

On Scala.js and Scala Native, `FileOutput.destination` gives the destination
of a file set on the adapter of the target. A log directory is a
`LogDirectory`, an absolute path with `/` separators.
`LogDirectory.resolve(base, text)` reads one from a configured text, and
`LoggingSettings.bind` gives one for each configured file.

On Scala.js under Node.js:

```scala
import kyo.{Async, Scope, <}
import moonrockz.lander.logging.*

def audit(directory: LogDirectory, name: SinkName, stem: Stem): Delivery < (Async & Scope) =
  val settings = FileSettings(SinkName.file(name), directory, FileSet(stem))
  for
    session <- Session.open(Vector(FileOutput.destination(settings, NodeFiles.fileIo())))
    _ <- session.logger.info("started")
    delivery <- session.close
  yield delivery
```

On Scala Native the only change is the adapter, `NativeFiles.fileIo()`:

```scala
import kyo.{Async, Scope, <}
import moonrockz.lander.logging.*

def audit(directory: LogDirectory, name: SinkName, stem: Stem): Delivery < (Async & Scope) =
  val settings = FileSettings(SinkName.file(name), directory, FileSet(stem))
  for
    session <- Session.open(Vector(FileOutput.destination(settings, NativeFiles.fileIo())))
    _ <- session.logger.info("started")
    delivery <- session.close
  yield delivery
```

Call `fileIo()` one time for each file set. One adapter value serves one
writer.

The two adapters differ in one rule, the ownership of a file set. The next
section has it.

`NodeFiles` finds the module `fs` of Node.js at its first step. In a runtime
with no such module, for example a browser, the program still links and
loads. Each write then fails with this text:

```text
logging: create directory failed for files /logs/audit.log.lock (/logs): the Node.js file system is not available: this runtime has no process.getBuiltinModule and no require
```

`NativeFiles` works on Linux, macOS and Windows. No BSD test has run. On
Windows the log directory can be on a drive, such as `C:/logs/acme`, or on a
network share, such as `//server/logs/acme`, and its path can have more than
260 characters.

## One writer for a file set

The first record takes the ownership of the file set. A second writer of the
same set fails each write, and changes no file:

```text
logging: acquire ownership failed for files /var/log/acme/audit.log.lock (/var/log/acme/audit.log.lock): another writer has the lock
```

On the JVM and on Scala Native the ownership is a lock of the operating
system on the marker file, so it ends with the process. The marker file
stays in the directory after a close. A marker that a crash left does not
stop the next writer. Never delete a lock-rule marker while a writer
runs: its lock stays on the unlinked inode, and a second writer can lock a
new marker at the same path. The Native adapter does not detect that.

On Windows a JVM writer and a Scala Native writer refuse each other, because
they lock the same bytes of the marker. On Linux and macOS they take locks of
two kinds, so do not give them the same file set there.

On Node.js the marker file is the ownership. The adapter creates it only
when no entry has its name. Close deletes only a marker with the same
device and nonzero inode as the exclusive create. A missing or foreign
marker is left alone. The check and the deletion are separate calls.
Keep other processes from replacing the marker during release. On a volume that reports inode 0, close leaves the
marker because ownership cannot be proved. Node.js has no lock
of the operating system for a file, so a marker that a crash left stops the
next writer. Delete the marker after a crash, when no other process writes
the file set. A second writer on Node.js has the error of the create:

```text
logging: acquire ownership failed for files /var/log/acme/audit.log.lock (/var/log/acme/audit.log.lock): Error: EEXIST: file already exists, open '/var/log/acme/audit.log.lock'
```

Two file sets with different stems or formats in one directory have their
own markers.

If you use `FileOutput` directly and release fails, retry `close`. A marker
close can release a lock even when it reports an error. Until close succeeds,
each write returns the release fault. The next write after a successful close
acquires ownership again and reads the current files.

## Rolls and restarts

The writer follows the [rolling plan](rolling-plan.md) for each record:

- It reads the clock one time for a record. The file comes from the time of
  the write. The text of the record keeps the time that the session
  captured.
- To plan, it lists the directory only for its first record and at a new
  UTC day. A retention that keeps the newest files also lists it after each
  open.
- After a restart it continues the newest file of the period while the
  record fits. It never truncates a file.
- A directory or a link with an owned name is counted, and the writer opens
  the next name. It writes to regular files only.
- A record is never split. An empty file takes a record that is larger than
  the limit.
- A JSON Lines file whose last line has no line feed is not continued. The
  writer leaves it as it is and opens the next name, for example
  `audit_001.jsonl` after `audit.jsonl`. A text file takes the record after
  the line with no end.

## Retention

After each open that succeeded, the writer deletes the files that
`FileSet.retention` selects, and then writes the record. This includes the
first open after a restart.

- `KeepNewest(n)` keeps the open file and the newest `n - 1` other owned
  files.
- A file that the set does not own, a directory and a link stay.
- When an open fails, the writer deletes nothing.
- When a deletion fails, the record is still written. The session records a
  retention failure, and the destination stays healthy.

## Read a failure

`FileOutput` is the writer. A caller with no session can use it directly:

```scala
import java.nio.file.Path
import kyo.{Async, <}
import moonrockz.lander.JvmLogging
import moonrockz.lander.logging.*

def twoRecords(settings: FileSettings[Path]): Vector[String] < Async =
  val output = FileOutput(settings, JvmLogging.fileIo())
  for
    first <- output.write("one\n")
    second <- output.write("two\n")
    closed <- output.close
  yield
    val faults = first.fault.toVector ++ second.fault.toVector ++ closed
    faults.map(_.message(output.target))
```

`write` takes one rendered record with its line feed. Its result has the
fault that stopped the write, if any, and the retention faults of this
write, which do not stop the writer. `close` closes the open file, releases
the ownership and gives each fault.

A `FileFault` has an operation, a subject and a detail:

| Operation | Text | Subject |
| --- | --- | --- |
| `CreateDirectory` | `create directory` | The directory |
| `AcquireOwnership` | `acquire ownership` | The path of the marker |
| `ListDirectory` | `list directory` | The directory |
| `PlanFile` | `plan file` | None |
| `OpenFile` | `open file` | The file name |
| `Write` | `write` | None |
| `CloseFile` | `close file` | None |
| `ReleaseOwnership` | `release ownership` | The path of the marker |
| `DeleteOldFile` | `delete old file` | The file name |

`message(target)` gives a text for people:

```text
logging: open file failed for files /var/log/acme/audit.log.lock (audit_001.log): not a regular log file
```

The writer changes its state only after a step succeeded. A failed open
keeps the earlier file name, and a failed write does not count its bytes. A
part of a record is not written a second time.

In a session, a fault that stops a write is a failed write of the
destination, and the destination stops. The faults of the close are a failed
close. A retention fault is a failed maintenance step, and the destination
stays healthy. `Delivery.failures` has the `SinkFailure` with
`Operation.Write`, `Operation.Close` or `Operation.Retention`. The message
of the `FileFaultException` that the destination raises has the text of each
fault. When a write fails after its retention gave a fault, the session
records one failed write, and that message has the two texts.

## A different file system

`FileIo[P]` is the port. `P` is the type of a log directory, `Path` on the
JVM:

```scala
trait FileIo[P]:
  def path(directory: P): String
  def path(directory: P, entry: String): String
  def makeDirectory(directory: P): Result[String, Unit] < Async
  def takeOwnership(directory: P, markerName: String): Result[String, Ownership] < Async
  def removeFile(directory: P, name: LogFileName): Result[String, Unit] < Async
  def openAppend(directory: P, name: LogFileName): Result[String, OpenedFile] < Async
  def listDirectory(directory: P): Result[String, Seq[ListedFile]] < Async
```

A step gives its error text for a failure and raises nothing.
`FileOutput.destination(settings, io)` gives the session destination of a
writer on an adapter.

`FileIo[P]` has three adapters:

| Target | Adapter | `P` | Ownership |
| --- | --- | --- | --- |
| JVM | `JvmLogging.fileIo()` in `moon-lander` | `Path` | A lock on the marker file |
| Scala.js on Node.js | `NodeFiles.fileIo()` in `moon-lander-logging` | `LogDirectory` | The marker file |
| Scala Native | `NativeFiles.fileIo()` in `moon-lander-logging` | `LogDirectory` | A lock on the marker file |

`moon-lander-logging-tck` has two test suites for an adapter. Extend one,
give the adapter, its ownership rule and a second way to read and fill a
directory, and run it:

```scala
import java.nio.file.Path
import moonrockz.lander.JvmLogging
import moonrockz.lander.logging.FileIo
import moonrockz.lander.logging.tck.{FileDeliveryContract, FileIoContract, OwnershipRule}

abstract class MyFileIoTest extends FileIoContract[Path]:
  def fileIo: FileIo[Path] = JvmLogging.fileIo()
  def ownership: OwnershipRule = OwnershipRule.Lock

abstract class MyFileDeliveryTest extends FileDeliveryContract[Path]:
  def fileIo: FileIo[Path] = JvmLogging.fileIo()
  def ownership: OwnershipRule = OwnershipRule.Lock
```

- `FileIoContract` has 9 tests of the port and the writer. With
  `OwnershipRule.Lock` the marker stays after a close, and a marker with no
  owner does not stop the next writer. With `OwnershipRule.Marker` the marker
  is gone after a close, and a marker that exists stops the next writer.
- `FileDeliveryContract` has 18 tests that write through a session on a real
  directory with a controlled clock. They cover rolls by day and by size, a
  clock that moves back, a restart, a second session on the same file set,
  retention, a roll that cannot open, and named JSON records across rolls.

`JvmRealFiles` in `moon-lander`, and `NodeRealFiles` and `NativeRealFiles` in
the tests of `moon-lander-logging-tck`, are the complete examples.

Each adapter refuses a log directory that is a symbolic link, opens and
removes only a regular file, and never truncates. It checks at each step and
each write that the path still leads to the directory that it made. One
adapter value serves one writer, so it refuses a second log directory, and a
second ownership while it has one.

No adapter follows a link for a log file, with one limit. Node.js on Windows
has no `O_NOFOLLOW` flag. There the adapter reads the kind of the entry just
before the open, and a link that takes the name between the two steps is
followed. This limit also applies to the reopen that reads the last byte.
A reopened tail must also match the output descriptor by device and nonzero
inode. A mismatch or unusable identity fails with `logging file changed`.
Append and tail read use `O_NONBLOCK` where available, so a substituted
FIFO cannot wait for another process. A closed appender refuses writes and
tail reads, and a second close takes no operating system call.

## Parity with Moon-Lander

The pinned test file
[`runtime/files_wbtest.mbt`](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/pkgs/logging-hosting-async/runtime/files_wbtest.mbt)
has 17 tests. `FileWriterParityTest` has one test for each, with the name of
the upstream test, its fixture values and its expected values, on an
in-memory file system with failures on request. Two expected values differ.
The context block of a text line has no braces, and a retention fault is one
of the failures of the delivery, where upstream reports it apart from a
failed delivery. The text formats and the session report are later work. The
suite is a portable source for
the JVM, Scala.js and Scala Native. `FileWriterLaws` compares generated runs
with rolls, restarts and a clock that moves back with a model directory.
`FileIoContract` has three tests adapted from the upstream ownership tests.
The JVM adapter, the Node.js adapter and the Scala Native adapter each pass
it and `FileDeliveryContract` in a real directory. Six scenarios in
`file_writer.feature` run on the JVM with real directories.

One rule is a Scala addition: a JSON Lines file with a broken last line is
not continued. The writer reads the end of a file only for that rule, so it
reads no text file.

`logging-sinks` stays `partial` in `openspec/port.yaml`. The session report
has no typed failure yet, and the console sink and the text formats are
open. The J1.19 record names each tested system. A second JVM checks the marker lock
after a failed release. No test starts competing Node.js or Native writers
in different processes.
