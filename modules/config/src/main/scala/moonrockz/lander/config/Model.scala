package moonrockz.lander.config

import kyo.Result

/** A dotted path checked once when declaring a field. */
opaque type KeyPath = Vector[String]
object KeyPath:
  enum Error:
    case InvalidSegment(input: String, index: Int)
  def parse(input: String): Result[Error, KeyPath] =
    val parts = input.split("\\.", -1).toVector
    val invalid =
      parts.indexWhere(p => p.isEmpty || p.exists(c => !c.isLetterOrDigit && c != '_' && c != '-'))
    if invalid < 0 then Result.succeed(parts)
    else Result.fail(Error.InvalidSegment(input, invalid))

  extension (key: KeyPath)
    def dotted: String = key.mkString(".")
    private[config] def segments: Vector[String] = key

/** The single source responsible for a winning value. */
enum Origin:
  case Defaults
  case File(path: String)
  case Environment(variable: String)

  /** The source name follows the pinned configuration API. */
  def source: String = this match
    case Defaults => "defaults"
    case File(path) => path
    case Environment(_) => "environment"

  def label: String = this match
    case Defaults => "defaults"
    case File(path) => s"file $path"
    case Environment(variable) => s"environment $variable"
end Origin

/** Choose the optional application file or require the specified path. */
enum Selection:
  case ImplicitFile
  case ExplicitFile(path: String)
  def path(app: moonrockz.lander.core.AppName): String = this match
    case ImplicitFile => app.value + ".toml"
    case ExplicitFile(path) => path

/** A value and its winning origin. */
final case class Located[A](value: A, origin: Origin)

/** A typed command input with separate source metadata for observers. */
final case class Bound[A](value: A, origins: Map[KeyPath, Origin])

/** Load and text binding failures, carrying metadata only. */
enum ConfigError:
  case LoadFailed
  case Missing(key: KeyPath)
  case WrongType(key: KeyPath, origin: Origin)
  case InvalidVariable(variable: String)
  case File(path: String, problem: FileProblem)

  def message: String = this match
    case LoadFailed => "Configuration load failed"
    case Missing(key) => s"Missing ${key.dotted}, expected text"
    case WrongType(key, source) => s"Expected text for ${key.dotted} from ${source.label}"
    case InvalidVariable(name) => s"Invalid environment key $name"
    case File(path, problem) => s"Configuration file $path ($problem)"

/** File failure categories shared by readers and the resolver. */
enum FileProblem:
  case Missing, Unreadable, InvalidToml, UnsupportedFormat

/** The adapter reads only the selected primary and passes a snapshot to the pure resolver. */
final case class Inputs(
    app: moonrockz.lander.core.AppName,
    defaults: Map[KeyPath, String],
    selection: Selection = Selection.ImplicitFile,
    file: Result[FileProblem, Map[String, Value]] = Result.fail(FileProblem.Missing),
    env: Map[String, String] = Map.empty,
    required: Set[KeyPath] = Set.empty
)

/** Resolve a supplied snapshot without consulting external state. */
trait ConfigProvider:
  def resolve(input: Inputs): Result[ConfigError, Config]
