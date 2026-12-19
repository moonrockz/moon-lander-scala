package moonrockz.lander.config

import kyo.Result

/** Case-preserving deployment name safe to use as one filename component. */
opaque type EnvironmentName = String
object EnvironmentName:
  extension (name: EnvironmentName) def value: String = name

  /** Check a deployment name without echoing its value on failure. */
  def parse(text: String, source: String = "--environment"): Result[ConfigError, EnvironmentName] =
    def invalid(rule: String) = Result.fail(ConfigError.Control(source, "environment", rule))
    if text.isEmpty then invalid("empty name")
    else if text.exists(c => c.isControl || "./\\".contains(c)) then
      invalid("invalid filename character")
    else if text.equalsIgnoreCase("user") || text.equalsIgnoreCase("local") then
      invalid("reserved name")
    else Result.succeed(text)

/** Lowercase ASCII name for a profile or group. */
opaque type ProfileName = String
object ProfileName:
  extension (name: ProfileName) def value: String = name

  /** Validate a single literal name without trimming it. */
  def parse(
      text: String,
      source: String = "--profiles",
      path: String = "profiles"
  ): Result[ConfigError, ProfileName] =
    def letter(c: Char) = c >= 'a' && c <= 'z'
    if text.nonEmpty && text.length <= 64 && letter(text.head) &&
      text.forall(c => letter(c) || (c >= '0' && c <= '9') || c == '-' || c == '_')
    then Result.succeed(text)
    else Result.fail(ConfigError.Control(source, path, "expected [a-z][a-z0-9_-]{0,63}"))

  private[config] def space(c: Char): Boolean = c == ' ' || (c >= '\t' && c <= '\r')

  /** Parse a nonempty comma-separated list with ASCII whitespace around each name. */
  def list(text: String, source: String = "--profiles"): Result[ConfigError, Vector[ProfileName]] =
    text
      .split(",", -1)
      .foldLeft[Result[ConfigError, Vector[ProfileName]]](Result.succeed(Vector.empty)) {
        (acc, item) =>
          acc.flatMap { names =>
            if item.forall(space) then
              Result.fail(ConfigError.Control(source, "profiles", "empty element"))
            else
              parse(item.dropWhile(space).reverse.dropWhile(space).reverse, source).map(names :+ _)
          }
      }
end ProfileName

/** An explicit empty list keeps includes. Disabling suppresses them. */
enum SelectionMode:
  case Unspecified, Disabled
  case Selected(names: Vector[ProfileName])

  /** Only a winning blank variable disables profile processing. */
  private[config] def effective(raw: Option[String]): SelectionMode = this match
    case Unspecified if raw.exists(_.forall(ProfileName.space)) => Disabled
    case _ => this

/** Optional fallback when neither an option nor a variable names an environment. */
final case class EnvironmentPolicy(default: Option[EnvironmentName] = None)

/** Application-defined includes, fallback roots and group definitions. */
final case class ProfilePolicy(
    include: Vector[ProfileName] = Vector.empty,
    fallback: Vector[ProfileName] = Vector.empty,
    groups: Map[ProfileName, Vector[ProfileName]] = Map.empty
)

/** The winning source of the selected roots or disable decision. */
enum Selector:
  case Explicit, Fallback
  case Variable(name: String)
  case Active(file: String)
  case Default(file: String)
  case Disabled(from: String)

  /** Source label for diagnostics, without selector values. */
  def source: String = this match
    case Explicit => "--profiles"
    case Fallback => "policy"
    case Variable(name) => name
    case Active(file) => file
    case Default(file) => file
    case Disabled(from) => from
end Selector

/** The last edge that contributed an active name. */
enum Reason:
  case Root(selector: Selector)
  case Include(source: String)
  case Member(parent: ProfileName, source: String)

/** Resolved names in merge order and their winning reasons. */
final class ProfileResolution private[config] (
    val selector: Selector,
    val roots: Vector[ProfileName],
    val active: Vector[ProfileName],
    val reasons: Map[ProfileName, Reason]
):
  /** Test membership without expanding groups or reading files. */
  def contains(name: ProfileName): Boolean = reasons.contains(name)

  /** True for an explicit disable or a blank selector variable. */
  def disabled: Boolean = selector match
    case Selector.Disabled(_) => true
    case _ => false

