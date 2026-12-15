package moonrockz.lander.config

import java.util.Locale
import kyo.Result
import scala.util.Try

private object Environment:
  def layers(
      prefix: String,
      env: Map[String, String]
  ): Result[ConfigError, Vector[(Origin, Value)]] =
    val start = prefix + "_"
    val variables = env.iterator
      .collect {
        case (raw, text) if raw.toUpperCase(Locale.ROOT).startsWith(start) =>
          val key = raw.drop(start.length).dropWhile(_ == '_').toLowerCase(Locale.ROOT)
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

  private def decode(text: String): Value =
    if text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false") then Value.Bool
    else if text.toLongOption.isDefined then Value.Integer
    else if text.startsWith("[") || text.startsWith("{") then
      Try(ujson.read(text)).map(fromJson).getOrElse(Value.Text(text))
    else Value.Text(text)

  private def fromJson(json: ujson.Value): Value = json match
    case ujson.Str(text) => Value.Text(text)
    case ujson.Obj(fields) => Value.Table(fields.iterator.map((k, v) => k -> fromJson(v)).toMap)
    case _: ujson.Arr => Value.Array
    case _: ujson.Bool => Value.Bool
    case _ => Value.Other
end Environment
