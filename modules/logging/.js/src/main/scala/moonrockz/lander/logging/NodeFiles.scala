package moonrockz.lander.logging

import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import kyo.{Async, Result, Sync, <}
import scala.annotation.tailrec
import scala.scalajs.js
import scala.scalajs.js.typedarray.{Int8Array, byteArray2Int8Array}
import scala.util.control.NonFatal

/** The file system of Node.js for the file writer, for Scala.js. */
object NodeFiles:
  /** A new file system port of Node.js. A log directory is a `LogDirectory`: an absolute path with
    * `/` separators, which `LoggingSettings.bind` gives on each target.
    *
    * The ownership of a file set is its marker file. The adapter creates the marker only when no
    * entry has its name. Release deletes it only if its device and nonzero inode still match. A
    * crash or an unprovable identity can leave a marker that blocks the next writer.
    *
    * The value remembers the directory that it verified, so one value serves one writer: it refuses
    * a second log directory, and a second ownership while it has one.
    *
    * The adapter finds the module `fs` at its first step, through `process.getBuiltinModule` or
    * `require`. In a runtime that has neither, for example a browser, each step fails with an error
    * text and no code of Node.js is loaded.
    */
  def fileIo(): FileIo[LogDirectory] = fileIo(process, require)

  /** As `fileIo()`, with the values that the runtime has for `process` and `require`. */
  private[logging] def fileIo(process: js.Any, require: js.Any): FileIo[LogDirectory] =
    new NodeFileIo(() => module(process, require), () => windows(process))

  /** As `fileIo()`, on the given module in place of `fs`. */
  private[logging] def fileIo(fs: NodeFs): FileIo[LogDirectory] =
    new NodeFileIo(() => fs, () => windows(process))

  /** The error text of each step in a runtime that has no Node.js module. */
  val unavailable: String =
    "the Node.js file system is not available: this runtime has no process.getBuiltinModule " +
      "and no require"

  // A name that the runtime does not define raises on a read, so the type is read first.
  private def process: js.Any =
    if js.typeOf(js.Dynamic.global.process) == "undefined" then js.undefined
    else js.Dynamic.global.process

  private def require: js.Any =
    if js.typeOf(js.Dynamic.global.require) == "undefined" then js.undefined
    else js.Dynamic.global.require

  private def windows(process: js.Any): Boolean =
    isObject(process) && "" + process.asInstanceOf[js.Dynamic].platform == "win32"

  private def isObject(value: js.Any): Boolean =
    js.typeOf(value) == "object" && (value.asInstanceOf[AnyRef] ne null)

  /** The module `fs`. `process.getBuiltinModule` gives it in a CommonJS module and in an ES module.
    * `require` gives it in a CommonJS module of a Node.js release that has no `getBuiltinModule`.
    * No `import` of `fs` is in the linked code, so a bundle for a browser links and loads.
    */
  private def module(process: js.Any, require: js.Any): NodeFs =
    val found: js.Any =
      if isObject(process) &&
        js.typeOf(process.asInstanceOf[js.Dynamic].getBuiltinModule) == "function"
      then process.asInstanceOf[js.Dynamic].getBuiltinModule("node:fs")
      else if js.typeOf(require) == "function" then require.asInstanceOf[js.Dynamic]("node:fs")
      else js.undefined
    if isObject(found) then found.asInstanceOf[NodeFs]
    else throw new Refused(unavailable)
end NodeFiles

/** The functions of the Node.js module `fs` that the adapter calls. */
@js.native
private[logging] trait NodeFs extends js.Object:
  def constants: NodeFsConstants = js.native
  def mkdirSync(path: String, options: js.Object): js.Any = js.native
  def lstatSync(path: String, options: js.Object): js.UndefOr[NodeStats] = js.native
  def fstatSync(fd: Int): NodeStats = js.native
  def fstatSync(fd: Int, options: js.Object): NodeStats = js.native
  def openSync(path: String, flags: Int): Int = js.native
  def openSync(path: String, flags: String): Int = js.native
  def writeSync(fd: Int, bytes: Int8Array, offset: Int, length: Int): Int = js.native
  def readSync(fd: Int, bytes: Int8Array, offset: Int, length: Int, position: Double): Int =
    js.native
  def closeSync(fd: Int): Unit = js.native
  def unlinkSync(path: String): Unit = js.native
  def readdirSync(path: String): js.Array[String] = js.native
