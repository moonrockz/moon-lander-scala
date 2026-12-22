package moonrockz.lander.logging

/** One admission unit. Neither escaped text nor JSON can contain a literal NUL. */
object ConsolePayload:
  private def escape(text: String): String = text.flatMap {
    case '\n' => "\n    "
    case '\t' => "\t"
    case ch if ch.isControl => "\\x" + ("0" + ch.toInt.toHexString).takeRight(2)
    case ch => ch.toString
  }

  def render(record: LogRecord, context: Boolean = false): String =
    val e = record.event
    val line =
      record.utc + " [" + e.level.short + "] " + e.category.fold("")(s => escape(s) + ": ") +
        escape(e.message) + e.error.fold("")(s => "\n    " + escape(s.text))
    val entries = if context then e.allProperties else e.properties
    if entries.isEmpty then line
    else
      val named = NamedProperties.of(entries)
      val values = named.winners
        .map(p => JsonString.quote(p.name) + ":" + p.value.json)
        .mkString("{", ",", "}")
      val data = if named.history.isEmpty then values
      else
        val history = named.history
          .map((name, all) =>
            JsonString.quote(name) + ":" + all.map(_.json).mkString("[", ",", "]")
          )
          .mkString("{", ",", "}")
        s"""{"properties":$values,"duplicateProperties":$history}"""
      line + "\u0000" + data
    end if
  end render

  def split(payload: String): (String, Option[String]) =
    val at = payload.indexOf('\u0000')
    if at < 0 then (payload, None) else (payload.take(at), Some(payload.substring(at + 1)))
end ConsolePayload