final private[config] case class Controls(
    active: Option[Vector[ProfileName]],
    default: Option[Vector[ProfileName]],
    include: Vector[ProfileName],
    groups: Map[ProfileName, Vector[ProfileName]]
)

private[config] object Controls:
  def parse(file: String, value: Option[Value]): Result[ConfigError, Controls] =
    def invalid(path: String, rule: String) = Result.fail(ConfigError.Control(file, path, rule))
    def names(path: String, input: Value): Result[ConfigError, Vector[ProfileName]] = input match
      case Value.Elements(items) =>
        items.foldLeft[Result[ConfigError, Vector[ProfileName]]](Result.succeed(Vector.empty)) {
          (acc, item) =>
            acc.flatMap { xs =>
              item match
                case Value.Text(s) => ProfileName.parse(s, file, path).map(xs :+ _)
                case _ => invalid(path, "expected literal profile names")
            }
        }
      case _ => invalid(path, "expected array of names")
    def groups(input: Value): Result[ConfigError, Map[ProfileName, Vector[ProfileName]]] =
      input match
        case Value.Table(entries) =>
          entries.toVector
            .sortBy(_._1)
            .foldLeft[Result[ConfigError, Map[ProfileName, Vector[ProfileName]]]](
              Result.succeed(Map.empty)
            ) { case (acc, (key, list)) =>
              for
                previous <- acc
                name <- ProfileName.parse(key, file, "profiles.groups")
                children <- names("profiles.groups." + key, list)
              yield previous.updated(name, children)
            }
        case _ => invalid("profiles.groups", "expected table")
    value.getOrElse(Value.Table(Map.empty)) match
      case Value.Table(fields) =>
        def optional(key: String): Result[ConfigError, Option[Vector[ProfileName]]] =
          fields.get(key) match
            case Some(list) => names("profiles." + key, list).map(Some(_))
            case None => Result.succeed(None)
        if !fields.keySet.subsetOf(Set("active", "default", "include", "groups")) then
          invalid("profiles", "unknown control")
        else
          for
            active <- optional("active")
            default <- optional("default")
            include <- optional("include")
            registry <- groups(fields.getOrElse("groups", Value.Table(Map.empty)))
          yield Controls(active, default, include.getOrElse(Vector.empty), registry)
      case _ => invalid("profiles", "expected table")
    end match
  end parse
end Controls

private[config] object Profiles:
  def resolve(
      policy: ProfilePolicy,
      selection: SelectionMode,
      variable: String,
      raw: Option[String],
      file: String,
      controls: Option[Value],
      standard: Boolean = true
  ): Result[ConfigError, ProfileResolution] =
    def disabled(source: String) = Result.succeed(
      new ProfileResolution(Selector.Disabled(source), Vector.empty, Vector.empty, Map.empty)
    )
    def enabled(explicit: Option[(Selector, Vector[ProfileName])]) =
      if !standard && controls.isDefined then
        Result.fail(ConfigError.Control(file, "profiles", "requires standard primary"))
      else
        Controls.parse(file, controls).flatMap { base =>
          val (selector, roots) = explicit
            .orElse(base.active.map(Selector.Active(file) -> _))
            .orElse(base.default.map(Selector.Default(file) -> _))
            .getOrElse(Selector.Fallback -> policy.fallback)
          ProfileGroups.expand(policy, base, file, selector, roots)
        }
    selection.effective(raw) match
      case SelectionMode.Disabled =>
        disabled(if selection == SelectionMode.Disabled then "--no-profiles" else variable)
      case SelectionMode.Selected(roots) => enabled(Some(Selector.Explicit -> roots))
      case SelectionMode.Unspecified =>
        raw match
          case Some(s) =>
            ProfileName
              .list(s, variable)
              .flatMap(names => enabled(Some(Selector.Variable(variable) -> names)))
          case None => enabled(None)
  end resolve
end Profiles
