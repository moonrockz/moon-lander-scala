package moonrockz.lander.logging

import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import kyo.{Async, Result, Sync, <}
import scala.annotation.tailrec
import scala.scalanative.libc.string.strerror
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.posix.{dirent, fcntl, unistd}
import scala.scalanative.posix.errno as codes
import scala.scalanative.posix.sys.stat
import scala.scalanative.posix.sys.statOps.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import scala.util.control.NonFatal

/** The file system of a POSIX platform for the file writer, for Scala Native. */
object NativeFiles:
  /** A new file system port of the operating system. A log directory is a `LogDirectory`: an
    * absolute path with `/` separators, which `LoggingSettings.bind` gives on each target.
    *
    * The ownership of a file set is the lock of `flock(2)` on its marker file. The marker file
    * stays after the release, and a marker file that no open file has locked does not stop the next
    * writer. The lock belongs to the open file and not to the process, so the operating system also
    * refuses a second writer of the same process.
    *
    * The value remembers the directory that it verified, so one value serves one writer: it refuses
    * a second log directory, and a second ownership while it has one.
    *
    * The adapter calls POSIX. Tests have run on Linux AArch64 and macOS ARM64; BSD needs evidence.
    * On Windows each step fails with the text of `unsupported`.
    */
  def fileIo(): FileIo[LogDirectory] =
    if LinktimeInfo.isWindows then new UnsupportedFileIo(unsupported)
    else new NativeFileIo(NativeCalls.system)

  /** As `fileIo()`, with `calls` in place of the system calls that a test replaces. */
  private[logging] def fileIo(calls: NativeCalls): FileIo[LogDirectory] = new NativeFileIo(calls)

  /** The error text of each step on Windows. */
  val unsupported: String =
    "the Scala Native file system adapter needs a POSIX platform, and Windows is none"
end NativeFiles

/** The functions of `moonrockz_lander_files.c`. */
@extern
private[logging] object NativeGlue:
  /** The open flag `O_NOFOLLOW` of this platform. */
  @name("moonrockz_lander_o_nofollow")
  def noFollow(): CInt = extern

  /** Take the exclusive lock of `flock(2)` for the open file of `descriptor`, without a wait: 0
    * when the open file has the lock, -1 when another open file has it, and the error number
    * otherwise.
    */
  @name("moonrockz_lander_lock")
  def lock(descriptor: CInt): CInt = extern

  /** The name of the next entry of the directory stream, or null at the end and at an error.
    * `error` is 0 at the end.
    */
  @name("moonrockz_lander_next_name")
  def nextName(stream: CVoidPtr, error: Ptr[CInt]): CString = extern
end NativeGlue

/** The system calls of the adapter that a test replaces. A result below zero is the negative error
  * number of the call.
  */
private[logging] trait NativeCalls:
  /** Create a directory, returning zero or the negative error number. */
  def mkdir(path: String): Int = Zone.acquire { implicit zone =>
    if stat.mkdir(toCString(path), 0x1ff.toUInt) == 0 then 0 else -codes.errno
  }

  /** Close the marker once. A failed close returns the negative error number. */
  def closeMarker(descriptor: Int): Int =
    if unistd.close(descriptor) == 0 then 0 else -codes.errno

  /** Open `path` with `flags`, and create a missing file for the owner, the group and the others as
    * the mask of the process allows: the descriptor.
    */
  def open(path: String, flags: Int): Int

  /** Write `length` bytes of `bytes` from `offset` to `descriptor`: the number of bytes that the
    * file took.
    */
  def write(descriptor: Int, bytes: Array[Byte], offset: Int, length: Int): Int
end NativeCalls

