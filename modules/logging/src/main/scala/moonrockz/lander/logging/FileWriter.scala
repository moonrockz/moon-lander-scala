package moonrockz.lander.logging

import java.util.concurrent.atomic.AtomicReference
import kyo.{Abort, Async, Clock, Kyo, Result, Sync, <}
import scala.util.control.NoStackTrace

/** The operation of a destination that failed. */
enum SinkOperation(val text: String):
  /** Create the log directory. */
  case CreateDirectory extends SinkOperation("create directory")

  /** Take the ownership of a file set. */
  case AcquireOwnership extends SinkOperation("acquire ownership")

  /** List the log directory. */
  case ListDirectory extends SinkOperation("list directory")

  /** Plan the next file of a file set. */
  case PlanFile extends SinkOperation("plan file")

  /** Open a log file. */
  case OpenFile extends SinkOperation("open file")

  /** Write a record. */
  case Write extends SinkOperation("write")

  /** Close a log file. */
  case CloseFile extends SinkOperation("close file")

  /** Release the ownership of a file set after a normal close. */
  case ReleaseOwnership extends SinkOperation("release ownership")

  /** Delete an old file of the file set. */
  case DeleteOldFile extends SinkOperation("delete old file")

  /** Wait for the accepted records in a final drain. */
  case Drain extends SinkOperation("drain")
end SinkOperation

/** One failure of a file destination.
  *
  * @param operation
  *   the operation that failed
  * @param subject
  *   the path or the file name that the operation used, if any
  * @param detail
  *   the text of the error
  */
final case class FileFault(operation: SinkOperation, subject: Option[String], detail: String):
  /** Text for people, for example
    * `logging: write failed for files /logs/acme.log.lock (acme-20261027.log): disk full`.
    *
    * @param target
    *   the destination, for example `files /logs/acme.log.lock`
    */
  def message(target: String): String =
    val named = subject.fold("")(text => s" ($text)")
    s"logging: ${operation.text} failed for $target$named: $detail"

/** An open log file, as the file writer sees it. */
trait OpenFile:
  /** Append all of `text` as UTF-8. It gives the error text when the write fails. */
  def write(text: String): Result[String, Unit] < Async

  /** True when the file is empty or its last byte is a line feed. It gives the error text when the
    * file cannot be read. The writer asks this only for a JSON Lines file that held bytes at its
    * open, and before the first write to the file.
    */
  def wholeLines: Result[String, Boolean] < Async

  /** Close the file. It gives the error text when this fails. */
  def close: Result[String, Unit] < Async

/** The ownership of one file set. Only `FileIo.takeOwnership` gives one, so a writer that has a
  * value is the one writer of the set.
  */
trait Ownership:
  /** Let the next writer own the file set. On failure, keep this handle for a release retry only. A
    * failed marker deletion can leave ownership intact. A close error can leave the lock free.
    */
  def release: Result[String, Unit] < Async

/** A file that `FileIo.openAppend` opened.
  *
  * @param file
  *   the open file
  * @param size
  *   the bytes that the file held at the open
  */
final case class OpenedFile(file: OpenFile, size: ByteCount)

/** The file system steps of the file writer, for a log directory of type `P`. Each step gives the
  * error text of a failure. A step never raises for a failure of the file system. An adapter can
  * keep what it learned about a directory, so one value serves one writer.
  */
trait FileIo[P]:
  /** The text of `directory` for a fault. */
  def path(directory: P): String

  /** The text of the entry `entry` of `directory` for a fault. */
  def path(directory: P, entry: String): String

  /** Create `directory` and its missing parents. An existing directory is no failure. */
  def makeDirectory(directory: P): Result[String, Unit] < Async

  /** Take the ownership of the file set whose marker is the entry `markerName` of `directory`. It
    * fails while another writer owns the set.
    */
  def takeOwnership(directory: P, markerName: String): Result[String, Ownership] < Async

  /** Delete the regular file `name` of `directory`. */
  def removeFile(directory: P, name: LogFileName): Result[String, Unit] < Async

  /** Open the file `name` of `directory` to append, and create it when it is missing. The file is
    * never truncated. An entry that is not a regular file fails.
    */
  def openAppend(directory: P, name: LogFileName): Result[String, OpenedFile] < Async

  /** Each entry of `directory` with its size, and whether it is a regular file. Links are not
    * followed, so a link is not a regular file.
    */
  def listDirectory(directory: P): Result[String, Seq[ListedFile]] < Async
