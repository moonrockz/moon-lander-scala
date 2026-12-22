package moonrockz.lander.logging

import kyo.Instant

enum JsonProperties:
  case OrderedArray, NamedObject

enum Theme:
  case Plain, Literate

enum Color:
  case Auto, Always, Never

final case class LogRecord(sequence: Long, timestamp: Instant, event: LogEvent):
  def utc: String = UtcFormat.format(timestamp)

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
  def text(record: LogRecord, includeContext: Boolean = false, colored: Boolean = false): String =
    val e = record.event
    def paint(code: String, s: String) =
      if colored then "\u001b[" + code + "m" + s + "\u001b[0m" else s
    val severity = if e.level.ordinal >= Level.Error.ordinal then "31"
    else if e.level == Level.Warning then "33"
    else "32"
    val context = if includeContext then
      e.context.map(p => " " + safe(p.name) + "=" + safe(p.value.text)).mkString
    else ""
    val body = e.segments.map {
      case Segment.Literal(s) => safe(s)
      case Segment.Bound(p) => paint("36", safe(p.value.text))
    }.mkString
    paint("90", record.utc) + " " + paint(severity, "[" + e.level.short + "]") + " " + e.category
      .fold("")(s => paint("35", safe(s)) + ": ") + body + context +
      e.error.fold("")(e => "\n  " + paint("31", "error: " + safe(e.text))) + "\n"
  end text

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