private[logging] object NativeCalls:
  /** The calls of the operating system. */
  val system: NativeCalls = new NativeCalls:
    def open(path: String, flags: Int): Int = Zone.acquire { implicit zone =>
      val descriptor = fcntl.open(toCString(path), flags, 0x1b6.toUInt)
      if descriptor < 0 then -codes.errno else descriptor
    }

    def write(descriptor: Int, bytes: Array[Byte], offset: Int, length: Int): Int =
      val count = unistd.write(descriptor, bytes.at(offset), length.toCSize)
      if count < 0 then -codes.errno else count

/** The file system steps of the file writer on a POSIX platform, for one writer.
  *
  * `makeDirectory` refuses a log directory that is a symbolic link, and remembers the device and
  * the file number of the directory. Each later step, and each write, checks that the path still
  * leads to that directory. No step follows a link for a log file or for the marker: the adapter
  * reads the kind of an entry with `lstat` before it opens or removes it, and each open has
  * `O_NOFOLLOW`. The ownership is the lock of `flock(2)` on the marker file, as in the pinned
  * `files.native.mbt`. The marker file stays after the release.
  *
  * Each step calls the operating system in the fiber of the caller, so a step is complete when it
  * returns.
  *
  * @param calls
  *   the replaceable file system calls
  */
