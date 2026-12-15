package moonrockz.lander

import java.nio.file.{Files, NoSuchFileException, Path}
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import org.tomlj.{Toml, TomlArray, TomlTable}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** JVM boundary for single-file and layered TOML loading. */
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
      try parseTyped(Files.readString(directory.resolve(file)))
      catch
        case _: NoSuchFileException => Result.fail(FileProblem.Missing)
        case NonFatal(_) => Result.fail(FileProblem.Unreadable)

  def parse(text: String): Result[FileProblem, Map[String, Value]] =
    parseTyped(text).map(_.view.mapValues(_.marker).toMap)

  /** Preserve integers and booleans for typed binding. The legacy parse method exposes kind
    * markers.
    */
  def parseTyped(text: String): Result[FileProblem, Map[String, Value]] =
    val parsed = Toml.parse(text)
    if parsed.hasErrors then Result.fail(FileProblem.InvalidToml)
    else Result.succeed(fields(parsed))

  /** Drive one immutable request chain. Directory entries are checked by spelling, even on a
    * filesystem where opening a path would ignore case.
    */
  private[lander] def discover(
      directory: Path,
      app: AppName,
      options: DiscoveryOptions,
      env: Map[String, String]
  ): Result[ConfigError, LayeredSnapshot] =
    val primary = options.primary match
      case Selection.ExplicitFile(path) =>
        Selection.ExplicitFile(path.replace(directory.getFileSystem.getSeparator, "/"))
      case other => other
    lazy val entries = scala.util.Using.resource(
      Files.list(directory.resolve(primary.path(app)).toAbsolutePath.getParent)
    )(
      _.iterator.asScala.map(_.getFileName.toString).toSet
    )
    def readRequest(req: FileRequest): FileContent =
      try
        if !req.path.endsWith(".toml") then Result.fail(FileProblem.UnsupportedFormat)
        else if req.layer != FileLayer.Primary && !entries.contains(
            directory.resolve(req.path).getFileName.toString
          )
        then Result.fail(FileProblem.Missing)
        else parseDocument(Files.readString(directory.resolve(req.path)))
      catch
        case _: NoSuchFileException if req.layer == FileLayer.Primary =>
          Result.fail(FileProblem.Missing)
        case NonFatal(_) => Result.fail(FileProblem.Unreadable)
    drive(Discovery.resolve(app, options.copy(primary = primary), RunSnapshot(env)))(readRequest)
  end discover

  @scala.annotation.tailrec
  private[lander] def drive(step: Result[ConfigError, LoadStep])(
      read: FileRequest => FileContent
  ): Result[ConfigError, LayeredSnapshot] =
    step match
      case Result.Success(LoadStep.Done(snapshot)) => Result.succeed(snapshot)
      case Result.Success(LoadStep.Need(req, state)) =>
        drive(Discovery.resume(state, FileReply(req, read(req))))(read)
      case Result.Failure(error) => Result.fail(error)
      case Result.Panic(error) => Result.Panic(error)

  /** Preserve literal list shapes under the reserved profiles key for discovery. */
  def parseDocument(text: String): FileContent =
    val parsed = Toml.parse(text)
    if parsed.hasErrors then Result.fail(FileProblem.InvalidToml)
    else Result.succeed(fields(parsed, document = true))

  private def fields(
      table: TomlTable,
      document: Boolean = false,
      control: Boolean = false
  ): Map[String, Value] =
    table
      .keySet()
      .asScala
      .iterator
      .map { key =>
        // Use a single literal segment so a quoted "a.b" stays distinct from a.b.
        val reserved = control || (document && key == "profiles")
        val value = table.get(java.util.List.of(key)) match
          case child: TomlTable => Value.Table(fields(child, control = reserved))
          case s: String => Value.Text(s)
          case items: TomlArray if reserved =>
            Value.Elements(
              Vector.tabulate(items.size())(i =>
                items.get(i) match
                  case s: String => Value.Text(s)
                  case _ => Value.Other
              )
            )
          case _: TomlArray => Value.Array
          case b: java.lang.Boolean => Value.Flag(b.booleanValue())
          case n: java.lang.Long => Value.Whole(n.longValue())
          case _ => Value.Other
        key -> value
      }
      .toMap
end TomlConfig