end FileIo

/** A step that a file system adapter of this module refuses, with the reason as the error text of
  * the step.
  */
final private[logging] class Refused(val text: String) extends Exception(text) with NoStackTrace

/** A failed step of a file destination, as the session sees it: the session takes a failed write,
  * close or maintenance step as a failure of the destination. The message has the text of each
  * fault on its own line.
  *
  * @param target
  *   the destination, for example `files /logs/acme.log.lock`
  * @param faults
  *   the faults of the step, one or more
  */
final class FileFaultException private[logging] (val target: String, val faults: Vector[FileFault])
    extends Exception(faults.map(_.message(target)).mkString("\n"))

/** The writer of one file set, the same on each target. It opens nothing before the first record.
  * It follows the rolling plan with the writer clock, runs the retention after each open, and
  * changes its state only after a step of the file system succeeds. Only one fiber at a time calls
  * `write` and `close`: the session writer.
  */
final class FileOutput[P] private (settings: FileSettings[P], io: FileIo[P]):
  import FileOutput.{Claim, State, Written}

  private val directory = settings.directory
  private val files = settings.files
  private val cell = new AtomicReference(State(RollingState(files), None, None))

  /** The destination for a fault message: `files` and the path of the ownership marker. */
  val target: String = "files " + io.path(directory, files.markerName)

  private def state: State < Sync = Sync.defer(cell.get())

  private def change(next: State => State): Unit < Sync =
    Sync.defer {
      val _ = cell.updateAndGet(held => next(held))
    }

  private def stopped(operation: SinkOperation, subject: Option[String], detail: String): Written =
    Written(Vector.empty, Some(FileFault(operation, subject, detail)))

  /** Create the directory and take the ownership of the file set, one time. This fails while
    * another writer owns the set.
    */
  private def acquire: Option[FileFault] < Async =
    state.map { current =>
      current.ownership match
        case Some(claim) => claim.releaseFault
        case None =>
          io.makeDirectory(directory).map {
            case Result.Success(_) =>
              io.takeOwnership(directory, files.markerName).map {
                case Result.Success(ownership) =>
                  change(_.copy(ownership = Some(Claim(ownership, None)))).andThen(None)
                case failed =>
                  Some(
                    FileFault(
                      SinkOperation.AcquireOwnership,
                      Some(io.path(directory, files.markerName)),
                      FileOutput.detail(failed)
                    )
                  )
              }
            case failed =>
              Some(
                FileFault(
                  SinkOperation.CreateDirectory,
                  Some(io.path(directory)),
                  FileOutput.detail(failed)
                )
              )
          }
    }

  /** Delete the old files that the retention selects, after `active` opened. A failure here is a
    * warning and does not stop the writer.
    */
  private def retain(active: LogFileName): Vector[FileFault] < Async =
    settings.retention match
      case Retention.KeepAll => Vector.empty
      case keep: Retention.KeepNewest =>
        io.listDirectory(directory).map {
          case Result.Success(listing) =>
            Kyo
              .foreach(files.retention(keep, listing, active)) { name =>
                io.removeFile(directory, name).map {
                  case Result.Success(_) => Vector.empty[FileFault]
                  case failed =>
                    Vector(
                      FileFault(
                        SinkOperation.DeleteOldFile,
                        Some(name.value),
                        FileOutput.detail(failed)
                      )
                    )
                }
              }
              .map(_.toVector.flatten)
          case failed =>
            Vector(
              FileFault(
                SinkOperation.ListDirectory,
                Some(io.path(directory)),
                FileOutput.detail(failed)
              )
            )
        }

  /** Open `name` to append, record its size in the rolling state, and run the retention.
    *
    * A JSON Lines file whose last line has no line feed is not continued: the writer closes it and
    * opens the next name. A record after a broken line would be part of that line. The writer reads
    * the end of a file only for this rule, so it never reads a text file or an empty file.
    */
  private def open(name: LogFileName): Written < Async =
    io.openAppend(directory, name).map {
      case Result.Success(opened) =>
        val whole: Result[String, Boolean] < Async =
          if files.format == FileFormat.JsonLines && opened.size.value > 0L then
            opened.file.wholeLines
          else Result.succeed(true)
        whole.map {
          case Result.Success(true) =>
            change(held =>
              held
                .copy(handle = Some(opened.file), rolling = held.rolling.opened(name, opened.size))
            ).andThen(retain(name)).map(Written(_, None))
          case Result.Success(false) =>
            opened.file.close.map {
              case Result.Success(_) =>
                files.after(name) match
                  case Result.Success(next) => open(next)
                  case Result.Failure(error) =>
                    stopped(SinkOperation.PlanFile, None, error.message)
                  case Result.Panic(error) => Abort.panic(error)
              case failed => stopped(SinkOperation.CloseFile, None, FileOutput.detail(failed))
            }
          case unread =>
            // The writer does not know whether the last line is whole, so it does not use the file.
            opened.file.close.map { _ =>
              stopped(SinkOperation.OpenFile, Some(name.value), FileOutput.detail(unread))
            }
        }
      case failed => stopped(SinkOperation.OpenFile, Some(name.value), FileOutput.detail(failed))
    }

  /** Close the open file, if any. The writer drops the file also when the close fails. */
  private def closeHandle: Option[FileFault] < Async =
    state.map { current =>
      current.handle match
        case None => None
        case Some(handle) =>
          change(_.copy(handle = None)).andThen(handle.close).map {
            case Result.Success(_) => None
            case failed =>
              Some(FileFault(SinkOperation.CloseFile, None, FileOutput.detail(failed)))
          }
    }

  /** Append `text` to the open file, and count its bytes in the rolling state. */
  private def append(text: String, bytes: ByteCount, warnings: Vector[FileFault]): Written < Async =
    state.map { current =>
      current.handle match
        case None =>
          Written(warnings, Some(FileFault(SinkOperation.Write, None, "no file is open")))
        case Some(handle) =>
          handle.write(text).map {
            case Result.Success(_) =>
              change(held => held.copy(rolling = held.rolling.wrote(bytes)))
                .andThen(Written(warnings, None))
            case failed =>
              Written(
                warnings,
                Some(FileFault(SinkOperation.Write, None, FileOutput.detail(failed)))
              )
          }
    }

  /** Do the file action of `plan`, and then append `text`. */
  private def follow(plan: FilePlan, text: String, bytes: ByteCount): Written < Async =
    val ready: Written < Async = plan match
      case FilePlan.Append(_) => Written(Vector.empty, None)
      case FilePlan.Open(name, _) => open(name)
      case FilePlan.Roll(name, _) =>
        closeHandle.map {
          case Some(fault) => Written(Vector.empty, Some(fault))
          case None => open(name)
        }
    ready.map { opened =>
      if opened.fault.isDefined then opened else append(text, bytes, opened.warnings)
    }

  /** Write one record: acquire the file set, follow the rolling plan, then append all of `text`,
    * which is one rendered record with its line feed. The file comes from the writer clock at this
    * call, not from the time of the record. The result has the fault that stopped the write, if
    * any, and the retention faults of this write, which do not stop the writer.
    */
  def write(text: String): Written < Async =
    acquire.map {
      case Some(fault) => Written(Vector.empty, Some(fault))
      case None =>
        val bytes = ByteCount.ofText(text)
        // Read the writer clock once for this record.
        Clock.now.map { now =>
          state.map { current =>
            val listing: Result[String, Seq[ListedFile]] < Async =
              if current.rolling.needsListing(now) then io.listDirectory(directory)
              else Result.succeed(Seq.empty)
            listing.map {
              case Result.Success(entries) =>
                current.rolling.plan(now, bytes, entries) match
                  case Result.Success(plan) => follow(plan, text, bytes)
                  case Result.Failure(error) =>
                    stopped(SinkOperation.PlanFile, None, error.message)
                  case Result.Panic(error) => Abort.panic(error)
              case failed =>
                stopped(
                  SinkOperation.ListDirectory,
                  Some(io.path(directory)),
                  FileOutput.detail(failed)
                )
            }
          }
        }
    }

  /** Close the open file, then release the ownership of the file set. It gives each fault. After a
    * failed release, writes return the release fault until a later close succeeds. A close with no
    * open file and no ownership does nothing.
    */
  def close: Vector[FileFault] < Async =
    closeHandle.map { closed =>
      state.map { current =>
        current.ownership match
          case None => closed.toVector
          case Some(claim) =>
            claim.owner.release.map {
              case Result.Success(_) =>
                change(_ => State(RollingState(files), None, None)).andThen(closed.toVector)
              case failed =>
                val fault = FileFault(
                  SinkOperation.ReleaseOwnership,
                  Some(io.path(directory, files.markerName)),
                  FileOutput.detail(failed)
                )
                change(_.copy(ownership = Some(claim.copy(releaseFault = Some(fault)))))
                  .andThen(closed.toVector :+ fault)
            }
      }
    }

  /** The session destination of this writer. The session knows only a failed step, so a fault that
    * stops a write and each fault of the close raise a `FileFaultException`. The retention faults
    * of a write that succeeded raise from the maintenance step, which the session records as
    * `Operation.Retention` and which does not stop the destination. The session runs no maintenance
    * step after a failed write, so the exception of a failed write has the retention faults of that
    * write before the fault that stopped it.
    */
  def destination: Destination =
    val pending = new AtomicReference(Vector.empty[FileFault])
    def raise(faults: Vector[FileFault]): Unit < Sync =
      if faults.isEmpty then () else Abort.panic(new FileFaultException(target, faults))
    Destination(
      settings.name,
      settings.render,
      (_, text) =>
        write(text).map { written =>
          written.fault match
            case Some(fault) => raise(written.warnings :+ fault)
            case None =>
              Sync.defer {
                val _ = pending.updateAndGet(held => held ++ written.warnings)
              }
        },
      () => close.map(raise),
      settings.filter,
      () => Sync.defer(pending.getAndSet(Vector.empty)).map(raise)
    )
  end destination
