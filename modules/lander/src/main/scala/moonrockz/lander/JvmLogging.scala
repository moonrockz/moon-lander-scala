package moonrockz.lander

import java.io.{IOException, PrintStream}
import java.nio.channels.{FileChannel, SeekableByteChannel}
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.{
  Files,
  LinkOption,
  NoSuchFileException,
  OpenOption,
  Path,
  SecureDirectoryStream,
  StandardOpenOption
}
import java.nio.{ByteBuffer, CharBuffer}
import java.util.concurrent.atomic.AtomicReference
import kyo.{Async, Result, Sync, <}
import moonrockz.lander.config.{ConfigError, ConfigNode, DecodeError, DecodePath}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*
import scala.util.control.{NoStackTrace, NonFatal}
import scala.util.{Try, Using}

object JvmLogging:
  /** Bind the logging section for the JVM. A relative directory resolves below `base` with the
    * portable rules of `LogDirectory`, and each directory becomes a `Path`. A directory that is not
    * absolute on this platform fails at its `directory` key: a drive form on a POSIX platform, or a
    * POSIX form with no drive on Windows.
    */
  def bind(
      section: Option[ConfigNode],
      base: Path,
      path: DecodePath = LoggingSettings.defaultPath,
      defaults: LoggingSettings[Path] = LoggingSettings.standard[Path],
      unknown: UnknownKeys = UnknownKeys.Reject
  ): Result[ConfigError, LoggingSettings[Path]] =
    AbsolutePath.parse(base.toAbsolutePath.toString) match
      case Result.Success(root) =>
        LoggingSettings.bind(section, root, path, defaults, unknown)(directory =>
          Try(Path.of(directory.value)).toOption.filter(_.isAbsolute)
        )
      case _ =>
        Result.fail(
          ConfigError.DecodeAt(
            path,
            DecodeError("the base directory is not an absolute path"),
            Vector.empty
          )
        )

  /** The destinations of `settings` on the console and the file system of the JVM.
    *
    * @param machine
    *   true when the program writes machine output, which leaves out a console on standard error
    */
  def outputs(settings: LoggingSettings[Path], machine: Boolean): Vector[Destination] =
    val shown = settings.withConsole(
      settings.console.filterNot(c => machine && c.stream == Stream.Stderr)
    )
    LoggingOutputs.of(shown, consoleIo, () => fileIo())

  /** The console of the JVM: `System.out` and `System.err` at the time of each write. */
  val consoleIo: ConsoleIo = new JvmConsoleIo(() => System.out, () => System.err)

  /** As `consoleIo`, with the streams of a test. */
  private[lander] def consoleIo(out: PrintStream, err: PrintStream): ConsoleIo =
    new JvmConsoleIo(() => out, () => err)

  /** The destination of one file set: the portable file writer on the file system of the JVM. */
  def file(settings: FileSettings[Path]): Destination =
    FileOutput.destination(settings, fileIo())

  /** A new file system port of the JVM. The value remembers the directory that it verified, so one
    * value serves one writer: it refuses a second log directory, and a second ownership while it
    * has one.
    */
  def fileIo(): FileIo[Path] = new JvmFileIo(None)

  /** As `fileIo()`, with a replacement for the marker close in a test. */
  private[lander] def fileIo(closeMarker: FileChannel => Unit): FileIo[Path] =
    new JvmFileIo(None, closeMarker)

  /** As `file`, with `delete` in place of the deletion of an old file. */
  private[lander] def fileWithRetention(
      settings: FileSettings[Path],
      delete: Option[Path => Unit]
  ): Destination =
    FileOutput.destination(settings, new JvmFileIo(delete))
end JvmLogging

