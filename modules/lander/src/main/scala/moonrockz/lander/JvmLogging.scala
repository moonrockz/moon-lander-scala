package moonrockz.lander

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, SeekableByteChannel}
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.{SecureDirectoryStream, OpenOption}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kyo.{Result, Sync}
import moonrockz.lander.config.{ConfigError, ConfigNode, DecodeError, DecodePath}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*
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

  def outputs(settings: LoggingSettings[Path], machine: Boolean): Vector[Destination] =
    val console = settings.console.filterNot(c => machine && c.stream == Stream.Stderr).map { c =>
      val out = if c.stream == Stream.Stderr then System.err else System.out
      val color = c.theme == Theme.Literate && (c.color match
        case Color.Always => true
        case Color.Never => false
        case Color.Auto =>
          System.console() != null && System.console().isTerminal &&
          c.stream == Stream.Stdout && !sys.env.get("TERM").contains("dumb") && !sys.env
            .get("NO_COLOR")
            .exists(_.nonEmpty))
      Destination(
        SinkName.console,
        r => Format.text(r, c.context, color),
        (_, text) =>
          Sync.defer {
            out.write(text.getBytes(UTF_8))
            out.flush()
            if out.checkError() then throw new IOException("console write failed")
          },
        rules = c.filter
      )
    }
    console.toVector ++ settings.files.map(file)
  end outputs

  def file(settings: FileSettings[Path]): Destination =
    fileWithRetention(settings, None)

  private[lander] def fileWithRetention(
      settings: FileSettings[Path],
      delete: Option[Path => Unit]
  ): Destination =
    val writer = new RollingWriter(settings, delete)
    Destination(
      settings.name,
      r =>
        settings.format match
          case FileFormat.Text => Format.text(r, settings.context)
          case FileFormat.JsonLines => Format.json(r, settings.properties)
      ,
      (record, text) => Sync.defer(writer.write(record, text.getBytes(UTF_8))),
      () => Sync.defer(writer.close()),
      settings.filter,
      () => Sync.defer(writer.retain())
    )
  end fileWithRetention
end JvmLogging

/** Only the session writer calls these methods. The marker persists across restarts. */
private object Markers:
  // POSIX releases process-wide locks when *any* descriptor for that inode closes.
  // Reject a second local claimant before opening even a temporary descriptor.
  private val held = scala.collection.mutable.Set.empty[Path]
  def acquire(path: Path): FileChannel = synchronized {
    if held.contains(path) || (Files.exists(path) && held.exists(p => Files.isSameFile(p, path)))
    then throw new IOException("file set already owned")
    val channel = FileChannel.open(
      path,
      StandardOpenOption.CREATE,
      StandardOpenOption.WRITE,
      LinkOption.NOFOLLOW_LINKS
    )
    try
      if channel.tryLock() == null then throw new IOException("file set already owned")
      held += path
      channel
    catch
      case scala.util.control.NonFatal(error) =>
        channel.close()
        throw error
  }
  def release(path: Path, channel: FileChannel): Unit = synchronized {
    try channel.close()
    finally held -= path
  }
end Markers

