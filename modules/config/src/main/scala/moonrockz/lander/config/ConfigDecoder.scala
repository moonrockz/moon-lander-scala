package moonrockz.lander.config

import kyo.{Chunk, Result}
import moonrockz.lander.core.{TimeLimit, TimeLimitRule}
import scala.compiletime.{constValue, constValueTuple, erasedValue, error, summonAll}
import scala.compiletime.ops.string.Matches
import scala.deriving.Mirror

/** Safe category plus optional relative decode path. Never retain rejected input values. */
enum DecodeError:
  case MissingField(name: String)
  case Rejected(ruleText: String, member: Option[String])
  case Nested(path: DecodePath, cause: DecodeError)
  case SecretReference

  def field: Option[String] = this match
    case MissingField(name) => Some(name)
    case Rejected(_, member) => member
    case Nested(path, _) =>
      path.steps.headOption.collect { case PathStep.Field(name) => name }
    case SecretReference => None

  def rule: String = this match
    case MissingField(name) => s"missing field $name"
    case Rejected(text, _) => text
    case Nested(_, cause) => cause.rule
    case SecretReference => "value is a secret reference"

  /** Prepend a decode path step without losing inner field names or list indices. */
  private[config] def prepend(step: PathStep): DecodeError = (step, this) match
    case (PathStep.Field(name), Rejected(text, None)) =>
      Rejected(text, Some(name))
    case (PathStep.Field(name), Rejected(text, Some(inner))) =>
      Nested(
        DecodePath(Vector(PathStep.Field(name), PathStep.Field(inner))),
        Rejected(text, Some(inner))
      )
    case (PathStep.Index(pos), Rejected(text, None)) =>
      Nested(DecodePath(Vector(PathStep.Index(pos))), Rejected(text, None))
    case (PathStep.Index(pos), Rejected(text, Some(inner))) =>
      Nested(
        DecodePath(Vector(PathStep.Index(pos), PathStep.Field(inner))),
        Rejected(text, Some(inner))
      )
    case (step, MissingField(missing)) =>
      Nested(DecodePath(Vector(step)), MissingField(missing))
    case (step, Nested(path, cause)) =>
      Nested(path.prepend(step), cause)
    case (step, SecretReference) =>
      Nested(DecodePath(Vector(step)), SecretReference)

  /** Split into the relative decode path inside the current node and the leaf cause. */
  private[config] def unwrap: (DecodePath, DecodeError) = this match
    case Nested(path, cause) => (path, cause)
    case Rejected(_, Some(member)) => (DecodePath.field(member), this)
    case other => (DecodePath.root, other)
end DecodeError

object DecodeError:
  /** Supply a safe description of the broken rule, without any configured value. */
  def apply(rule: String): DecodeError = Rejected(rule, None)

/** Pure reads of one configuration node. No encoder is required. */
trait ConfigDecoder[A]:
  def decode(node: ConfigNode): Result[DecodeError, A]

  protected[config] def acceptsSecret: Boolean = false

  private[config] def missing(name: String): Result[DecodeError, A] =
    Result.fail(DecodeError.MissingField(name))

  private[config] def decodeWithDefault(
      node: ConfigNode,
      default: Option[A]
  ): Result[DecodeError, A] =
    val _ = default
    decode(node)

  final private[config] def readChecked(
      node: ConfigNode,
      default: Option[A]
  ): Result[DecodeError, A] =
    node.value match
      case Value.Secret(_) if !acceptsSecret => Result.fail(DecodeError.SecretReference)
      case _ => decodeWithDefault(node, default)

  private[config] def collectOrigins(
      prefix: Vector[String],
      node: Option[ConfigNode],
      default: Option[A]
  ): Map[KeyPath, Origin] =
    val source = node.flatMap(_.origin).orElse(default.map(_ => Origin.BindingDefault))
    KeyPath.fromCheckedSegments(prefix).flatMap(kp => source.map(kp -> _)).toMap

  final def map[B](f: A => B): ConfigDecoder[B] =
    val self = this
    new ConfigDecoder[B]:
      override protected[config] def acceptsSecret: Boolean = self.acceptsSecret
      def decode(node: ConfigNode): Result[DecodeError, B] = self.readChecked(node, None).map(f)

  final def emap[B](f: A => Result[DecodeError, B]): ConfigDecoder[B] =
    val self = this
    new ConfigDecoder[B]:
      override protected[config] def acceptsSecret: Boolean = self.acceptsSecret
      def decode(node: ConfigNode): Result[DecodeError, B] = self.readChecked(node, None).flatMap(f)
end ConfigDecoder

