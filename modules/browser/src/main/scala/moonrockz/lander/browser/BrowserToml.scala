package moonrockz.lander.browser

import kyo.Result
import moonrockz.lander.config.{ConfigError, FileProblem, Value}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.util.control.NonFatal

final case class SourcePosition(line: Int, column: Int)
final case class CoreFailure(error: ConfigError, position: Option[SourcePosition] = None)

object CoreFailure:
  def invalidToml(path: String, position: Option[SourcePosition]): CoreFailure =
    CoreFailure(ConfigError.File(path, FileProblem.InvalidToml), position)

object BrowserToml:
  @js.native @JSImport("smol-toml", "parse")
  private def parse(text: String, options: js.Object): js.Dictionary[js.Any] = js.native

  def document(path: String, text: String): Result[CoreFailure, Map[String, Value]] =
    try
      val data = parse(text, js.Dynamic.literal(integersAsBigInt = true))
      Result.succeed(fields(data, false, true))
    catch
      case js.JavaScriptException(ex) =>
        val detail = ex.asInstanceOf[js.Dynamic]
        val location = for
          line <- detail.line.asInstanceOf[js.UndefOr[Int]].toOption
          column <- detail.column.asInstanceOf[js.UndefOr[Int]].toOption
          if line > 0 && column > 0
        yield SourcePosition(line, column)
        Result.fail(CoreFailure.invalidToml(path, location))
      case NonFatal(_) => Result.fail(CoreFailure.invalidToml(path, None))

  private def fields(
      table: js.Dictionary[js.Any],
      control: Boolean,
      root: Boolean
  ): Map[String, Value] =
    table.iterator.map { case (key, value) =>
      key -> read(value, control || (root && key == "profiles"))
    }.toMap

  private def read(value: js.Any, control: Boolean): Value = js.typeOf(value) match
    case "string" => Value.Text(value.asInstanceOf[String])
    case "boolean" => Value.Flag(value.asInstanceOf[Boolean])
    case "bigint" => Value.Whole(value.toString.toLong)
    case "object" if js.Array.isArray(value) =>
      val items = value.asInstanceOf[js.Array[js.Any]].iterator.map(read(_, control)).toVector
      if control then
        Value.Elements(items.map {
          case s: Value.Text => s
          case _ => Value.Other
        })
      else Value.Array
    case "object" if !value.isInstanceOf[js.Date] =>
      Value.Table(fields(value.asInstanceOf[js.Dictionary[js.Any]], control, false))
    case _ => Value.Other
end BrowserToml