end NodeFs

/** The open flags of `fs.constants`. Windows has no `O_NOFOLLOW`. */
@js.native
private[logging] trait NodeFsConstants extends js.Object:
  def O_RDONLY: Int = js.native
  def O_WRONLY: Int = js.native
  def O_CREAT: Int = js.native
  def O_APPEND: Int = js.native
  def O_NOFOLLOW: js.UndefOr[Int] = js.native
  def O_NONBLOCK: js.UndefOr[Int] = js.native

/** The result of `lstat` or `fstat`. The numbers of a result with the option `bigint` are of the
  * type `bigint`, so the adapter reads `dev` and `ino` only as a text.
  */
@js.native
private[logging] trait NodeStats extends js.Object:
  def isFile(): Boolean = js.native
  def isDirectory(): Boolean = js.native
  def isSymbolicLink(): Boolean = js.native
  def size: Double = js.native
  def dev: js.Any = js.native
  def ino: js.Any = js.native

/** The file system steps of the file writer on Node.js, for one writer.
  *
  * `makeDirectory` refuses a log directory that is a symbolic link, and remembers the device and
  * the file number of the directory. Each later step, and each write, checks that the path still
  * leads to that directory. The adapter checks each log entry with `lstat` and opens with
  * `O_NOFOLLOW` where available. Windows has no such flag, so a link substituted after the check
  * can be followed there, including during the tail read. Release deletes only a marker whose
  * bigint device and nonzero inode match the descriptor kept from the exclusive create.
  *
  * Each step calls the synchronous functions of `fs`, so a step is complete when it returns.
  *
  * @param load
  *   gives the module `fs`, or raises with the reason
  * @param windows
  *   true when the platform of the process is Windows
  */
