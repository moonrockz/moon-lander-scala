package moonrockz.lander.config

import kyo.Result
import moonrockz.lander.core.{Ascii, UnicodeCase}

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

  private[config] def fromCheckedSegments(segments: Vector[String]): Option[KeyPath] =
    if segments.isEmpty then None
    else if segments.exists(p =>
        p.isEmpty || p.exists(c => !c.isLetterOrDigit && c != '_' && c != '-')
      )
    then None
    else Some(segments)

  extension (key: KeyPath)
    private[config] def child(name: String): KeyPath = key :+ name
    def dotted: String = key.mkString(".")
    private[config] def segments: Vector[String] = key
end KeyPath

/** One step inside a configuration decode path, either a named field or a 0-based list index. */
enum PathStep:
  case Field(name: String)
  case Index(position: Int)

/** Full decode path supporting root bindings, quoted field keys, and `[n]` list indices. */
final case class DecodePath(steps: Vector[PathStep]):
  def isEmpty: Boolean = steps.isEmpty
  def field(name: String): DecodePath = DecodePath(steps :+ PathStep.Field(name))
  def index(position: Int): DecodePath = DecodePath(steps :+ PathStep.Index(position))
  def prepend(step: PathStep): DecodePath = DecodePath(step +: steps)
  def ++(other: DecodePath): DecodePath = DecodePath(steps ++ other.steps)

  /** Convert to a `KeyPath` when non-empty and all steps are valid `KeyPath` field segments. */
  def toKeyPath: Option[KeyPath] =
    val names = Vector.newBuilder[String]
    var allFields = true
    steps.foreach {
      case PathStep.Field(name) => names += name
      case PathStep.Index(_) => allFields = false
    }
    if allFields then KeyPath.fromCheckedSegments(names.result()) else None

  /** Human-readable path form, quoting empty or dot/quote-containing field names. */
  def render: String =
    if steps.isEmpty then "(root)"
    else
      val sb = new StringBuilder
      var first = true
      steps.foreach {
        case PathStep.Field(name) =>
          if !first then sb.append('.')
          val needsQuote = name.isEmpty || name.exists(c => c == '.' || c == '"' || c == '\\')
          if needsQuote then
            sb.append('"')
            name.foreach {
              case '"' => sb.append("\\\"")
              case '\\' => sb.append("\\\\")
              case c => sb.append(c)
            }
            sb.append('"')
          else sb.append(name)
          first = false
        case PathStep.Index(pos) =>
          sb.append('[').append(pos).append(']')
          first = false
      }
      sb.toString
  end render
end DecodePath

object DecodePath:
  val root: DecodePath = DecodePath(Vector.empty)
  def fromKeyPath(key: KeyPath): DecodePath =
    DecodePath(key.segments.map(PathStep.Field(_)))
  def field(name: String): DecodePath = DecodePath(Vector(PathStep.Field(name)))

/** 1-based positive source coordinates for configuration parse errors. */
final case class ParsePosition private (line: Int, column: Int)
object ParsePosition:
  def create(line: Int, column: Int): Result[ConfigError, ParsePosition] =
    if line > 0 && column > 0 then Result.succeed(new ParsePosition(line, column))
    else Result.fail(ConfigError.ConventionPolicy(s"$line:$column", ConventionRule.InvalidPosition))

  private[config] def unsafe(line: Int, column: Int): ParsePosition =
    new ParsePosition(math.max(1, line), math.max(1, column))