final private class NativeFileIo(calls: NativeCalls) extends FileIo[LogDirectory]:
  import NativeFileIo.*

  private val known = new AtomicReference(Option.empty[Known])

  // No open follows a link at its last name, waits for the reader of a FIFO, or stays open in a
  // program that this process starts.
  private lazy val guard: Int = NativeGlue.noFollow() | fcntl.O_NONBLOCK | fcntl.O_CLOEXEC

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
        if !directory.value.startsWith("/") then
          throw new Refused("the log directory is not an absolute path of this platform")
        create(directory.value, calls)
        identity(directory.value) match
          case Some(found) => known.set(Some(Known(directory, found, Holding.Free)))
          case None => throw new Refused("logging directory changed")
  }

  /** Open `file`, or fail with the error text of the call. */
  private def opened(file: String, flags: Int): Int =
    val descriptor = calls.open(file, flags | guard)
    if descriptor < 0 then throw failure("open", -descriptor) else descriptor

  def takeOwnership(
      directory: LogDirectory,
      markerName: String
  ): Result[String, Ownership] < Async = exclusive {
    val seen = verified(directory)
    if seen.owned then throw new Refused("this adapter serves one writer")
    val marker = opened(path(directory, markerName), fcntl.O_WRONLY | fcntl.O_CREAT)
    try
      val state = NativeGlue.lock(marker)
      if state < 0 then throw new Refused("another writer has the lock")
      if state > 0 then throw failure("flock", state)
    catch
      case NonFatal(error) =>
        val _ = unistd.close(marker)
        throw error
    val claim = new Claim(marker)
    known.set(Some(seen.copy(holding = Holding.Owned(claim))))
    new Ownership:
      // The close releases the lock also when it reports an error, and a descriptor is closed
      // once: its number can serve another file after that.
      def release: Result[String, Unit] < Async = attempt {
        if known.getAndUpdate(_.map(_.without(claim))).exists(_.has(claim)) then
          val result = calls.closeMarker(claim.descriptor)
          if result < 0 then throw failure("close", -result)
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
    // The descriptor also reads, for the last byte of the file.
    val result = calls.open(file, fcntl.O_RDWR | fcntl.O_APPEND | fcntl.O_CREAT | guard)
    // A link took the name after the check of the kind.
    if result == -codes.ELOOP || result == -codes.EMLINK then
      throw new Refused("not a regular log file")
    if result < 0 then throw failure("open", -result)
    try
      val found = status(result)
      if found.kind != Kind.Regular then throw new Refused("not a regular log file")
      val bytes = ByteCount.of(found.size) match
        case Result.Success(count) => count
        case _ => throw new Refused(s"the file system gave the size ${found.size}")
      OpenedFile(new Appender(directory, result), bytes)
    catch
      case NonFatal(error) =>
        val _ = unistd.close(result)
        throw error
  }

  /** An open log file. Each write checks the directory first, so a record never goes to a file
    * below a directory that was replaced.
    */
  final private class Appender(directory: LogDirectory, output: Int) extends OpenFile:
    // two-state: the descriptor is open, or it was closed and must not be used again.
    private val open = new AtomicBoolean(true)

    // The number of a closed descriptor can serve another file, so a closed file takes no call.
    private def usable(): Unit =
      if !open.get() then throw new Refused("the log file is closed")

    def wholeLines: Result[String, Boolean] < Async = attempt {
      usable()
      val _ = verified(directory)
      val size = status(output).size
      size == 0L || lastByte(output, size) == '\n'.toByte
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
          val count = calls.write(output, bytes, done, total - done)
          if count > 0 then send(done + count)
          else if count == 0 then failed("short log write", done)
          // A signal stopped the call before the file took a byte.
          else if count == -codes.EINTR then send(done)
          else failed(reason("write", -count), done)
      try
        usable()
        val _ = verified(directory)
        send(0)
      catch case NonFatal(error) => failed(describe(error), 0)
    }

    def close: Result[String, Unit] < Async = attempt {
      if open.compareAndSet(true, false) && unistd.close(output) != 0 then
        throw failure("close", codes.errno)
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
    names(directory.value).sorted.flatMap(inspect(directory, _))
  }

  def removeFile(directory: LogDirectory, name: LogFileName): Result[String, Unit] < Async =
    attempt {
      val _ = verified(directory)
      val file = path(directory, name.value)
      regularOrMissing(file)
      remove(file)
    }
end NativeFileIo

private object NativeFileIo:
  /** The kind of an entry of a directory. */
  enum Kind derives CanEqual:
    case Regular, Directory, Link, Other

  /** The device and the file number of an entry. */
  final case class Identity(device: Long, number: Long) derives CanEqual

  /** What `lstat` or `fstat` says about an entry. */
  final case class Entry(kind: Kind, size: Long, identity: Identity)

  /** What the adapter knows about the log directory of its writer.
    *
    * @param configured
    *   the directory that the writer gives to each step
    * @param identity
    *   the device and the file number of the directory when `makeDirectory` ran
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
  final class Claim(val descriptor: Int)

  enum Holding:
    case Free
    case Owned(claim: Claim)

  /** The text of the operating system for the error number `code`. */
  def reason(call: String, code: Int): String = s"$call: ${fromCString(strerror(code))}"

  def failure(call: String, code: Int): Refused = new Refused(reason(call, code))

  /** The error text of a failed step: the reason of a refusal, or the call and the text of the
    * operating system for its error number.
    */
  def describe(error: Throwable): String = error match
    case refused: Refused => refused.text
    case other =>
      val kind = other.getClass.getSimpleName
      Option(other.getMessage).filter(_.nonEmpty).fold(kind)(text => s"$kind: $text")

  private def read(found: Ptr[stat.stat]): Entry =
    val mode = found.st_mode
    val kind =
      if stat.S_ISREG(mode) != 0 then Kind.Regular
      else if stat.S_ISDIR(mode) != 0 then Kind.Directory
      else if stat.S_ISLNK(mode) != 0 then Kind.Link
      else Kind.Other
    Entry(kind, found.st_size, Identity(found.st_dev.toLong, found.st_ino.toLong))

  /** The entry at `path`, or none when no entry is there. A link is not followed. */
  def entry(path: String): Option[Entry] = Zone.acquire { implicit zone =>
    val found = stackalloc[stat.stat]()
    if stat.lstat(toCString(path), found) == 0 then Some(read(found))
    else
      val code = codes.errno
      if code == codes.ENOENT then None else throw failure("lstat", code)
  }

  /** The device and the file number of the directory at `path`, or none when the path leads to no
    * directory. A link to a directory is no directory here.
    */
  def identity(path: String): Option[Identity] =
    entry(path).filter(_.kind == Kind.Directory).map(_.identity)

  /** The entry of the open file `descriptor`. */
  def status(descriptor: Int): Entry =
    val found = stackalloc[stat.stat]()
    if stat.fstat(descriptor, found) == 0 then read(found)
    else throw failure("fstat", codes.errno)

  /** True when `path` leads to a directory. A link is followed, as for each parent of a path. */
  private def leadsToDirectory(path: String): Boolean = Zone.acquire { implicit zone =>
    val found = stackalloc[stat.stat]()
    stat.stat(toCString(path), found) == 0 && stat.S_ISDIR(found.st_mode) != 0
  }

  /** Create the directory at `path`. EEXIST from a competing create is no error; the caller checks
    * the resulting kind and identity.
    */
  private def make(path: String, calls: NativeCalls): Unit =
    val result = calls.mkdir(path)
    if result < 0 && result != -codes.EEXIST then throw failure("mkdir", -result)

  /** Create the directory at the absolute `path` with each parent that is missing. A parent can be
    * a link to a directory. The last name must not be a link.
    */
  def create(path: String, calls: NativeCalls): Unit =
    val names = path.split('/').toVector.filter(_.nonEmpty)
    names
      .dropRight(1)
      .scanLeft("")((parent, name) => s"$parent/$name")
      .drop(1)
      .foreach(parent => if !leadsToDirectory(parent) then make(parent, calls))
    entry(path).map(_.kind) match
      case Some(Kind.Link) => throw new Refused("symbolic log directory")
      case Some(Kind.Directory) => ()
      case _ => make(path, calls)

  /** The last of the `size` bytes of the open file `descriptor`. */
  def lastByte(descriptor: Int, size: Long): Byte =
    val tail = stackalloc[Byte]()
    val count = unistd.pread(descriptor, tail, 1.toCSize, (size - 1L).toCSSize)
    if count.toLong == 1L then !tail
    else if count.toLong < 0L then throw failure("pread", codes.errno)
    else throw new Refused("the log file has no last byte")

  /** The names of the entries of the directory at `path`, without `.` and `..`. */
  def names(path: String): Vector[String] = Zone.acquire { implicit zone =>
    val stream = dirent.opendir(toCString(path))
    if stream == null then throw failure("opendir", codes.errno)
    try
      val error = stackalloc[CInt]()
      val found = Vector.newBuilder[String]
      @tailrec def next(): Unit =
        val name = NativeGlue.nextName(stream, error)
        if name != null then
          val text = fromCString(name)
          if text != "." && text != ".." then found += text
          next()
        else if !error != 0 then throw failure("readdir", !error)
      next()
      found.result()
    finally
      val _ = dirent.closedir(stream)
  }

  /** Remove the entry at `path`. A link is removed and not followed. */
  def remove(path: String): Unit = Zone.acquire { implicit zone =>
    if unistd.unlink(toCString(path)) != 0 then throw failure("unlink", codes.errno)
  }
end NativeFileIo

/** The port on a platform that the adapter does not serve: each step fails with `reason`. */
final private class UnsupportedFileIo(reason: String) extends FileIo[LogDirectory]:
  def path(directory: LogDirectory): String = directory.value

  def path(directory: LogDirectory, entry: String): String = s"${directory.value}/$entry"

  def makeDirectory(directory: LogDirectory): Result[String, Unit] < Async = Result.fail(reason)

  def takeOwnership(
      directory: LogDirectory,
      markerName: String
  ): Result[String, Ownership] < Async = Result.fail(reason)

  def removeFile(directory: LogDirectory, name: LogFileName): Result[String, Unit] < Async =
    Result.fail(reason)

  def openAppend(
      directory: LogDirectory,
      name: LogFileName
  ): Result[String, OpenedFile] < Async = Result.fail(reason)

  def listDirectory(directory: LogDirectory): Result[String, Seq[ListedFile]] < Async =
    Result.fail(reason)
end UnsupportedFileIo