final private class JvmConsoleIo(stdout: () => PrintStream, stderr: () => PrintStream)
    extends ConsoleIo:
  /** Java tells about a terminal for standard input and output together, and never for standard
    * error.
    */
  def terminal(stream: Stream): TerminalCapability = stream match
    case Stream.Stderr => TerminalCapability.Unknown
    case Stream.Stdout =>
      if Option(System.console()).exists(_.isTerminal) then TerminalCapability.ColorTerminal
      else TerminalCapability.Unknown

  def hint: ColorHint = ColorHint.of(sys.env.get)

  // `PrintStream` keeps the failure of a write and gives no reason. Its lock covers one write.
  def write(stream: Stream, text: String): Result[String, Unit] < Async = Sync.defer {
    val out = stream match
      case Stream.Stderr => stderr()
      case Stream.Stdout => stdout()
    val bytes = JvmFileIo.encode(text)
    out.write(bytes.array, bytes.arrayOffset + bytes.position(), bytes.remaining())
    out.flush()
    if out.checkError() then Result.fail("the stream reports an error") else Result.succeed(())
  }
end JvmConsoleIo

/** A step that the adapter refuses, with the reason as the error text of the step. */
final private class Refused(val text: String) extends Exception(text) with NoStackTrace

/** The marker files that this process has locked. The marker persists across restarts. */
private object Markers:
  // POSIX releases process-wide locks when *any* descriptor for that inode closes.
  // Reject a second local claimant before opening even a temporary descriptor.
  private val held = scala.collection.mutable.Set.empty[Path]
  def acquire(path: Path): FileChannel = synchronized {
    if held.contains(path) || (Files.exists(path) && held.exists(same(_, path)))
    then throw new Refused("another writer has the lock")
    val channel = FileChannel.open(
      path,
      StandardOpenOption.CREATE,
      StandardOpenOption.WRITE,
      LinkOption.NOFOLLOW_LINKS
    )
    try
      if channel.tryLock() == null then throw new Refused("another writer has the lock")
      held += path
      channel
    catch
      case NonFatal(error) =>
        channel.close()
        throw error
  }
  // A held marker whose file was deleted is no file of this claimant, and it must not stop the
  // writers of other file sets.
  private def same(held: Path, path: Path): Boolean =
    try Files.isSameFile(held, path)
    catch case _: IOException => false
  def release(path: Path, channel: FileChannel, close: FileChannel => Unit = _.close()): Unit =
    synchronized {
      try close(channel)
      finally held -= path
    }
end Markers

/** The file system steps of the file writer on the JVM, for one writer.
  *
  * `makeDirectory` refuses a log directory that is a symbolic link, and remembers the real path and
  * the file key of the directory. Each later step, and each write, checks that the directory is
  * still that directory. While the writer owns a file set, the adapter opens and deletes files
  * through a handle of the directory when the platform has `SecureDirectoryStream`. No step follows
  * a link. The ownership is a lock of the operating system on the marker file, together with a list
  * of the markers of this process. The marker file stays after the release.
  *
  * @param delete
  *   a deletion of an old file for a test, in place of the deletion of the file system
  * @param closeMarker
  *   closes the channel of the ownership marker
  */
