package moonrockz.lander.config

import kyo.Result
import moonrockz.lander.core.{Ascii, UnicodeCase}
import scala.util.Try

private object Environment:
  def layers(
      prefix: String,
      env: Map[String, String]
  ): Result[ConfigError, Vector[(Origin, Value)]] =
    val start = prefix + "_"
    val variables = env.iterator
      .collect {
        case (raw, text) if Ascii.upper(raw).startsWith(start) =>
          val key = UnicodeCase.lower(raw.drop(start.length).dropWhile(_ == '_'))
          (key.split("__", -1).toVector, raw, text)
      }
      .toVector
      .sortBy((parts, raw, _) => (-parts.size, parts.mkString("."), raw))
    variables.find(_._1.exists(_.isEmpty)) match
      case Some((_, raw, _)) => Result.fail(ConfigError.InvalidVariable(raw))
      case None =>
        Result.succeed(variables.map { (parts, raw, text) =>
          val tree = parts.foldRight(decode(text))((name, v) => Value.Table(Map(name -> v)))
          Origin.Environment(raw) -> tree
        })
  end layers

  /** The layer of one command line value, whose text has the rules of a variable. */
  def layer(entry: Override): (Origin, Value) =
    val tree = entry.key.segments.foldRight(decode(entry.text))((name, value) =>
      Value.Table(Map(name -> value))
    )
    Origin.Argument(entry.option) -> tree

  private def decode(text: String): Value =
    if text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false") then
      Value.Flag(text.equalsIgnoreCase("true"))
    else if text.startsWith("[") || text.startsWith("{") then
      Try(ujson.transform(text, JsonInput)).toOption.flatten.getOrElse(Value.Text(text))
    else text.toLongOption.fold[Value](Value.Text(text))(Value.Whole.apply)

end Environment
