package moonrockz.lander

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kyo.{Result, Sync}
import moonrockz.lander.config.{ConfigError, ConfigNode}
import moonrockz.lander.logging.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

object JvmLogging:
  def bind(section: Option[ConfigNode], base: Path): Result[ConfigError, LoggingSettings[Path]] =
    LoggingSettings.bind(section)(s =>
      Try(base.resolve(s).normalize()).toOption.filter(_.isAbsolute)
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
        "console",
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
    val writer = new RollingWriter(settings)
    Destination(
      settings.stem.value,
      r =>
        settings.format match
          case FileFormat.Text => Format.text(r, settings.context)
          case FileFormat.JsonLines => Format.json(r, settings.properties)
      ,
      (record, text) => Sync.defer(writer.write(record, text.getBytes(UTF_8))),
      () => Sync.defer(writer.close()),
      settings.filter
    )
end JvmLogging

/** Only the session writer calls these methods. The marker persists across restarts. */
final private class RollingWriter(settings: FileSettings[Path]):
  import StandardOpenOption.*
  import LinkOption.NOFOLLOW_LINKS
  private val directory = settings.directory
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
  private var active = Option.empty[(Part, FileChannel)]

  private def existing(): Vector[Part] = Using.resource(Files.list(directory)) { files =>
    files.iterator.asScala
      .filter(p => Files.isRegularFile(p, NOFOLLOW_LINKS))
      .flatMap { file =>
        file.getFileName.toString match
          case pattern(day, suffix)
              if !dated || Try(LocalDate.parse(day, DateTimeFormatter.BASIC_ISO_DATE)).isSuccess =>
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
    val _ = Files.createDirectories(directory)
    val channel =
      FileChannel.open(directory.resolve(s"$stem.$ext.lock"), CREATE, WRITE, NOFOLLOW_LINKS)
    try
      if channel.tryLock() == null then throw new IOException("log file set in use")
      owner = Some(channel)
    finally if owner.isEmpty then channel.close()

  private def replace(part: Part): FileChannel =
    val path = part.path
    if Files.exists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS) then
      throw new IOException("not a regular log file")
    val channel = FileChannel.open(path, CREATE, WRITE, APPEND, NOFOLLOW_LINKS)
    val previous = active
    active = Some(part -> channel)
    previous.foreach(_._2.close())
    settings.retained.foreach { keep =>
      existing().dropRight(keep).filterNot(_ == part).foreach { old =>
        if Files.isRegularFile(old.path, NOFOLLOW_LINKS) then Files.delete(old.path)
      }
    }
    channel

  def write(record: LogRecord, bytes: Array[Byte]): Unit =
    if owner.isEmpty then acquire()
    val day = if dated then record.utc.take(10).replace("-", "") else ""
    val last = active.map(_._1).orElse(existing().lastOption)
    val part = last.filter(_.day >= day).getOrElse(Part(day, 0))
    val channel = active.filter(_._1 == part).map(_._2).getOrElse(replace(part))
    val size = channel.size()
    val output =
      if settings.rolling != Rolling.Daily && size > 0 && size > settings.maxBytes - bytes.length
      then replace(part.next)
      else channel
    val buffer = ByteBuffer.wrap(bytes)
    while buffer.hasRemaining do
      if output.write(buffer) <= 0 then throw new IOException("short log write")
  def close(): Unit =
    try active.foreach(_._2.close())
    finally owner.foreach(_.close())
end RollingWriter
