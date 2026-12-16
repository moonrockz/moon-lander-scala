package moonrockz.lander.logging

import kyo.{Instant, Json}

enum JsonProperties:
  case OrderedArray, NamedObject

enum Theme:
  case Plain, Literate

enum Color:
  case Auto, Always, Never

final case class LogRecord(sequence: Long, timestamp: Instant, event: LogEvent):
  def utc: String =
    val raw = timestamp.toJava.toString.stripSuffix("Z")
    val dot = raw.indexOf('.')
    if dot < 0 then raw + ".000Z" else raw.take(dot + 4) + "Z"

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
    ) + event.error.fold("")(e => "\n  error: " + safe(e))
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
      e.error.fold("")(e => "\n  " + paint("31", "error: " + safe(e))) + "\n"
  end text

  private def quote(s: String): String = Json.encode(s)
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
        val groups = props.groupMap(_.name)(_.value.json)
        val names = props.map(_.name).distinct
        val history =
          names.filter(k => groups(k).size > 1).map(k => k -> groups(k).mkString("[", ",", "]"))
        Vector("properties" -> obj(names.map(k => k -> groups(k).last))) ++
          Option.when(history.nonEmpty)("duplicateProperties" -> obj(history))
    obj(
      Vector(
        "schemaVersion" -> (if mode == JsonProperties.OrderedArray then "1" else "2"),
        "timestamp" -> quote(record.utc),
        "level" -> quote(e.level.toString),
        "category" -> e.category.fold("null")(quote),
        "messageTemplate" -> quote(e.template),
        "message" -> quote(e.message)
      ) ++ values :+ ("error" -> e.error.fold("null")(quote))
    ) + "\n"
  end json
end Format