/** Non-empty lowercase-normalized ASCII file extension without leading dot or separators. */
opaque type FormatExtension = String
object FormatExtension:
  def parse(text: String): Result[ConfigError, FormatExtension] =
    if text.isEmpty then
      Result.fail(ConfigError.ConventionPolicy(text, ConventionRule.EmptyExtension))
    else if !text.forall(c =>
        (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-'
      )
    then Result.fail(ConfigError.ConventionPolicy(text, ConventionRule.ExtensionCharacters))
    else Result.succeed(Ascii.lower(text))

  extension (ext: FormatExtension) def value: String = ext

/** Typed rule categories for checked convention, policy, and smart-constructor failures. */
enum ConventionRule:
  case EmptyExtension, ExtensionCharacters, EmptyFormatGroup, DuplicateExtension,
    EmptyFormatOrder, UnregisteredExtension, EmptyRedactionFragment, EmptyMergeKey, InvalidPosition,
    InvalidSecretValue

/** Non-empty field name used by `MergePolicy.MergeByKey`. */
opaque type MergeKeyName = String
object MergeKeyName:
  def parse(name: String): Result[ConfigError, MergeKeyName] =
    if name.isEmpty || name.exists(_.isControl) then
      Result.fail(ConfigError.ConventionPolicy("merge key", ConventionRule.EmptyMergeKey))
    else Result.succeed(name)

  extension (key: MergeKeyName) def value: String = key

/** List merging policy for mixed-format overlays. */
enum MergePolicy:
  case Replace
  case Append
  case MergeByKey(key: MergeKeyName)

/** Controls whether single-key `env`/`file`/`command`/`keyring` tables are secret references. */
enum SecretSyntax:
  case Standard, None

/** An unresolved secret reference leaf. Binding never executes or resolves references. */
sealed trait SecretRef extends Product with Serializable
object SecretRef:
  final case class Env private[config] (variable: String) extends SecretRef
  final case class File private[config] (path: String) extends SecretRef
  final case class Command private[config] (args: Vector[String]) extends SecretRef
  final case class Keyring private[config] (service: String, account: String) extends SecretRef

  def env(variable: String): Result[ConfigError, SecretRef] =
    if variable.nonEmpty then Result.succeed(new Env(variable))
    else Result.fail(ConfigError.ConventionPolicy("secret.env", ConventionRule.InvalidSecretValue))

  def file(path: String): Result[ConfigError, SecretRef] =
    if path.nonEmpty then Result.succeed(new File(path))
    else Result.fail(ConfigError.ConventionPolicy("secret.file", ConventionRule.InvalidSecretValue))

  def command(args: Vector[String]): Result[ConfigError, SecretRef] =
    if args.nonEmpty && args.head.nonEmpty then Result.succeed(new Command(args))
    else
      Result.fail(ConfigError.ConventionPolicy("secret.command", ConventionRule.InvalidSecretValue))

  def keyring(service: String, account: String): Result[ConfigError, SecretRef] =
    if service.nonEmpty && account.nonEmpty then Result.succeed(new Keyring(service, account))
    else
      Result.fail(ConfigError.ConventionPolicy("secret.keyring", ConventionRule.InvalidSecretValue))
end SecretRef

/** Options controlling list merging and secret-reference recognition during mixed-format merge. */
final case class MergeOptions(
    defaultPolicy: MergePolicy = MergePolicy.Replace,
    keyPolicies: Map[KeyPath, MergePolicy] = Map.empty,
    secretSyntax: SecretSyntax = SecretSyntax.Standard
):
  private[config] def policyFor(path: Vector[String]): MergePolicy =
    KeyPath.fromCheckedSegments(path).flatMap(keyPolicies.get).getOrElse(defaultPolicy)

/** Checked policy of lowercase underscore-normalized fragments for display redaction. */
final case class RedactionPolicy private (fragments: Vector[String]):
  def isSensitive(keyName: String): Boolean =
    val normalized = UnicodeCase.lower(keyName).replace('-', '_')
    fragments.exists(normalized.contains)

object RedactionPolicy:
  val default: RedactionPolicy = new RedactionPolicy(
    Vector(
      "token",
      "password",
      "passwd",
      "secret",
      "credential",
      "api_key",
      "apikey",
      "private_key",
      "access_key"
    )
  )

  def create(fragments: Vector[String]): Result[ConfigError, RedactionPolicy] =
    if fragments.exists(_.trim.isEmpty) then
      Result.fail(
        ConfigError.ConventionPolicy("redaction", ConventionRule.EmptyRedactionFragment)
      )
    else
      val normalized = fragments.map(f => UnicodeCase.lower(f).replace('-', '_')).distinct
      Result.succeed(new RedactionPolicy(normalized))
end RedactionPolicy

/** The single source responsible for a winning value. */
enum Origin:
  case BindingDefault, Defaults, Explicit
  case File(path: String)
  case Environment(variable: String)

  /** A command line option that sets a value. */
  case Argument(option: OverrideOption)

  /** The source name follows the pinned configuration API. */
  def source: String = this match
    case Explicit => "none"
    case BindingDefault => "binding-default"
    case Defaults => "defaults"
    case File(path) => path
    case Environment(_) => "environment"
    case Argument(_) => "overrides"

  def label: String = this match
    case Explicit => "none"
    case BindingDefault => "binding-default"
    case Defaults => "defaults"
    case File(path) => s"file $path"
    case Environment(variable) => s"environment $variable"
    case Argument(option) => s"option ${option.flag}"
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
  case DecodeAt(path: DecodePath, reason: DecodeError, sources: Vector[Origin])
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
  case Parse(format: String, path: String, rule: String, position: Option[ParsePosition])
  case InvalidRoot(format: String, path: String, found: String)
  case UnsupportedYaml(path: String, feature: String, position: Option[ParsePosition])
  case UnsupportedFormat(path: String, registered: Vector[FormatExtension])
  case ConventionPolicy(input: String, rule: ConventionRule)
  case MergeKey(path: DecodePath, index: Int, source: String)
  case InvalidSecret(path: DecodePath, source: String)

  def message: String = this match
    case Decode(path, reason, sources) =>
      val suffix = if sources.isEmpty then "" else sources.map(_.label).mkString(" [", ", ", "]")
      s"${path.dotted}: ${reason.rule}$suffix"
    case DecodeAt(path, reason, sources) =>
      val suffix = if sources.isEmpty then "" else sources.map(_.label).mkString(" [", ", ", "]")
      s"${path.render}: ${reason.rule}$suffix"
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
    case Parse(format, path, rule, position) =>
      val loc = position.map(p => s" at line ${p.line}, column ${p.column}").getOrElse("")
      s"Failed to parse $format configuration $path$loc: $rule"
    case InvalidRoot(format, path, found) =>
      s"Invalid $format configuration root in $path: expected mapping, found $found"
    case UnsupportedYaml(path, feature, position) =>
      val loc = position.map(p => s" at line ${p.line}, column ${p.column}").getOrElse("")
      s"Unsupported YAML feature ($feature) in $path$loc"
    case UnsupportedFormat(path, registered) =>
      s"Unsupported configuration format for $path (registered: ${registered.map(_.value).mkString(", ")})"
    case ConventionPolicy(input, rule) => s"Invalid convention policy ($rule): $input"
    case MergeKey(path, index, source) =>
      s"Invalid merge key at ${path.render}[$index] [$source]"
    case InvalidSecret(path, source) =>
      s"Invalid secret reference at ${path.render} [$source]"
  end message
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
