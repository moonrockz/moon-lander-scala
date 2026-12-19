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
    private[config] def child(name: String): KeyPath = key :+ name
    def dotted: String = key.mkString(".")
    private[config] def segments: Vector[String] = key

/** The single source responsible for a winning value. */
enum Origin:
  case BindingDefault, Defaults, Explicit
  case File(path: String)
  case Environment(variable: String)

  /** The source name follows the pinned configuration API. */
  def source: String = this match
    case Explicit => "none"
    case BindingDefault => "binding-default"
    case Defaults => "defaults"
    case File(path) => path
    case Environment(_) => "environment"

  def label: String = this match
    case Explicit => "none"
    case BindingDefault => "binding-default"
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

/** Loading, decoding and validation failures carry paths, sources and safe rule details. */
enum ConfigError:
  case Decode(path: KeyPath, reason: DecodeError, sources: Vector[Origin])
  case Validation(first: Violation, rest: Vector[Violation])
  case LoadFailed
  case Ambiguous(paths: Vector[String])
  case Control(source: String, path: String, rule: String)
  case Cycle(source: String, chain: Vector[ProfileName])
  case Limit(source: String, path: String, maximum: Int, actual: Int)
  case UnexpectedReply(expected: FileRequest)
  case UnsetSection(key: KeyPath)
  case Missing(key: KeyPath)
  case WrongType(key: KeyPath, origin: Origin)
  case InvalidVariable(variable: String)
  case File(path: String, problem: FileProblem)

  def message: String = this match
    case Decode(path, reason, sources) =>
      s"${path.dotted}: ${reason.rule}" + (if sources.isEmpty then ""
                                           else sources.map(_.label).mkString(" [", ", ", "]"))
    case Validation(first, rest) => (first +: rest).map(_.message).mkString("\n")
    case Control(source, path, rule) => s"$path [$source]: $rule"
    case Cycle(source, chain) =>
      s"profiles.groups [$source]: cycle ${chain.map(_.value).mkString(" -> ")}"
    case Limit(source, path, maximum, actual) =>
      s"$path [$source]: limit $maximum exceeded ($actual)"
    case UnexpectedReply(expected) => s"Unexpected file reply, expected ${expected.path}"
    case LoadFailed => "Configuration load failed"
    case Ambiguous(paths) => "Ambiguous configuration files " + paths.mkString(", ")
    case UnsetSection(key) => s"Unset section ${key.dotted}"
    case Missing(key) => s"Missing ${key.dotted}, expected text"
    case WrongType(key, source) => s"Expected text for ${key.dotted} from ${source.label}"
    case InvalidVariable(name) => s"Invalid environment key $name"
    case File(path, problem) => s"Configuration file $path ($problem)"
end ConfigError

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