final private class JvmFileIo(
    delete: Option[Path => Unit],
    closeMarker: FileChannel => Unit = _.close()
) extends FileIo[Path]:
  import JvmFileIo.*
  import LinkOption.NOFOLLOW_LINKS
  import StandardOpenOption.*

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

  /** The directory that `makeDirectory` verified. It fails when `directory` is another path or does
    * not lead to that directory any more.
    */
  private def verified(directory: Path): Known =
    known.get() match
      case Some(seen) if seen.configured == directory =>
        if !Files.isDirectory(seen.real, NOFOLLOW_LINKS) || key(seen.real) != seen.key ||
          directory.toRealPath() != seen.real
        then throw new Refused("logging directory changed")
        seen
      case _ => throw new Refused("the log directory was not created through this adapter")

  def path(directory: Path): String = directory.toString

  def path(directory: Path, entry: String): String = directory.resolve(entry).toString

  def makeDirectory(directory: Path): Result[String, Unit] < Async = exclusive {
    known.get() match
      case Some(seen) if seen.configured != directory =>
        throw new Refused("this adapter serves another log directory")
      // The writer owns a file set in this directory: the directory must not change now.
      case Some(seen) if seen.owned =>
        val _ = verified(directory)
      case _ =>
        val _ = Files.createDirectories(directory)
        if Files.isSymbolicLink(directory) then throw new Refused("symbolic log directory")
        val real = directory.toRealPath()
        known.set(Some(Known(directory, real, key(real), Holding.Free)))
        val _ = verified(directory)
  }

  def takeOwnership(directory: Path, markerName: String): Result[String, Ownership] < Async =
    exclusive {
      val seen = verified(directory)
      if seen.owned then throw new Refused("this adapter serves one writer")
      val marker = seen.real.resolve(markerName)
      val channel = Markers.acquire(marker)
      try
        val stream = Files.newDirectoryStream(seen.real)
        val secure = stream match
          case handle: SecureDirectoryStream[Path] => Some(handle)
          case _ =>
            stream.close()
            None
        try
          val _ = verified(directory)
        catch
          case NonFatal(error) =>
            secure.foreach(_.close())
            throw error
        val claim = new Claim(marker, channel, secure)
        known.set(Some(seen.copy(holding = Holding.Owned(claim))))
        new Ownership:
          // The close of the channel releases the lock also when it reports an error. The marker
          // entry and the directory handle go in each case, and a later release succeeds.
          def release: Result[String, Unit] < Async = attempt {
            if known.getAndUpdate(_.map(_.without(claim))).exists(_.has(claim)) then
              try Markers.release(claim.marker, claim.channel, closeMarker)
              finally claim.secure.foreach(_.close())
          }
      catch
        case NonFatal(error) =>
          Markers.release(marker, channel)
          throw error
      end try
    }

  private def channel(seen: Known, file: Path, options: OpenOption*): SeekableByteChannel =
    seen.secure match
      case Some(handle) => handle.newByteChannel(file.getFileName, options.toSet.asJava)
      case None => FileChannel.open(file, options*)

  /** True when the last byte of the `size` bytes of `file` is a line feed. */
  private def endsWithLineFeed(seen: Known, file: Path, size: Long): Boolean =
    Using.resource(channel(seen, file, READ, NOFOLLOW_LINKS)) { input =>
      val tail = ByteBuffer.allocate(1)
      val _ = input.position(size - 1)
      input.read(tail) == 1 && tail.get(0) == '\n'.toByte
    }

  private def regularOrMissing(file: Path): Unit =
    if Files.exists(file, NOFOLLOW_LINKS) && !Files.isRegularFile(file, NOFOLLOW_LINKS) then
      throw new Refused("not a regular log file")

  def openAppend(directory: Path, name: LogFileName): Result[String, OpenedFile] < Async = attempt {
    val seen = verified(directory)
    val file = seen.real.resolve(name.value)
    regularOrMissing(file)
    val output = channel(seen, file, CREATE, WRITE, APPEND, NOFOLLOW_LINKS)
    try
      val size = output.size()
      val bytes = ByteCount.of(size) match
        case Result.Success(count) => count
        case _ => throw new Refused(s"the file system gave the size $size")
      OpenedFile(new Appender(directory, file, output), bytes)
    catch
      case NonFatal(error) =>
        output.close()
        throw error
  }

  /** An open log file. Each write checks the directory first, so a record never goes to a file
    * below a directory that was replaced.
    */
  final private class Appender(directory: Path, file: Path, output: SeekableByteChannel)
      extends OpenFile:
    def wholeLines: Result[String, Boolean] < Async = attempt {
      val seen = verified(directory)
      val size = output.size()
      size == 0L || endsWithLineFeed(seen, file, size)
    }

    def write(text: String): Result[String, Unit] < Async = Sync.defer {
      val buffer = encode(text)
      val total = buffer.remaining()
      try
        val _ = verified(directory)
        while buffer.hasRemaining do
          if output.write(buffer) <= 0 then throw new Refused("short log write")
        Result.succeed(())
      catch
        case NonFatal(error) =>
          // As the Node.js adapter upstream: a partial write names the bytes that the file has.
          val done = total - buffer.remaining()
          Result.fail(if done > 0 then s"${describe(error)} (after $done bytes)"
          else describe(error))
    }

    def close: Result[String, Unit] < Async = attempt(output.close())
  end Appender

  def listDirectory(directory: Path): Result[String, Seq[ListedFile]] < Async = attempt {
    val seen = verified(directory)
    Using
      .resource(Files.list(seen.real))(_.iterator.asScala.flatMap(inspect).toVector)
      .sortBy(_.name)
  }

  def removeFile(directory: Path, name: LogFileName): Result[String, Unit] < Async = attempt {
    val seen = verified(directory)
    val file = seen.real.resolve(name.value)
    regularOrMissing(file)
    delete match
      case Some(remove) => remove(file)
      case None =>
        seen.secure match
          case Some(handle) => handle.deleteFile(file.getFileName)
          case None => Files.delete(file)
  }
