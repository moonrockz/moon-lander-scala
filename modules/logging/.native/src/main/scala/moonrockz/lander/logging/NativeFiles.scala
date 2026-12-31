package moonrockz.lander.logging

import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import kyo.{Async, Result, Sync, <}
import scala.annotation.tailrec
import scala.util.control.NonFatal

/** The file system of the operating system for the file writer, for Scala Native. */
object NativeFiles:
  /** A new file system port of the operating system. A log directory is a `LogDirectory`: an
    * absolute path with `/` separators, which `LoggingSettings.bind` gives on each target.
    *
    * The ownership of a file set is a lock of the operating system on its marker file: the lock of
    * `flock(2)` on a POSIX platform and the lock of `LockFileEx` on Windows. The marker file stays
    * after the release, and a marker file that no open file has locked does not stop the next
    * writer. The lock belongs to the open file and not to the process, so the operating system also
    * refuses a second writer of the same process.
    *
    * The value remembers the directory that it verified, so one value serves one writer: it refuses
    * a second log directory, and a second ownership while it has one.
    */
  def fileIo(): FileIo[LogDirectory] = fileIo(NativeCalls.system)

  /** As `fileIo()`, with `calls` in place of the calls of the operating system. */
  private[logging] def fileIo(calls: NativeCalls): FileIo[LogDirectory] = new NativeFileIo(calls)
end NativeFiles

/** The file system steps of the file writer, for one writer. The rules are the same on each
  * platform, and `NativeCalls` has what differs.
  *
  * `makeDirectory` refuses a log directory that is a symbolic link, and remembers the device and
  * the file number of the directory. Each later step, and each write, checks that the path still
  * leads to that directory. No step follows a link for a log file or for the marker: the adapter
  * reads the kind of an entry before it opens or removes it, and no open follows a link. The
  * ownership is a lock on the marker file, as in the pinned `files.native.mbt`. The marker file
  * stays after the release.
  *
  * Each step calls the operating system in the fiber of the caller, so a step is complete when it
  * returns.
  *
  * @param calls
  *   the calls of the operating system
  */
