package moonrockz.lander.actors

import kyo.{Instant, Json, Result, Schema, Structure}
import scala.util.control.NonFatal

/** Rejected symbol table index, retained for diagnostics. */
final case class InvalidSymbolId(input: Int)

/** Ion symbol table identifier. Zero denotes the unknown symbol. */
opaque type SymbolId = Int
object SymbolId:
  /** Accept every nonnegative index, including the unknown symbol. */
  def from(value: Int): Result[InvalidSymbolId, SymbolId] =
    if value >= 0 then Result.succeed(value) else Result.fail(InvalidSymbolId(value))
  extension (id: SymbolId) def text: String = "$" + id.toString

/** Immutable event values. Structs retain field order and duplicate names. */
enum IonValue:
  case Null
  case Bool(value: Boolean)
  case Integer(value: BigInt)
  case Decimal(value: BigDecimal)
  case Timestamp(value: Instant)
  case Text(value: String)
  case Symbol(id: SymbolId)
  case Items(values: Vector[IonValue])
  case Struct(fields: Vector[(String, IonValue)])
  case Annotated(names: Vector[String], value: IonValue)

object IonValue:
  private[actors] def fromJson(value: Structure.Value): IonValue =
    import Structure.Value
    value match
      case Value.Null => Null
      case Value.Bool(b) => Bool(b)
      case Value.Str(s) => Text(s)
      case Value.Integer(n) => Integer(n)
      case Value.BigNum(n) => Decimal(n)
      case Value.Decimal(n) => Decimal(BigDecimal(n))
      case Value.Sequence(values) => Items(values.iterator.map(fromJson).toVector)
      case Value.Record(fields) => Struct(fields.iterator.map((k, v) => k -> fromJson(v)).toVector)
      case _ => throw new IllegalArgumentException("Expected a JSON value")

/** Protocol evidence for a pure conversion that preserves Ion-specific values. */
trait ToIon[-M]:
  def toIon(message: M): IonValue

/** A synchronous, pure disclosure function. Defects fail closed without exposing the message. */
final class PayloadPolicy[-M] private (encode: M => Option[IonValue]):
  def apply(message: M): Option[IonValue] =
    try encode(message)
    catch case NonFatal(_) => None

  /** Select public data from a larger envelope before encoding. */
  def contramap[A](project: A => M): PayloadPolicy[A] =
    new PayloadPolicy(a => apply(project(a)))

object PayloadPolicy:
  val omit: PayloadPolicy[Any] = new PayloadPolicy(_ => None)
  val default: PayloadPolicy[Any] = omit

  /** Disclose only the fields chosen by this pure, non-blocking function. */
  def custom[M](encode: M => IonValue): PayloadPolicy[M] =
    new PayloadPolicy(m => Option(encode(m)))

  /** Use the protocol's native Ion representation. */
  def ion[M](using encoder: ToIon[M]): PayloadPolicy[M] = custom(encoder.toIon)

  /** Bridge the full schema-derived JSON representation into immutable Ion values. */
  def json[M: Schema]: PayloadPolicy[M] =
    custom(m =>
      IonValue.fromJson(Json.decodeBytes[Structure.Value](Json.encodeBytes(m)).getOrThrow)
    )
end PayloadPolicy
