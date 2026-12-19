package moonrockz.lander.config

import kyo.Result
import scala.deriving.Mirror

/** Only application-authored rules and paths belong in a violation. */
final case class Violation(first: Located[KeyPath], rest: Vector[Located[KeyPath]], rule: String):
  def message: String =
    (first +: rest)
      .map(at => s"${at.value.dotted} [${at.origin.label}]")
      .mkString(", ") + s": $rule"

object Validation:
  /** Independent checked constructors accumulate errors before a domain value is built. */
  def combine[A, B, C](
      left: Result[ConfigError.Validation, A],
      right: Result[ConfigError.Validation, B]
  )(make: (A, B) => C): Result[ConfigError.Validation, C] =
    (left, right) match
      case (Result.Failure(a), Result.Failure(b)) =>
        Result.fail(ConfigError.Validation(a.first, a.rest ++ (b.first +: b.rest)))
      case _ => left.flatMap(a => right.map(b => make(a, b)))

  def validate[A, B](input: Bound[A])(
      check: Bound[A] => Result[ConfigError.Validation, B]
  ): Result[ConfigError, Bound[B]] =
    check(input).map(b => Bound(b, input.origins))
end Validation

/** A reusable binding for one checked section path and a flat or nested product. */
final class Binding[A](val path: KeyPath, decoder: RecordDecoder[A]):
  def bind(section: Option[ConfigNode], default: Option[A] = None): Result[ConfigError, Bound[A]] =
    section match
      case None if default.isEmpty => Result.fail(ConfigError.UnsetSection(path))
      case _ =>
        val node = section.getOrElse(ConfigNode.empty)
        decoder
          .readChecked(node, default)
          .mapFailure(Binding.toConfigError(DecodePath.fromKeyPath(path), node, _))
          .map { value =>
            val origins = decoder.collectOrigins(path.segments, section, default)
            Bound(value, origins)
          }

  def optional(section: Option[ConfigNode]): Result[ConfigError, Option[Bound[A]]] =
    if section.isEmpty then Result.succeed(None) else bind(section).map(Some(_))
end Binding

/** A reusable binding for the full root configuration tree (without a section prefix). */
final class RootBinding[A](decoder: RecordDecoder[A]):
  def bind(root: ConfigNode, default: Option[A] = None): Result[ConfigError, Bound[A]] =
    decoder
      .readChecked(root, default)
      .mapFailure(Binding.toConfigError(DecodePath.root, root, _))
      .map { value =>
        val origins = decoder.collectOrigins(Vector.empty, Some(root), default)
        Bound(value, origins)
      }

object Binding:
  inline def apply[A](key: KeyPath)(using Mirror.ProductOf[A]): Binding[A] =
    new Binding(key, ConfigDecoder.derived[A])

  /** Create a binding for the full root configuration tree. */
  inline def root[A](using Mirror.ProductOf[A]): RootBinding[A] =
    new RootBinding(ConfigDecoder.derived[A])

  /** Create a root binding using an explicit or aliased `RecordDecoder`. */
  def rootWith[A](decoder: RecordDecoder[A]): RootBinding[A] =
    new RootBinding(decoder)

  /** Locate the deepest matching `ConfigNode` along `relative` (stopping at any `PathStep.Index` to
    * blame the owning sequence node) and construct `ConfigError.Decode` or `DecodeAt`.
    */
  private[config] def toConfigError(
      base: DecodePath,
      rootNode: ConfigNode,
      error: DecodeError
  ): ConfigError =
    val (relative, cause) = error.unwrap
    val fullPath = base ++ relative
    val targetNode = locateNode(rootNode, relative.steps)
    fullPath.toKeyPath match
      case Some(keyPath) => ConfigError.Decode(keyPath, cause, targetNode.sources)
      case None => ConfigError.DecodeAt(fullPath, cause, targetNode.sources)

  private def locateNode(start: ConfigNode, steps: Vector[PathStep]): ConfigNode =
    var current = start
    var i = 0
    var stopped = false
    while i < steps.size && !stopped do
      steps(i) match
        case PathStep.Field(name) =>
          current.fields.get(name) match
            case Some(child) => current = child
            case None => stopped = true
        case PathStep.Index(_) =>
          // Blame the owning sequence node's merge-ordered contributors.
          stopped = true
      i += 1
    current
  end locateNode
end Binding