final private class NativeFileIo(calls: NativeCalls) extends FileIo[LogDirectory]:
  import NativeCalls.*
  import NativeFileIo.*

  private val known = new AtomicReference(Option.empty[Known])

  private def attempt[A](body: => A): Result[String, A] < Sync =
    Sync.defer {
      try Result.succeed(body)
      catch case NonFatal(error) => Result.fail(describe(error))
    }

  /** As `attempt`, for the steps that read what the writer owns and then record a new state. One at
    * a time, so no step can overwrite a claim that another one just recorded. A claim that is lost
    * could never be released.
    */
  private def exclusive[A](body: => A): Result[String, A] < Sync = attempt(synchronized(body))

  /** The entry at `path`, or none when no entry is there. A link is not followed. */
  private def entry(path: String): Option[Entry] = calls.entry(path) match
    case Left(CallError(CallFailure.Missing, _)) => None
    case found => Some(sure(found))

  /** The volume and the file number of the directory at `path`, or none when the path leads to no
    * directory. A link to a directory is no directory here.
    */
  private def identity(path: String): Option[Identity] =
    entry(path).filter(_.kind == Kind.Directory).map(_.identity)

  /** Create the directory at `path` with each parent that is missing. A parent can be a link to a
    * directory. The last name must not be a link.
    */
  private def create(path: String): Unit =
    val root = calls.root(path).getOrElse {
      throw new Refused("the log directory is not an absolute path of this platform")
    }
    path
      .substring(root.length)
      .split('/')
      .toVector
      .filter(_.nonEmpty)
      .dropRight(1)
      .scanLeft(root)((parent, name) => s"$parent/$name")
      .drop(1)
      .foreach(parent => if !calls.leadsToDirectory(parent) then make(parent))
    entry(path).map(_.kind) match
      case Some(Kind.Link) => throw new Refused("symbolic log directory")
      case Some(Kind.Directory) => ()
      case _ => make(path)
  end create

  /** Create one directory. Another process can create it first, which is no error: the caller
    * checks the kind and the identity.
    */
  private def make(path: String): Unit = calls.makeDirectory(path) match
    case Left(CallError(CallFailure.Exists, _)) => ()
    case made => sure(made)

  /** The directory that `makeDirectory` verified. It fails when `directory` is another path or does
    * not lead to that directory any more.
    */
  private def verified(directory: LogDirectory): Known =
    known.get() match
      case Some(seen) if seen.configured == directory =>
        if !identity(directory.value).contains(seen.identity) then
          throw new Refused("logging directory changed")
        seen
      case _ => throw new Refused("the log directory was not created through this adapter")

  def path(directory: LogDirectory): String = directory.value

  def path(directory: LogDirectory, entry: String): String =
    val text = directory.value
    if text.endsWith("/") then text + entry else s"$text/$entry"

  def makeDirectory(directory: LogDirectory): Result[String, Unit] < Async = exclusive {
    known.get() match
      case Some(seen) if seen.configured != directory =>
        throw new Refused("this adapter serves another log directory")
      // The writer owns a file set in this directory: the directory must not change now.
      case Some(seen) if seen.owned =>
        val _ = verified(directory)
      case _ =>
        create(directory.value)
        identity(directory.value) match
          case Some(found) => known.set(Some(Known(directory, found, Holding.Free)))
          case None => throw new Refused("logging directory changed")
  }

  def takeOwnership(
      directory: LogDirectory,
      markerName: String
  ): Result[String, Ownership] < Async = exclusive {
    val seen = verified(directory)
    if seen.owned then throw new Refused("this adapter serves one writer")
    val marker = sure(calls.open(path(directory, markerName), FileUse.Marker))
    try
      if sure(calls.lock(marker)) == LockAnswer.Held then
        throw new Refused("another writer has the lock")
    catch
      case NonFatal(error) =>
        val _ = calls.close(marker)
        throw error
    val claim = new Claim(marker)
    known.set(Some(seen.copy(holding = Holding.Owned(claim))))
    new Ownership:
      // The close releases the lock also when it reports an error, and a descriptor is closed
      // once: its number can serve another file after that.
      def release: Result[String, Unit] < Async = attempt {
        if known.getAndUpdate(_.map(_.without(claim))).exists(_.has(claim)) then
          sure(calls.closeMarker(claim.descriptor))
      }
  }

  private def regularOrMissing(file: String): Unit =
    if entry(file).exists(_.kind != Kind.Regular) then throw new Refused("not a regular log file")

  def openAppend(
      directory: LogDirectory,
      name: LogFileName
  ): Result[String, OpenedFile] < Async = attempt {
    val _ = verified(directory)
    val file = path(directory, name.value)
    regularOrMissing(file)
    val log = calls.open(file, FileUse.Log) match
      // A link took the name after the check of the kind.
      case Left(CallError(CallFailure.Link, _)) => throw new Refused("not a regular log file")
      case opened => sure(opened)
    try
      val found = sure(calls.status(log))
      if found.kind != Kind.Regular then throw new Refused("not a regular log file")
      val bytes = ByteCount.of(found.size) match
        case Result.Success(count) => count
        case _ => throw new Refused(s"the file system gave the size ${found.size}")
      OpenedFile(new Appender(directory, log), bytes)
    catch
      case NonFatal(error) =>
        val _ = calls.close(log)
        throw error
  }

  /** An open log file. Each write checks the directory first, so a record never goes to a file
    * below a directory that was replaced.
    */
  final private class Appender(directory: LogDirectory, log: Descriptor) extends OpenFile:
    // two-state: the descriptor is open, or it was closed and must not be used again.
    private val open = new AtomicBoolean(true)

    // The number of a closed descriptor can serve another file, so a closed file takes no call.
    private def usable(): Unit =
      if !open.get() then throw new Refused("the log file is closed")

    def wholeLines: Result[String, Boolean] < Async = attempt {
      usable()
      val _ = verified(directory)
      val size = sure(calls.status(log)).size
      size == 0L || (sure(calls.byteAt(log, size - 1L)) match
        case Some(last) => last == '\n'.toByte
        case None => throw new Refused("the log file has no last byte"))
    }

    def write(text: String): Result[String, Unit] < Async = Sync.defer {
      val bytes = Utf8.encode(text)
      val total = bytes.length
      // As the pinned Node.js adapter: a partial write names the bytes that the file has.
      def failed(reason: String, done: Int): Result[String, Unit] =
        Result.fail(if done > 0 then s"$reason (after $done bytes)" else reason)
      @tailrec def send(done: Int): Result[String, Unit] =
        if done >= total then Result.succeed(())
        else
          calls.write(log, bytes, done, total - done) match
            case Right(count) if count > 0 => send(done + count)
            case Right(_) => failed("short log write", done)
            case Left(CallError(CallFailure.Interrupted, _)) => send(done)
            case Left(error) => failed(error.text, done)
      try
        usable()
        val _ = verified(directory)
        send(0)
      catch case NonFatal(error) => failed(describe(error), 0)
    }

    def close: Result[String, Unit] < Async = attempt {
      if open.compareAndSet(true, false) then sure(calls.close(log))
    }
  end Appender

  /** One entry of a listing, without following a link. An entry that disappeared while the listing
    * ran is left out, and an entry that cannot be inspected is not regular.
    */
  private def inspect(directory: LogDirectory, name: String): Option[ListedFile] =
    val other = ListedFile(name, ByteCount.zero, regular = false)
    try
      entry(path(directory, name)).map { found =>
        if found.kind != Kind.Regular then other
        else
          ByteCount.of(found.size) match
            case Result.Success(bytes) => ListedFile(name, bytes, regular = true)
            case _ => other
      }
    catch case NonFatal(_) => Some(other)

  def listDirectory(directory: LogDirectory): Result[String, Seq[ListedFile]] < Async = attempt {
    val _ = verified(directory)
    sure(calls.names(directory.value)).sorted.flatMap(inspect(directory, _))
  }

  def removeFile(directory: LogDirectory, name: LogFileName): Result[String, Unit] < Async =
    attempt {
      val _ = verified(directory)
      val file = path(directory, name.value)
      regularOrMissing(file)
      sure(calls.remove(file))
    }
