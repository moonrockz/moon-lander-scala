package moonrockz.lander.logging

import kyo.Result
import moonrockz.lander.config.{ConfigDecoder, ConfigError, ConfigNode, Value}
import moonrockz.lander.core.TimeLimit
import scala.util.boundary
import scala.util.boundary.break

opaque type Stem = String
object Stem:
  enum Invalid:
    case Syntax, Reserved, NumericSuffix
  def parse(s: String): Result[Invalid, Stem] =
    if s.length > 64 || !s.matches("[A-Za-z][A-Za-z0-9_-]*") then Result.fail(Invalid.Syntax)
    else if s.toUpperCase(java.util.Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]") then
      Result.fail(Invalid.Reserved)
    else if s.matches(".*[-_][0-9]+") then Result.fail(Invalid.NumericSuffix)
    else Result.succeed(s)
  extension (s: Stem) def value: String = s

enum Stream:
  case Stderr, Stdout
enum Rolling:
  case Daily, Size, DailyAndSize
enum FileFormat(val extension: String):
  case Text extends FileFormat("log")
  case JsonLines extends FileFormat("jsonl")
final case class ConsoleSettings(
    stream: Stream = Stream.Stderr,
    color: Color = Color.Auto,
    theme: Theme = Theme.Literate,
    context: Boolean = false,
    filter: Option[FilterRules] = None
)
final case class FileSettings[P] private[logging] (
    name: SinkName,
    directory: P,
    stem: Stem,
    format: FileFormat,
    properties: JsonProperties,
    rolling: Rolling,
    maxBytes: Long,
    retained: Option[Int],
    context: Boolean,
    filter: Option[FilterRules]
)
final case class LoggingSettings[P] private (
    rules: FilterRules,
    limits: Limits,
    console: Option[ConsoleSettings],
    files: Vector[FileSettings[P]]
)
object LoggingSettings:
  /** Resolve directory text against the caller's explicit base. Binding never opens a file. */
  def bind[P](section: Option[ConfigNode])(
      resolve: String => Option[P]
  ): Result[ConfigError, LoggingSettings[P]] = boundary:
    final case class Cursor(path: String, node: Option[ConfigNode]):
      def child(name: String): Cursor = Cursor(path + "." + name, node.flatMap(_.fields.get(name)))
      def invalid(reason: String): Nothing =
        val origin = node.toVector.flatMap(_.sources).map(_.label).mkString(", ")
        break(
          Result.fail(
            ConfigError.Control(if origin.isEmpty then "logging" else origin, path, reason)
          )
        )
      def table(keys: String*): Vector[String] =
        node.foreach { n =>
          n.value match
            case Value.Table(_) => ()
            case _ => invalid("expected table")
        }
        val names = node.toVector.flatMap(_.fields.keys).sorted
        if keys.nonEmpty then
          names.filterNot(keys.contains).foreach(k => child(k).invalid("unknown key"))
        names
      def as[A: ConfigDecoder](default: => A): A = node match
        case None => default
        case Some(n) =>
          ConfigDecoder[A].decode(n) match
            case Result.Success(v) => v
            case Result.Failure(e) => invalid(e.rule)
            case Result.Panic(_) => invalid("decode failed")
      def positive(default: Long): Long =
        val n = as[Long](default)
        if n <= 0 then invalid("expected positive count") else n
      def count(default: Int): Int =
        val n = positive(default.toLong)
        if n > Int.MaxValue then invalid("count too large") else n.toInt
      def choice[A](default: A, options: (String, A)*): A =
        if node.isEmpty then default
        else
          val raw = as[String]("")
          options.find(_._1.equalsIgnoreCase(raw)).map(_._2).getOrElse(invalid("invalid option"))
      def level(default: LevelFilter): LevelFilter =
        choice(
          default,
          (Level.values.toVector.map(l =>
            l.toString -> LevelFilter.AtLeast(l)
          ) :+ ("Off" -> LevelFilter.Off))*
        )
      def filter(default: LevelFilter): Option[FilterRules] =
        val levelNode = child("level")
        val categories = child("categories")
        Option.when(levelNode.node.nonEmpty || categories.node.nonEmpty) {
          val entries = categories.table().map { key =>
            val entry = categories.child(key)
            val prefix =
              CategoryPrefix.parse(key).getOrElse(entry.invalid("invalid category prefix"))
            prefix -> entry.level(default)
          }
          FilterRules(levelNode.level(default), entries.toMap)
        }
    end Cursor

    val root = Cursor("logging", section)
    root.table("level", "categories", "console", "include_context", "queue", "files")
    val rules = root.filter(FilterRules().default).getOrElse(FilterRules())
    val context = root.child("include_context").as(false)
    val q = root.child("queue")
    q.table("max_events", "max_bytes", "max_record_bytes", "drain_limit")
    val standard = Limits.standard
    val deadline = q.child("drain_limit")
    val limits = Limits
      .create(
        q.child("max_events").count(standard.events),
        q.child("max_bytes").positive(standard.bytes),
        q.child("max_record_bytes").positive(standard.record),
        if deadline.node.isDefined then
          deadline.as[TimeLimit](deadline.invalid("missing timeout")).toKyoDuration
        else standard.deadline
      )
      .getOrElse(q.child("max_record_bytes").invalid("record limit exceeds queue capacity"))

    val c = root.child("console")
    c.table("enabled", "level", "categories", "include_context", "stream", "color", "theme")
    val console = Option.when(c.child("enabled").as(true)) {
      ConsoleSettings(
        c.child("stream")
          .choice(
            Stream.Stderr,
            "stderr" -> Stream.Stderr,
            "stdout" -> Stream.Stdout,
            "standard_error" -> Stream.Stderr,
            "standard_output" -> Stream.Stdout,
            "standarderror" -> Stream.Stderr,
            "standardoutput" -> Stream.Stdout
          ),
        c.child("color").choice(Color.Auto, Color.values.toVector.map(v => v.toString -> v)*),
        c.child("theme")
          .choice(Theme.Literate, "plain" -> Theme.Plain, "literate" -> Theme.Literate),
        c.child("include_context").as(context),
        c.filter(rules.default)
      )
    }
    val group = root.child("files")
    val seen = scala.collection.mutable.Set.empty[(P, Stem, FileFormat)]
    val files = group.table().flatMap { id =>
      val f = group.child(id)
      f.table(
        "enabled",
        "directory",
        "stem",
        "format",
        "json_properties",
        "rolling",
        "max_bytes",
        "retain_files",
        "level",
        "categories",
        "include_context"
      )
      Option.when(f.child("enabled").as(true)) {
        val dir = f.child("directory")
        val text = dir.as[String](f.invalid("missing directory"))
        val directory = if text.isEmpty then dir.invalid("empty directory")
        else resolve(text).getOrElse(dir.invalid("invalid directory"))
        val key = f.child("stem")
        val stem = Stem
          .parse(key.as(id))
          .getOrElse((if key.node.isDefined then key else f).invalid("invalid file stem"))
        val format = f
          .child("format")
          .choice(
            FileFormat.Text,
            "text" -> FileFormat.Text,
            "jsonl" -> FileFormat.JsonLines,
            "json_lines" -> FileFormat.JsonLines,
            "jsonlines" -> FileFormat.JsonLines
          )
        if !seen.add((directory, stem, format)) then f.invalid("duplicate log file set")
        val keep = f.child("retain_files")
        val retained = keep.node.map(_.value) match
          case Some(Value.Text(s)) if s.equalsIgnoreCase("all") => None
          case _ => Some(keep.count(31))
        val name = SinkName.parse(id).getOrElse(f.invalid("invalid file id"))
        FileSettings(
          SinkName.file(name),
          directory,
          stem,
          format,
          f.child("json_properties")
            .choice(
              JsonProperties.OrderedArray,
              "named_object" -> JsonProperties.NamedObject,
              "namedobject" -> JsonProperties.NamedObject,
              "ordered_array" -> JsonProperties.OrderedArray,
              "orderedarray" -> JsonProperties.OrderedArray
            ),
          f.child("rolling")
            .choice(
              Rolling.DailyAndSize,
              "daily" -> Rolling.Daily,
              "size" -> Rolling.Size,
              "daily_and_size" -> Rolling.DailyAndSize,
              "dailyandsize" -> Rolling.DailyAndSize
            ),
          f.child("max_bytes").positive(10485760),
          retained,
          f.child("include_context").as(context),
          f.filter(rules.default)
        )
      }
    }
    Result.succeed(new LoggingSettings(rules, limits, console, files))
end LoggingSettings
