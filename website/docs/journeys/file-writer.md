# Write rolled log files

An operator keeps rolling log files in one directory. One writer owns a file
set. It starts a new file at a new UTC day or at a size limit, deletes old
files of the set, and reports each failure with the operation and the file.
This is journey J1.18. The writer is one source for the JVM, Scala.js and
Scala Native. It reaches the file system through a small port, and the JVM
has an adapter for that port.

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

## One writer for a file set

The first record takes the ownership of the file set. A second writer of the
same set fails each write, and changes no file:

```text
logging: acquire ownership failed for files /var/log/acme/audit.log.lock (/var/log/acme/audit.log.lock): another writer has the lock
```

On the JVM the ownership is a lock of the operating system on the marker
file, so it ends with the process. The marker file stays in the directory
after a close. A marker that a crash left does not stop the next writer.

Two file sets with different stems or formats in one directory have their
own markers.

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

`FileIoContract` in `moon-lander-logging-tck` is a test suite for an adapter
whose ownership is a lock of the operating system. Extend it, give the
adapter and a second way to read and fill a directory, and run it:

```scala
import java.nio.file.Path
import moonrockz.lander.JvmLogging
import moonrockz.lander.logging.FileIo
import moonrockz.lander.logging.tck.FileIoContract

abstract class MyFileIoTest extends FileIoContract[Path]:
  def fileIo: FileIo[Path] = JvmLogging.fileIo()
```

`JvmFileIoTest` in `moon-lander` is the complete example.

The JVM adapter refuses a log directory that is a symbolic link, follows no
link, and checks at each step and each write that the directory is still
the directory that it made. One adapter value serves one writer: it refuses
a second log directory, and a second ownership while it has one.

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
`JvmFileIoTest` runs `FileIoContract`, which has three tests adapted from
the upstream ownership tests, on the JVM adapter, and six scenarios in
`file_writer.feature` run on the
JVM with real directories.

One rule is a Scala addition: a JSON Lines file with a broken last line is
not continued. The writer reads the end of a file only for that rule, so it
reads no text file.

`logging-sinks` stays `partial` in `openspec/port.yaml`. Scala.js and Scala
Native have the writer and no adapter for a real file system. The session
report has no typed failure yet, and the console sink and the text formats
are open.
