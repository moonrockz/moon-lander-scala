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

/** A reusable binding for one checked section path and a flat product. */
final class Binding[A](val path: KeyPath, decoder: RecordDecoder[A]):
  private val keys = decoder.names.map(name => name -> path.child(name))

  def bind(section: Option[ConfigNode], default: Option[A] = None): Result[ConfigError, Bound[A]] =
    section match
      case None if default.isEmpty => Result.fail(ConfigError.UnsetSection(path))
      case _ =>
        val node = section.getOrElse(ConfigNode.empty)
        decoder
          .read(node, default)
          .mapFailure { error =>
            val field = error.field.flatMap(node.fields.get)
            val at = error.field.filter(_ => field.isDefined).fold(path)(path.child)
            ConfigError.Decode(at, error, field.getOrElse(node).sources)
          }
          .map { value =>
            val origins = keys.flatMap { (name, key) =>
              val source = node.fields.get(name) match
                case Some(child) => child.origin
                case None => default.map(_ => Origin.BindingDefault)
              source.map(key -> _)
            }.toMap
            Bound(value, origins)
          }

  def optional(section: Option[ConfigNode]): Result[ConfigError, Option[Bound[A]]] =
    if section.isEmpty then Result.succeed(None) else bind(section).map(Some(_))
end Binding

object Binding:
  inline def apply[A](key: KeyPath)(using Mirror.ProductOf[A]): Binding[A] =
    new Binding(key, ConfigDecoder.derived[A])
