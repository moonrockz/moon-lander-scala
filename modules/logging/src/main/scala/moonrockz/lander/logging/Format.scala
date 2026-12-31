package moonrockz.lander.logging

import kyo.Instant

enum JsonProperties:
  case OrderedArray, NamedObject

enum Theme:
  case Plain, Literate

/** When the console writes ANSI styles. */
enum Color:
  /** Only when the stream is a terminal that shows colors and the environment is not against it. */
  case Auto

  /** Always, by explicit request. */
  case Always

  case Never

  /** True when a console with this mode writes styles. */
  def styles(terminal: TerminalCapability, hint: ColorHint): Boolean = this match
    case Always => true
    case Never => false
    case Auto => terminal == TerminalCapability.ColorTerminal && hint == ColorHint.Permitted

final case class LogRecord(sequence: Long, timestamp: Instant, event: LogEvent):
  def utc: String = UtcFormat.format(timestamp)

  /** The time of the day in UTC, for example `14:23:07.012Z`. */
  private[logging] def time: String =
    val text = utc
    text.substring(text.indexOf('T') + 1)

/** The named form of an ordered property list. `winners` has one property for each name, in the
  * order of the first occurrence of the names, with the value of the last occurrence. `history` has
  * each name that occurs more than one time, in the same order, with every value in its original
  * order. The last value of a history is the winner.
  */
final case class NamedProperties private (
    winners: Vector[Property],
    history: Vector[(String, Vector[LogValue])]
)
object NamedProperties:
  /** The named form of `ordered`. The order of the list decides each winner and each history. */
  def of(ordered: Vector[Property]): NamedProperties =
    val values = ordered.groupMap(_.name)(_.value)
    val names = ordered.map(_.name).distinct
    NamedProperties(
      names.map(name => Property(name, values(name).last)),
      names.filter(name => values(name).sizeIs > 1).map(name => name -> values(name))
    )

  /** The named form of the context properties and then the template properties of an event. */
  def of(event: LogEvent): NamedProperties = of(event.allProperties)