end FileOutput

object FileOutput:
  /** The result of one write.
    *
    * @param warnings
    *   the retention faults of the write: `ListDirectory` and `DeleteOldFile`. They do not stop the
    *   writer.
    * @param fault
    *   the fault that stopped the write, or none when the file has the record
    */
  final case class Written(warnings: Vector[FileFault], fault: Option[FileFault])

  /** A failed release leaves a handle for a retry, but no proof of exclusive access. */
  final private case class Claim(owner: Ownership, releaseFault: Option[FileFault])

  /** The state of a writer: the rolling state, the ownership and the open file. */
  final private case class State(
      rolling: RollingState,
      ownership: Option[Claim],
      handle: Option[OpenFile]
  )

  /** The error text of a step that did not succeed. */
  private def detail(failed: Result[String, Any]): String = failed match
    case Result.Failure(text) => text
    case Result.Panic(error) => Option(error.getMessage).getOrElse(error.toString)
    case _ => "unknown error"

  /** A writer of the file set of `settings` on the file system `io`. */
  def apply[P](settings: FileSettings[P], io: FileIo[P]): FileOutput[P] =
    new FileOutput(settings, io)

  /** The session destination of a new writer of the file set of `settings` on `io`. */
  def destination[P](settings: FileSettings[P], io: FileIo[P]): Destination =
    FileOutput(settings, io).destination
end FileOutput