final private class NodeFileIo(load: () => NodeFs, windows: () => Boolean)
    extends FileIo[LogDirectory]:
  import NodeFileIo.*

  private lazy val fs: NodeFs = load()

  private lazy val onWindows: Boolean = windows()

  private lazy val noFollow: Int = fs.constants.O_NOFOLLOW.getOrElse(0)

  private lazy val nonBlock: Int = fs.constants.O_NONBLOCK.getOrElse(0)

  private val known = new AtomicReference(Option.empty[Known])

  /** The error text of a failed step: the reason of a refusal, or the text of the error of Node.js,
    * as the pinned adapter gives it. A Windows path in the text has `/` separators.
    */
  private def describe(error: Throwable): String = error match
    case refused: Refused => refused.text
    case js.JavaScriptException(value) =>
      val shown = "" + value
      val text = if onWindows then shown.replace('\\', '/') else shown
      if text.isEmpty then "unknown error" else text
    case other =>
      val kind = other.getClass.getSimpleName
      Option(other.getMessage).filter(_.nonEmpty).fold(kind)(text => s"$kind: $text")

  private def attempt[A](body: => A): Result[String, A] < Sync =
    Sync.defer {
      try Result.succeed(body)
      catch case NonFatal(error) => Result.fail(describe(error))
    }

  /** The kind and the size of the entry at `path`, or none when no entry is there. A link is not
    * followed.
    */
  private def entry(path: String): Option[NodeStats] =
    fs.lstatSync(path, js.Dynamic.literal(throwIfNoEntry = false)).toOption

  /** The device and the file number of the directory at `path`, or none when the path leads to no
    * directory. A link to a directory is no directory here.
    */
  private def identity(path: String): Option[String] =
    fs.lstatSync(path, js.Dynamic.literal(throwIfNoEntry = false, bigint = true))
      .toOption
      .filter(_.isDirectory())
      .map(stats => s"${stats.dev}:${stats.ino}")

  /** The directory that `makeDirectory` verified. It fails when `directory` is another path or does
    * not lead to that directory any more.
    */
  private def verified(directory: LogDirectory): Known =
    val _ = fs
    known.get() match
      case Some(seen) if seen.configured == directory =>
        if !identity(directory.value).contains(seen.identity) then
          throw new Refused("logging directory changed")
        seen
      case _ => throw new Refused("the log directory was not created through this adapter")

  /** True when the text of `directory` is an absolute path of this platform: a drive or a share on
    * Windows, and a path from `/` on each other platform.
    */
  private def absoluteHere(directory: LogDirectory): Boolean =
    val text = directory.value
    if onWindows then text.startsWith("//") || (text.length >= 3 && text.charAt(1) == ':')
    else text.startsWith("/")

  def path(directory: LogDirectory): String = directory.value

  def path(directory: LogDirectory, entry: String): String =
    val text = directory.value
    if text.endsWith("/") then text + entry else s"$text/$entry"

  def makeDirectory(directory: LogDirectory): Result[String, Unit] < Async = attempt {
    known.get() match
      case Some(seen) if seen.configured != directory =>
        throw new Refused("this adapter serves another log directory")
      // The writer owns a file set in this directory: the directory must not change now.
      case Some(seen) if seen.owned =>
        val _ = verified(directory)
      case _ =>
        // The module is read first, so a runtime that has none gives that reason.
        val module = fs
        if !absoluteHere(directory) then
          throw new Refused("the log directory is not an absolute path of this platform")
        val _ = module.mkdirSync(directory.value, js.Dynamic.literal(recursive = true))
        if entry(directory.value).exists(_.isSymbolicLink()) then
          throw new Refused("symbolic log directory")
        identity(directory.value) match
          case Some(found) => known.set(Some(Known(directory, found, Holding.Free)))
          case None => throw new Refused("logging directory changed")
  }

  def takeOwnership(
      directory: LogDirectory,
      markerName: String
  ): Result[String, Ownership] < Async = attempt {
    val seen = verified(directory)
    if seen.owned then throw new Refused("this adapter serves one writer")
    val marker = path(directory, markerName)
    // `wx` creates the file only when no entry has the name, and follows no link.
    val created = fs.openSync(marker, "wx")
    // Keep the descriptor open: an unlinked inode must not be reused for a later marker.
    val ownedIdentity =
      try regularIdentity(fs.fstatSync(created, js.Dynamic.literal(bigint = true)))
      catch
        case NonFatal(error) =>
          fs.closeSync(created)
          throw error
    val claim = new Claim(created)
    known.set(Some(seen.copy(holding = Holding.Owned(claim))))
    new Ownership:
      // A missing or foreign marker ends this ownership. A real unlink failure keeps it.
      def release: Result[String, Unit] < Async = attempt {
        if known.get().exists(_.has(claim)) then
          val current = fs
            .lstatSync(marker, js.Dynamic.literal(throwIfNoEntry = false, bigint = true))
            .toOption
            .flatMap(regularIdentity)
          if ownedIdentity.nonEmpty && current == ownedIdentity then
            try fs.unlinkSync(marker)
            catch case js.JavaScriptException(error) if code(error) == "ENOENT" => ()
          val _ = known.getAndUpdate(_.map(_.without(claim)))
          // As the pinned exclusive create, a close error does not restore the marker.
          try fs.closeSync(claim.descriptor)
          catch case NonFatal(_) => ()
      }
    end new
  }

  /** Inode zero cannot prove ownership. Never delete a marker on that evidence. */
  private def regularIdentity(stats: NodeStats): Option[String] =
    Option.when(
      stats.isFile() && js.typeOf(stats.dev) == "bigint" &&
        js.typeOf(stats.ino) == "bigint" && s"${stats.ino}" != "0"
    )(s"${stats.dev}:${stats.ino}")

  private def regularOrMissing(file: String): Unit =
    if entry(file).exists(!_.isFile()) then throw new Refused("not a regular log file")

  /** A link can take the name between the kind check and either open. */
  private def openLog(file: String, flags: Int): Int =
    regularOrMissing(file)
    try fs.openSync(file, flags | noFollow | nonBlock)
    catch
      case js.JavaScriptException(error) if code(error) == "ELOOP" || code(error) == "EMLINK" =>
        throw new Refused("not a regular log file")

  /** True when the last byte of the `size` bytes of `file` is a line feed. */
  private def endsWithLineFeed(file: String, size: Double, output: Int): Boolean =
    val input = openLog(file, fs.constants.O_RDONLY)
    try
      val stats = fs.fstatSync(input, js.Dynamic.literal(bigint = true))
      if !stats.isFile() then throw new Refused("not a regular log file")
      val expected = regularIdentity(fs.fstatSync(output, js.Dynamic.literal(bigint = true)))
      if expected.isEmpty || regularIdentity(stats) != expected then
        throw new Refused("logging file changed")
      val tail = new Int8Array(1)
      fs.readSync(input, tail, 0, 1, size - 1) == 1 && tail(0) == '\n'.toByte
    finally fs.closeSync(input)

  def openAppend(
      directory: LogDirectory,
      name: LogFileName
  ): Result[String, OpenedFile] < Async = attempt {
    val _ = verified(directory)
    val file = path(directory, name.value)
    val output = openLog(file, fs.constants.O_WRONLY | fs.constants.O_APPEND | fs.constants.O_CREAT)
    try
      val stats = fs.fstatSync(output)
      if !stats.isFile() then throw new Refused("not a regular log file")
      val bytes = ByteCount.of(stats.size.toLong) match
        case Result.Success(count) => count
        case _ => throw new Refused(s"the file system gave the size ${stats.size}")
      OpenedFile(new Appender(directory, file, output), bytes)
    catch
      case NonFatal(error) =>
        try fs.closeSync(output)
        catch case NonFatal(_) => ()
        throw error
  }

  /** An open log file. Each write checks the directory first, so a record never goes to a file
    * below a directory that was replaced.
    */
  final private class Appender(directory: LogDirectory, file: String, output: Int) extends OpenFile:
    // two-state: the descriptor is open, or it was closed and must not be used again.
    private val open = new AtomicBoolean(true)

    private def usable(): Unit =
      if !open.get() then throw new Refused("the log file is closed")

    def wholeLines: Result[String, Boolean] < Async = attempt {
      usable()
      val _ = verified(directory)
      val size = fs.fstatSync(output).size
      size == 0.0 || endsWithLineFeed(file, size, output)
    }

    def write(text: String): Result[String, Unit] < Async = Sync.defer {
      val bytes = byteArray2Int8Array(Utf8.encode(text))
      val total = bytes.length
      // As the pinned adapter: a partial write names the bytes that the file has.
      def failed(reason: String, done: Int): Result[String, Unit] =
        Result.fail(if done > 0 then s"$reason (after $done bytes)" else reason)
      @tailrec def send(done: Int): Result[String, Unit] =
        if done >= total then Result.succeed(())
        else
          val step: Either[String, Int] =
            try
              val count = fs.writeSync(output, bytes, done, total - done)
              if count <= 0 then Left("short log write") else Right(count)
            catch case NonFatal(error) => Left(describe(error))
          step match
            case Right(count) => send(done + count)
            case Left(reason) => failed(reason, done)
      try
        usable()
        val _ = verified(directory)
        send(0)
      catch case NonFatal(error) => failed(describe(error), 0)
    }

    def close: Result[String, Unit] < Async = attempt {
      if open.compareAndSet(true, false) then fs.closeSync(output)
    }
  end Appender

  /** One entry of a listing, without following a link. An entry that disappeared while the listing
    * ran is left out, and an entry that cannot be inspected is not regular.
    */
  private def inspect(directory: LogDirectory, name: String): Option[ListedFile] =
    val other = ListedFile(name, ByteCount.zero, regular = false)
    try
      entry(path(directory, name)).map { stats =>
        if !stats.isFile() then other
        else
          ByteCount.of(stats.size.toLong) match
            case Result.Success(bytes) => ListedFile(name, bytes, regular = true)
            case _ => other
      }
    catch case NonFatal(_) => Some(other)

  def listDirectory(directory: LogDirectory): Result[String, Seq[ListedFile]] < Async = attempt {
    val _ = verified(directory)
    fs.readdirSync(directory.value).toVector.sorted.flatMap(inspect(directory, _))
  }

  def removeFile(directory: LogDirectory, name: LogFileName): Result[String, Unit] < Async =
    attempt {
      val _ = verified(directory)
      val file = path(directory, name.value)
      regularOrMissing(file)
      fs.unlinkSync(file)
    }
end NodeFileIo

private object NodeFileIo:
  /** What the adapter knows about the log directory of its writer.
    *
    * @param configured
    *   the directory that the writer gives to each step
    * @param identity
    *   the device and the file number of the directory when `makeDirectory` ran
    * @param holding
    *   what the writer owns in the directory
    */
  final case class Known(configured: LogDirectory, identity: String, holding: Holding):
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

  /** The code of an error of Node.js, such as `ELOOP`, or the empty text for a different value. */
  def code(error: Any): String =
    val value = error.asInstanceOf[js.Any]
    if js.typeOf(value) == "object" && (value.asInstanceOf[AnyRef] ne null) then
      "" + value.asInstanceOf[js.Dynamic].code
    else ""
end NodeFileIo
