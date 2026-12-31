package moonrockz.lander.tui.demo

import java.nio.file.{Files, Path}
import scala.util.Try
import kyo.Result
import moonrockz.lander.config.{TomlFormat, Value}
import moonrockz.lander.tui.*

/** File and command-line policy belong to this application. */
private object DemoThemes:
  private val presets = TableTheme.presets.updated(
    "moonrockz",
    TableTheme.rounded.copy(
      header = Style.bold.fg(Ink.Magenta),
      alternateRow = Style.bg(Ink.Black),
      selectedRow = Style.bg(Ink.Blue)
    )
  )

  private def fields(
      values: Map[String, Value],
      prefix: String
  ): Either[String, Map[String, String]] =
    values.toVector.sortBy(_._1).foldLeft[Either[String, Map[String, String]]](Right(Map.empty)) {
      case (result, (name, value)) =>
        result.flatMap { acc =>
          val key = prefix + name
          if name.contains('.') || name.isEmpty then Left("invalid key in tui")
          else
            value match
              case Value.Table(children) if prefix.isEmpty && children.nonEmpty =>
                fields(children, key + ".").map(acc ++ _)
              case Value.Text(s)
                  if key == "preset" || key == "separators" || key == "borders" ||
                    key.endsWith(".foreground") || key.endsWith(".background") =>
                Right(acc.updated(key, s))
              case Value.Whole(n) if key == "padding" => Right(acc.updated(key, n.toString))
              case Value.Flag(b) if key == "show_index" || prefix.nonEmpty =>
                Right(acc.updated(key, b.toString))
              case _ => Left("invalid theme setting or type: " + key)
        }
    }

  private def file(path: String, base: Theme): Either[String, Theme] =
    Try(Files.readString(Path.of(path))).toEither.left.map(_ => "cannot read theme file").flatMap {
      text =>
        TomlFormat.parse(text, path) match
          case Result.Success(root) =>
            root.get("tui") match
              case Some(Value.Table(sections)) =>
                for
                  start <- sections.get("skin") match
                    case None if sections.contains("table") => Right(base)
                    case Some(Value.Table(values)) if values.nonEmpty =>
                      fields(values, "").flatMap(Theme.fromSettings(_, base))
                    case _ => Left("expected [tui.skin] or [tui.table]")
                  theme <- sections.get("table") match
                    case None => Right(start)
                    case Some(Value.Table(values)) =>
                      fields(values, "")
                        .flatMap(TableTheme.fromSettings(_, presets))
                        .map(t => start.copy(table = t))
                    case _ => Left("expected [tui.table]")
                yield theme
              case _ => Left("expected [tui.skin] or [tui.table]")
          case Result.Failure(_) => Left("invalid theme TOML")
          case Result.Panic(error) => throw error
    }

  def load(args: Vector[String], base: Theme = Theme.dark): Either[String, Theme] =
    val options = args.filterNot(Set("--machine", "--plain", "--no-color", "--table"))
    options match
      case Vector() =>
        Right(if args.contains("--table") then base.copy(table = TableTheme.rounded) else base)
      case Vector("--theme", "midnight") => Right(Theme.midnight)
      case Vector("--theme", "dark") => Right(Theme.dark)
      case Vector("--theme", name) =>
        TableTheme.fromSettings(Map("preset" -> name), presets).map(t => base.copy(table = t))
      case Vector("--theme-file", path) => file(path, base)
      case _ => Left("expected --theme NAME or --theme-file PATH")
end DemoThemes
