package moonrockz.lander.config

import kyo.Result
import moonrockz.lander.core.{TimeLimit, TimeLimitRule}
import scala.compiletime.{constValue, constValueTuple, erasedValue, error, summonAll}
import scala.compiletime.ops.string.Matches
import scala.deriving.Mirror

/** Safe category plus an optional declared field. Never retain rejected input. */
enum DecodeError:
  case MissingField(name: String)
  case Rejected(ruleText: String, member: Option[String])

  def field: Option[String] = this match
    case MissingField(name) => Some(name)
    case Rejected(_, member) => member

  def rule: String = this match
    case MissingField(name) => s"missing field $name"
    case Rejected(text, _) => text

  private[config] def at(name: String): DecodeError = this match
    case MissingField(_) => MissingField(name)
    case Rejected(text, _) => Rejected(text, Some(name))
end DecodeError

object DecodeError:
  /** Supply a safe description of the broken rule, without any configured value. */
  def apply(rule: String): DecodeError = Rejected(rule, None)

/** Pure reads of one configuration node. No encoder is required. */
trait ConfigDecoder[A]:
  def decode(node: ConfigNode): Result[DecodeError, A]
  private[config] def missing(name: String): Result[DecodeError, A] =
    Result.fail(DecodeError.MissingField(name))
  final def map[B](f: A => B): ConfigDecoder[B] = node => decode(node).map(f)
  final def emap[B](f: A => Result[DecodeError, B]): ConfigDecoder[B] = node =>
    decode(node).flatMap(f)

object ConfigDecoder:
  def apply[A](using instance: ConfigDecoder[A]): ConfigDecoder[A] = instance

  given ConfigDecoder[String] = node =>
    node.value match
      case Value.Text(s) => Result.succeed(s)
      case _ => Result.fail(DecodeError("expected text"))
  given ConfigDecoder[Boolean] = node =>
    node.value match
      case Value.Flag(b) => Result.succeed(b)
      case _ => Result.fail(DecodeError("expected boolean"))
  given ConfigDecoder[Long] = node =>
    node.value match
      case Value.Whole(n) => Result.succeed(n)
      case _ => Result.fail(DecodeError("expected signed 64-bit integer"))
  given ConfigDecoder[Int] = node =>
    node.value match
      case Value.Whole(n) if n.isValidInt => Result.succeed(n.toInt)
      case _ => Result.fail(DecodeError("expected signed 32-bit integer"))
  given ConfigDecoder[TimeLimit] = node =>
    node.value match
      case Value.Text(text) =>
        TimeLimit.parse(text).mapFailure { error =>
          val rule = error.rule match
            case TimeLimitRule.UnknownUnit(_) => "unknown unit"
            case other => other.productPrefix
          DecodeError(s"invalid time limit: $rule")
        }
      case _ => Result.fail(DecodeError("expected time-limit text with a unit"))

  given [A](using decoder: ConfigDecoder[A]): ConfigDecoder[Option[A]] with
    def decode(node: ConfigNode) = decoder.decode(node).map(Some(_))
    override private[config] def missing(name: String) = Result.succeed(None)

  inline def derived[A](using mirror: Mirror.ProductOf[A]): RecordDecoder[A] =
    prepare(
      mirror,
      FieldNames.labels[A],
      summonAll[Tuple.Map[mirror.MirroredElemTypes, ConfigDecoder]].toList.toVector
        .asInstanceOf[Vector[ConfigDecoder[Any]]]
    )
  private[config] def prepare[A](
      mirror: Mirror.ProductOf[A],
      names: Vector[String],
      readers: Vector[ConfigDecoder[Any]]
  ): RecordDecoder[A] =
    new RecordDecoder(mirror, names, readers)
end ConfigDecoder

/** Check the default labels at compile time and any explicit aliases at preparation time. */
object FieldNames:
  private inline def validate[Labels <: Tuple]: Unit =
    inline erasedValue[Labels] match
      case _: EmptyTuple => ()
      case _: (label *: tail) =>
        inline if constValue[Matches[label & String, "[\\p{L}\\p{Nd}_-]+"]] then validate[tail]
        else error("Configuration field names must be single key segments")

  inline def labels[A](using mirror: Mirror.ProductOf[A]): Vector[String] =
    validate[mirror.MirroredElemLabels]
    constValueTuple[mirror.MirroredElemLabels].toList.toVector.asInstanceOf[Vector[String]]

  private[config] def checked(
      names: Vector[String],
      aliases: Map[String, String]
  ): Result[DecodeError, Vector[String]] =
    val keys = names.map(name => aliases.getOrElse(name, name))
    if aliases.keys.exists(k => !names.contains(k)) || keys.exists(k =>
        k.contains('.') || KeyPath.parse(k).isFailure
      ) || keys.distinct.size != keys.size
    then Result.fail(DecodeError("invalid or duplicate field mapping"))
    else Result.succeed(keys)
end FieldNames

/** Prepared flat product reader in constructor order, including the configured field names. */
final class RecordDecoder[A] private[config] (
    mirror: Mirror.ProductOf[A],
    val names: Vector[String],
    readers: Vector[ConfigDecoder[Any]]
) extends ConfigDecoder[A]:
  def aliased(aliases: Map[String, String]): Result[DecodeError, RecordDecoder[A]] =
    FieldNames.checked(names, aliases).map(new RecordDecoder(mirror, _, readers))

  def decode(node: ConfigNode): Result[DecodeError, A] = read(node, None)

  private[config] def read(node: ConfigNode, default: Option[A]): Result[DecodeError, A] =
    node.value match
      case Value.Table(_) =>
        val fields = names.indices.foldLeft(
          Result.succeed(Vector.empty[Any]): Result[DecodeError, Vector[Any]]
        ) { (acc, i) =>
          acc.flatMap { values =>
            val name = names(i)
            val next = node.fields.get(name) match
              case Some(child) => readers(i).decode(child)
              case None =>
                default match
                  case Some(product) =>
                    Result.succeed(product.asInstanceOf[Product].productElement(i))
                  case None => readers(i).missing(name)
            next.mapFailure(_.at(name)).map(values :+ _)
          }
        }
        fields.map(xs => mirror.fromProduct(Tuple.fromArray(xs.toArray)))
      case _ => Result.fail(DecodeError("expected table"))
end RecordDecoder