end NativeFileIo

private object NativeFileIo:
  import NativeCalls.*

  /** What the adapter knows about the log directory of its writer.
    *
    * @param configured
    *   the directory that the writer gives to each step
    * @param identity
    *   the volume and the file number of the directory when `makeDirectory` ran
    * @param holding
    *   what the writer owns in the directory
    */
  final case class Known(configured: LogDirectory, identity: Identity, holding: Holding):
    def owned: Boolean = holding match
      case Holding.Owned(_) => true
      case Holding.Free => false

    def has(claim: Claim): Boolean = holding match
      case Holding.Owned(own) => own eq claim
      case Holding.Free => false

    /** The directory after the release of `claim`. A later claim of the same writer stays. */
    def without(claim: Claim): Known = if has(claim) then copy(holding = Holding.Free) else this

  /** One ownership, with the open descriptor of its marker. Two claims are the same only when they
    * are one object.
    */
  final class Claim(val descriptor: Descriptor)

  enum Holding:
    case Free
    case Owned(claim: Claim)

  /** The result of a call, or the refusal of the step with the text of the failed call. */
  def sure[A](result: Called[A]): A = result.fold(error => throw new Refused(error.text), identity)

  /** The error text of a failed step: the reason of a refusal, or the class and the message of an
    * unexpected error.
    */
  def describe(error: Throwable): String = error match
    case refused: Refused => refused.text
    case other =>
      val kind = other.getClass.getSimpleName
      Option(other.getMessage).filter(_.nonEmpty).fold(kind)(text => s"$kind: $text")
end NativeFileIo
