package moonrockz.lander

import java.nio.file.{Files, NoSuchFileException, Path}
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import org.tomlj.{Toml, TomlArray, TomlTable}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** JVM boundary for the one primary file and the process environment. */
object TomlConfig:
  def load(
      app: AppName,
      selection: Selection,
      defaults: Map[KeyPath, String],
      required: Set[KeyPath] = Set.empty
  ): Config < (Sync & Abort[ConfigError]) =
    Sync.defer {
      val directory = Path.of("").toAbsolutePath
      val file = read(directory, selection.path(app))
      Abort.get(Config.resolve(Inputs(app, defaults, selection, file, sys.env, required)))
    }

  private[lander] def read(directory: Path, file: String): Result[FileProblem, Map[String, Value]] =
    if !file.endsWith(".toml") then Result.fail(FileProblem.UnsupportedFormat)
    else
      try parse(Files.readString(directory.resolve(file)))
      catch
        case _: NoSuchFileException => Result.fail(FileProblem.Missing)
        case NonFatal(_) => Result.fail(FileProblem.Unreadable)

  def parse(text: String): Result[FileProblem, Map[String, Value]] =
    val parsed = Toml.parse(text)
    if parsed.hasErrors then Result.fail(FileProblem.InvalidToml)
    else Result.succeed(fields(parsed))

  private def fields(table: TomlTable): Map[String, Value] =
    table
      .keySet()
      .asScala
      .iterator
      .map { key =>
        // Use a single literal segment so a quoted "a.b" stays distinct from a.b.
        val value = table.get(java.util.List.of(key)) match
          case child: TomlTable => Value.Table(fields(child))
          case s: String => Value.Text(s)
          case _: TomlArray => Value.Array
          case _: java.lang.Boolean => Value.Bool
          case _: java.lang.Long => Value.Integer
          case _ => Value.Other
        key -> value
      }
      .toMap
end TomlConfig