final private class RollingWriter(settings: FileSettings[Path], delete: Option[Path => Unit]):
  import StandardOpenOption.*
  import LinkOption.NOFOLLOW_LINKS
  private lazy val directory = settings.directory.toRealPath()
  private lazy val marker = directory.resolve(s"$stem.$ext.lock")
  private var directoryKey = Option.empty[Object]
  private var handle = Option.empty[SecureDirectoryStream[Path]]
  private var needsRetention = false
  private def key() = Option(
    Files.readAttributes(directory, classOf[BasicFileAttributes], NOFOLLOW_LINKS).fileKey()
  )
  private def verify(): Unit =
    if !Files.isDirectory(directory, NOFOLLOW_LINKS) || key() != directoryKey || settings.directory
        .toRealPath() != directory
    then throw new IOException("logging directory changed")
  private val stem = settings.stem.value
  private val ext = settings.format.extension
  private val dated = settings.rolling != Rolling.Size
  private val pattern =
    (stem + (if dated then "-([0-9]{8})" else "()") + "(?:_([0-9]{3,10}))?\\." + ext).r
  private case class Part(day: String, index: Int):
    def path: Path =
      val date = if dated then "-" + day else ""
      val suffix =
        if index == 0 then "" else "_" + String.format(Locale.ROOT, "%03d", Int.box(index))
      directory.resolve(stem + date + suffix + "." + ext)
    def next: Part = copy(index = Math.incrementExact(index))

  private var owner = Option.empty[FileChannel]
  private var active = Option.empty[(Part, SeekableByteChannel)]

  private def existing(): Vector[Part] = Using.resource(Files.list(directory)) { files =>
    files.iterator.asScala
      .filter(p => Files.isRegularFile(p, NOFOLLOW_LINKS))
      .flatMap { file =>
        file.getFileName.toString match
          case pattern(day, suffix)
              if !dated || (day >= "19700101" && Try(
                LocalDate.parse(day, DateTimeFormatter.BASIC_ISO_DATE)
              ).isSuccess) =>
            Option(suffix)
              .fold(Option(0))(_.toIntOption)
              .map(n => Part(day, n))
              .filter(_.path == file)
          case _ => None
      }
      .toVector
      .sortBy(p => (p.day, p.index))
  }
  private def acquire(): Unit =
    val _ = Files.createDirectories(settings.directory)
    if Files.isSymbolicLink(settings.directory) then throw new IOException("symbolic log directory")
    directoryKey = key()
    val ds = Files.newDirectoryStream(directory)
    ds match
      case secure: SecureDirectoryStream[Path] => handle = Some(secure)
      case _ => ds.close()
    verify()
    owner = Some(Markers.acquire(marker))
    verify()

  private def replace(part: Part): SeekableByteChannel =
    verify()
    val path = part.path
    if Files.exists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS) then
      throw new IOException("not a regular log file")
    val channel = handle match
      case Some(ds) =>
        ds.newByteChannel(
          path.getFileName,
          Set[OpenOption](CREATE, WRITE, APPEND, NOFOLLOW_LINKS).asJava
        )
      case None => FileChannel.open(path, CREATE, WRITE, APPEND, NOFOLLOW_LINKS)
    val previous = active
    active = Some(part -> channel)
    previous.foreach(_._2.close())
    needsRetention = true
    channel
  end replace

  // Prune only after a complete write to the final replacement, including on restart.
  def retain(): Unit = if needsRetention then
    needsRetention = false
    verify()
    settings.retained.foreach { keep =>
      existing().dropRight(keep).filterNot(p => active.exists(_._1 == p)).foreach { old =>
        verify()
        if Files.isRegularFile(old.path, NOFOLLOW_LINKS) then
          delete match
            case Some(remove) => remove(old.path)
            case None =>
              handle match
                case Some(ds) => ds.deleteFile(old.path.getFileName)
                case None => Files.delete(old.path)
      }
    }

  private def incomplete(path: Path, size: Long): Boolean =
    val input = handle match
      case Some(ds) =>
        ds.newByteChannel(path.getFileName, Set[OpenOption](READ, NOFOLLOW_LINKS).asJava)
      case None => FileChannel.open(path, READ, NOFOLLOW_LINKS)
    Using.resource(input) { channel =>
      val tail = ByteBuffer.allocate(1)
      val _ = channel.position(size - 1)
      channel.read(tail) != 1 || tail.get(0) != '\n'.toByte
    }

  def write(record: LogRecord, bytes: Array[Byte]): Unit =
    if owner.isEmpty then acquire()
    verify()
    val day = if dated then record.utc.take(10).replace("-", "") else ""
    if dated && (day.length != 8 || day < "19700101" || !day.forall(_.isDigit)) then
      throw new IOException("date outside log range")
    val last = active.map(_._1).orElse(existing().lastOption)
    val part = last.filter(_.day >= day).getOrElse(Part(day, 0))
    val current = active.filter(_._1 == part).map(_._2)
    val size =
      current.fold(if Files.isRegularFile(part.path, NOFOLLOW_LINKS) then Files.size(part.path)
      else 0L)(_.size())
    val tooLarge = settings.rolling != Rolling.Daily && size > settings.maxBytes - bytes.length
    val output =
      if size > 0 && (tooLarge || (current.isEmpty && settings.format == FileFormat.JsonLines && incomplete(
          part.path,
          size
        )))
      then replace(part.next)
      else current.getOrElse(replace(part))
    val buffer = ByteBuffer.wrap(bytes)
    while buffer.hasRemaining do
      if output.write(buffer) <= 0 then throw new IOException("short log write")
  end write
  def close(): Unit =
    try active.foreach(_._2.close())
    finally
      try owner.foreach(c => Markers.release(marker, c))
      finally handle.foreach(_.close())
end RollingWriter