object ConfigDecoder:
  private val MaxExactDoubleInt: Long = 1L << 53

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

  given ConfigDecoder[Double] = node =>
    node.value match
      case Value.Decimal(d) if !d.isNaN && !d.isInfinite => Result.succeed(d)
      case Value.Whole(n) if n >= -MaxExactDoubleInt && n <= MaxExactDoubleInt =>
        Result.succeed(n.toDouble)
      case _ => Result.fail(DecodeError("expected finite number"))

  given ConfigDecoder[SecretRef] with
    override protected[config] def acceptsSecret: Boolean = true
    def decode(node: ConfigNode): Result[DecodeError, SecretRef] =
      node.value match
        case Value.Secret(ref) => Result.succeed(ref)
        case _ => Result.fail(DecodeError("expected secret reference"))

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
    override protected[config] def acceptsSecret: Boolean = decoder.acceptsSecret
    def decode(node: ConfigNode): Result[DecodeError, Option[A]] =
      decoder.readChecked(node, None).map(Some(_))
    override private[config] def decodeWithDefault(
        node: ConfigNode,
        default: Option[Option[A]]
    ): Result[DecodeError, Option[A]] =
      decoder.readChecked(node, default.flatten).map(Some(_))
    override private[config] def missing(name: String): Result[DecodeError, Option[A]] =
      Result.succeed(None)
    override private[config] def collectOrigins(
        prefix: Vector[String],
        node: Option[ConfigNode],
        default: Option[Option[A]]
    ): Map[KeyPath, Origin] =
      if node.isEmpty && default.flatten.isEmpty then Map.empty
      else decoder.collectOrigins(prefix, node, default.flatten)
  end given

  given [A](using elemDecoder: ConfigDecoder[A]): ConfigDecoder[Vector[A]] with
    def decode(node: ConfigNode): Result[DecodeError, Vector[A]] =
      node.value match
        case Value.Elements(items) =>
          items.zipWithIndex.foldLeft[Result[DecodeError, Vector[A]]](
            Result.succeed(Vector.empty)
          ) { case (acc, (item, idx)) =>
            acc.flatMap { xs =>
              val elemNode = ConfigNode.fromRawWithOrigins(item, node.rankedOrigins)
              elemDecoder
                .readChecked(elemNode, None)
                .mapFailure(_.prepend(PathStep.Index(idx)))
                .map(xs :+ _)
            }
          }
        case _ => Result.fail(DecodeError("expected sequence"))
  end given

  given [A](using elemDecoder: ConfigDecoder[A]): ConfigDecoder[List[A]] =
    ConfigDecoder[Vector[A]].map(_.toList)

  given [A](using elemDecoder: ConfigDecoder[A]): ConfigDecoder[Chunk[A]] =
    ConfigDecoder[Vector[A]].map(Chunk.from(_))

  given [A](using valueDecoder: ConfigDecoder[A]): ConfigDecoder[Map[String, A]] with
    def decode(node: ConfigNode): Result[DecodeError, Map[String, A]] =
      decodeWithDefault(node, None)

    override private[config] def decodeWithDefault(
        node: ConfigNode,
        default: Option[Map[String, A]]
    ): Result[DecodeError, Map[String, A]] =
      node.value match
        case Value.Table(_) =>
          node.fields.toVector
            .sortBy(_._1)
            .foldLeft[Result[DecodeError, Map[String, A]]](Result.succeed(Map.empty)) {
              case (acc, (key, child)) =>
                acc.flatMap { m =>
                  valueDecoder
                    .readChecked(child, default.flatMap(_.get(key)))
                    .mapFailure(_.prepend(PathStep.Field(key)))
                    .map(m.updated(key, _))
                }
            }
        case _ => Result.fail(DecodeError("expected table"))

    override private[config] def collectOrigins(
        prefix: Vector[String],
        node: Option[ConfigNode],
        default: Option[Map[String, A]]
    ): Map[KeyPath, Origin] =
      node match
        case Some(n) =>
          n.value match
            case Value.Table(_) =>
              n.fields.foldLeft(Map.empty[KeyPath, Origin]) { case (acc, (k, child)) =>
                acc ++ valueDecoder.collectOrigins(
                  prefix :+ k,
                  Some(child),
                  default.flatMap(_.get(k))
                )
              }
            case _ => super.collectOrigins(prefix, node, default)
        case None =>
          default.fold(Map.empty[KeyPath, Origin]) { defaults =>
            defaults.foldLeft(Map.empty[KeyPath, Origin]) { case (acc, (k, v)) =>
              acc ++ valueDecoder.collectOrigins(prefix :+ k, None, Some(v))
            }
          }
  end given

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

/** Prepared product reader in constructor order, supporting nested products, collections, and deep
  * default overlays.
  */
final class RecordDecoder[A] private[config] (
    mirror: Mirror.ProductOf[A],
    val names: Vector[String],
    readers: Vector[ConfigDecoder[Any]]
) extends ConfigDecoder[A]:
  def aliased(aliases: Map[String, String]): Result[DecodeError, RecordDecoder[A]] =
    FieldNames.checked(names, aliases).map(new RecordDecoder(mirror, _, readers))

  def decode(node: ConfigNode): Result[DecodeError, A] = read(node, None)

  override private[config] def decodeWithDefault(
      node: ConfigNode,
      default: Option[A]
  ): Result[DecodeError, A] = read(node, default)

  private[config] def read(node: ConfigNode, default: Option[A]): Result[DecodeError, A] =
    node.value match
      case Value.Secret(_) => Result.fail(DecodeError.SecretReference)
      case Value.Table(_) =>
        val fields = names.indices.foldLeft(
          Result.succeed(Vector.empty[Any]): Result[DecodeError, Vector[Any]]
        ) { (acc, i) =>
          acc.flatMap { values =>
            val name = names(i)
            val childDefault = default.map(_.asInstanceOf[Product].productElement(i))
            val next = node.fields.get(name) match
              case Some(child) =>
                readers(i)
                  .readChecked(child, childDefault)
                  .mapFailure(_.prepend(PathStep.Field(name)))
              case None =>
                childDefault match
                  case Some(fallback) => Result.succeed(fallback)
                  case None => readers(i).missing(name)
            next.map(values :+ _)
          }
        }
        fields.map(xs => mirror.fromProduct(Tuple.fromArray(xs.toArray)))
      case _ => Result.fail(DecodeError("expected table"))

  override private[config] def collectOrigins(
      prefix: Vector[String],
      node: Option[ConfigNode],
      default: Option[A]
  ): Map[KeyPath, Origin] =
    names.indices.foldLeft(Map.empty[KeyPath, Origin]) { (acc, i) =>
      val name = names(i)
      val childNode = node.flatMap(_.fields.get(name))
      val childDefault = default.map(_.asInstanceOf[Product].productElement(i))
      acc ++ readers(i).collectOrigins(prefix :+ name, childNode, childDefault)
    }
end RecordDecoder