end JvmFileIo

private object JvmFileIo:
  /** What the adapter knows about the log directory of its writer.
    *
    * @param configured
    *   the path that the writer gives to each step
    * @param real
    *   the real path of the directory when `makeDirectory` ran
    * @param key
    *   the file key of the directory then, or none on a platform that has no file key
    * @param holding
    *   what the writer owns in the directory
    */
  final case class Known(
      configured: Path,
      real: Path,
      key: Option[Object],
      holding: Holding
  ):
    def owned: Boolean = holding match
      case Holding.Owned(_) => true
      case Holding.Free => false

    /** The handle of the directory, while the writer owns a file set and the platform has one. */
    def secure: Option[SecureDirectoryStream[Path]] = holding match
      case Holding.Owned(claim) => claim.secure
      case Holding.Free => None

    def has(claim: Claim): Boolean = holding match
      case Holding.Owned(own) => own eq claim
      case Holding.Free => false

    /** The directory after the release of `claim`. A later claim of the same writer stays. */
    def without(claim: Claim): Known = if has(claim) then copy(holding = Holding.Free) else this
  end Known

  /** What one ownership has open: the locked marker, and the handle of the directory on a platform
    * that has one. Two claims are the same only when they are one object.
    */
  final class Claim(
      val marker: Path,
      val channel: FileChannel,
      val secure: Option[SecureDirectoryStream[Path]]
  )

  enum Holding:
    case Free
    case Owned(claim: Claim)

  def key(directory: Path): Option[Object] = Option(
    Files
      .readAttributes(directory, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      .fileKey()
  )

  /** The error text of a failed step: the reason of a refusal, or the class and the message of an
    * exception of the file system.
    */
  def describe(error: Throwable): String = error match
    case refused: Refused => refused.text
    case other =>
      val kind = other.getClass.getSimpleName
      Option(other.getMessage).filter(_.nonEmpty).fold(kind)(text => s"$kind: $text")

  /** The UTF-8 bytes of `text`. Half of a surrogate pair is written as U+FFFD, which has three
    * bytes, so the file grows by the number of bytes that `ByteCount.ofText` counts.
    */
  def encode(text: String): ByteBuffer =
    UTF_8
      .newEncoder()
      .onMalformedInput(CodingErrorAction.REPLACE)
      .onUnmappableCharacter(CodingErrorAction.REPLACE)
      .replaceWith(Array(0xef.toByte, 0xbf.toByte, 0xbd.toByte))
      .encode(CharBuffer.wrap(text))

  /** One entry of a listing, without following a link. An entry that disappeared while the listing
    * ran is left out, and an entry that cannot be inspected is not regular.
    */
  def inspect(entry: Path): Option[ListedFile] =
    val name = entry.getFileName.toString
    try
      val attributes =
        Files.readAttributes(entry, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val size =
        if attributes.isRegularFile then ByteCount.of(attributes.size()) else Result.fail(())
      size match
        case Result.Success(bytes) => Some(ListedFile(name, bytes, regular = true))
        case _ => Some(ListedFile(name, ByteCount.zero, regular = false))
    catch
      case _: NoSuchFileException => None
      case _: IOException => Some(ListedFile(name, ByteCount.zero, regular = false))
end JvmFileIo