object Format:
  private def safe(s: String) = s.flatMap {
    case '\n' => "\n  "
    case c if c.isControl || c == '\u2028' || c == '\u2029' =>
      "\\u" + ("000" + c.toInt.toHexString).takeRight(4)
    case c => c.toString
  }
  def line(event: LogEvent): String =
    "[" + event.level.short + "] " + event.category.fold("")(c => safe(c) + ": ") + safe(
      event.message
    ) + event.error.fold("")(e => "\n  error: " + safe(e.text))

  /** One event of the console, with a final line feed, for example
    * `[14:23:07.012Z INF] workspace.loader: Loaded 3 files from src`.
    *
    * Each further line of the message and each line of the error text has an indent of four spaces.
    * A control character is visible text, so no input can send a command to a terminal. The styles
    * of `Theme.Literate` end before each line feed, and `Theme.Plain` has none.
    *
    * @param includeContext
    *   true to write the context properties as `{Key=Value ...}` at the end of the first line
    */
  def console(
      record: LogRecord,
      theme: Theme = Theme.Plain,
      includeContext: Boolean = false
  ): String =
    val header = Vector(
      span(Style.Meta, s"[${record.time} "),
      span(Style.of(record.event.level), record.event.level.short),
      span(Style.Meta, "]"),
      Piece.Space
    )
    render(header ++ body(record.event, includeContext), theme)

  /** One event of a readable log file, with a final line feed, for example
    * `2026-10-27T14:23:07.024Z [INF] workspace.loader: Loaded 3 files from src`. The rest is as in
    * `console` with `Theme.Plain`.
    */
  def text(record: LogRecord, includeContext: Boolean = false): String =
    s"${record.utc} [${record.event.level.short}] " +
      render(body(record.event, includeContext), Theme.Plain)

  /** The style of one part of a console line, with its ANSI codes. */
  private enum Style(val codes: String):
    case Meta extends Style("90")
    case Literal extends Style("37")
    case Bright extends Style("97")
    case Warning extends Style("93")
    case Severe extends Style("97;41")
    case Fatal extends Style("1;97;41")
    case Fault extends Style("91")
    case Number extends Style("95")
    case Text extends Style("96")
    case Truth extends Style("94")
    case Null extends Style("34")
    case Nested extends Style("92")

  private object Style:
    def of(level: Level): Style = level match
      case Level.Trace => Meta
      case Level.Debug => Literal
      case Level.Information => Bright
      case Level.Warning => Warning
      case Level.Error => Severe
      case Level.Critical => Fatal

    /** The style of the JSON type of a value. The first character of a JSON text names its type. */
    def of(value: LogValue): Style = value.json.headOption match
      case Some('"') => Text
      case Some('t' | 'f') => Truth
      case Some('n') => Null
      case Some('[' | '{') => Nested
      case _ => Number
  end Style

  /** One part of an event. */
  private enum Piece:
    case Span(style: Style, line: VisibleLine)
    case Space
    case Break

  /** `text` on one line. */
  private def span(style: Style, text: String): Piece = Piece.Span(style, VisibleLine.of(text))

  /** The pieces of a text that can have more than one line. */
  private def lines(style: Style, text: String): Vector[Piece] =
    VisibleLine
      .split(text)
      .flatMap(line => Vector(Piece.Break, Piece.Span(style, line)))
      .drop(1)

  /** The context properties on one line, or no piece without one. */
  private def block(context: Vector[Property]): Vector[Piece] =
    if context.isEmpty then Vector.empty
    else
      val pairs = context.flatMap { property =>
        Vector(
          Piece.Space,
          span(Style.Meta, property.name + "="),
          span(Style.of(property.value), property.value.text)
        )
      }
      Vector(Piece.Space, span(Style.Meta, "{")) ++ pairs.drop(1) :+
        span(Style.Meta, "}")

  /** The category, the message and the error text. The context stays on the first line. */
  private def body(event: LogEvent, includeContext: Boolean): Vector[Piece] =
    val category =
      event.category.toVector.flatMap(name => lines(Style.Meta, name + ":") :+ Piece.Space)
    val message = event.segments.flatMap {
      case Segment.Literal(text) => lines(Style.Literal, text)
      case Segment.Bound(property) => lines(Style.of(property.value), property.value.text)
    }
    val (first, rest) = (category ++ message).span(_ != Piece.Break)
    val context = if includeContext then block(event.context) else Vector.empty
    val error =
      event.error.toVector.flatMap(fault => Piece.Break +: lines(Style.Fault, fault.text))
    first ++ context ++ rest ++ error

  private def render(pieces: Vector[Piece], theme: Theme): String =
    val out = new StringBuilder
    pieces.foreach {
      case Piece.Break => out.append("\n    ")
      case Piece.Space => out.append(' ')
      case Piece.Span(_, line) if line.text.isEmpty => ()
      case Piece.Span(style, line) =>
        theme match
          case Theme.Plain => out.append(line.text)
          case Theme.Literate =>
            out
              .append("\u001b[")
              .append(style.codes)
              .append('m')
              .append(line.text)
              .append("\u001b[0m")
    }
    out.append('\n').result()
  end render

  private def quote(s: String): String = JsonString.quote(s)
  private def obj(fields: Seq[(String, String)]): String =
    fields.iterator.map((key, v) => quote(key) + ":" + v).mkString("{", ",", "}")
  def json(record: LogRecord, mode: JsonProperties = JsonProperties.OrderedArray): String =
    val e = record.event
    val props = e.allProperties
    val values = mode match
      case JsonProperties.OrderedArray =>
        Vector(
          "properties" -> props
            .map(p => obj(Vector("name" -> quote(p.name), "value" -> p.value.json)))
            .mkString("[", ",", "]")
        )
      case JsonProperties.NamedObject =>
        val named = NamedProperties.of(props)
        Vector("properties" -> obj(named.winners.map(p => p.name -> p.value.json))) ++
          Option.when(named.history.nonEmpty)(
            "duplicateProperties" -> obj(
              named.history.map((name, values) =>
                name -> values.map(_.json).mkString("[", ",", "]")
              )
            )
          )
    obj(
      Vector(
        "schemaVersion" -> (if mode == JsonProperties.OrderedArray then "1" else "2"),
        "timestamp" -> quote(record.utc),
        "level" -> quote(e.level.toString),
        "category" -> e.category.fold("null")(quote),
        "messageTemplate" -> quote(e.template),
        "message" -> quote(e.message)
      ) ++ values :+ ("error" -> e.error.fold("null")(e => quote(e.text)))
    ) + "\n"
  end json
end Format
