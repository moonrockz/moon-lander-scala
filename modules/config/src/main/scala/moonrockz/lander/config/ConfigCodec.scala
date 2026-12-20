package moonrockz.lander.config

import kyo.{Chunk, Result}
import moonrockz.lander.core.TimeLimit
import scala.compiletime.{erasedValue, summonInline}
import scala.deriving.Mirror

/** Values are format independent. An omitted optional record member has no entry in the map; `Null`
  * preserves explicit absent optional elements inside sequences, maps, or standalone values.
  */
enum ConfigValue:
  case Null
  case Text(value: String)
  case Flag(value: Boolean)
  case Whole(value: Long)
  case Decimal(value: Double)
  case Sequence(items: Vector[ConfigValue])
  case Record(fields: Map[String, ConfigValue])

/** Pure conversion to an immutable configuration value, independent of rendering and I/O. */
trait ConfigEncoder[A]:
  def encode(value: A): ConfigValue
  final def contramap[B](f: B => A): ConfigEncoder[B] = value => encode(f(value))

object ConfigEncoder:
  def apply[A](using instance: ConfigEncoder[A]): ConfigEncoder[A] = instance
  given ConfigEncoder[String] = v => ConfigValue.Text(v)
  given ConfigEncoder[Boolean] = v => ConfigValue.Flag(v)
  given ConfigEncoder[Int] = n => ConfigValue.Whole(n.toLong)
  given ConfigEncoder[Long] = v => ConfigValue.Whole(v)
  given ConfigEncoder[Double] = d => ConfigValue.Decimal(d)
  given ConfigEncoder[TimeLimit] = limit => ConfigValue.Text(limit.canonical)

  given [A](using elemEncoder: ConfigEncoder[A]): ConfigEncoder[Vector[A]] =
    xs => ConfigValue.Sequence(xs.map(elemEncoder.encode))

  given [A](using elemEncoder: ConfigEncoder[A]): ConfigEncoder[List[A]] =
    xs => ConfigValue.Sequence(xs.iterator.map(elemEncoder.encode).toVector)

  given [A](using elemEncoder: ConfigEncoder[A]): ConfigEncoder[Chunk[A]] =
    xs => ConfigValue.Sequence(xs.toVector.map(elemEncoder.encode))

  given [A](using valueEncoder: ConfigEncoder[A]): ConfigEncoder[Map[String, A]] =
    m => ConfigValue.Record(m.view.mapValues(valueEncoder.encode).toMap)

  // Option is a field policy. A missing member has no scalar representation.
  private inline def field[A]: A => Option[ConfigValue] =
    inline erasedValue[A] match
      case _: Option[t] =>
        val encoder = summonInline[ConfigEncoder[t]]
        (a: A) => a.asInstanceOf[Option[t]].map(encoder.encode)
      case _ =>
        val encoder = summonInline[ConfigEncoder[A]]
        (a: A) => Some(encoder.encode(a))

  private inline def writers[T <: Tuple]: List[Any => Option[ConfigValue]] =
    inline erasedValue[T] match
      case _: EmptyTuple => Nil
      case _: (head *: tail) =>
        field[head].asInstanceOf[Any => Option[ConfigValue]] :: writers[tail]

  inline def derived[A](using mirror: Mirror.ProductOf[A]): RecordEncoder[A] =
    prepare[A](FieldNames.labels[A], writers[mirror.MirroredElemTypes].toVector)
  private[config] def prepare[A](
      names: Vector[String],
      writers: Vector[Any => Option[ConfigValue]]
  ): RecordEncoder[A] =
    new RecordEncoder[A](names, writers)
end ConfigEncoder

/** A product writer that emits only declared fields and omits absent options. */
final class RecordEncoder[A] private[config] (
    val names: Vector[String],
    writers: Vector[Any => Option[ConfigValue]]
) extends ConfigEncoder[A]:
  def aliased(aliases: Map[String, String]): Result[DecodeError, RecordEncoder[A]] =
    FieldNames.checked(names, aliases).map(renamed)

  private[config] def renamed(keys: Vector[String]): RecordEncoder[A] =
    new RecordEncoder(keys, writers)

  def encode(value: A): ConfigValue =
    val product = value.asInstanceOf[Product]
    ConfigValue.Record(
      names.indices.iterator
        .flatMap(i => writers(i)(product.productElement(i)).map(names(i) -> _))
        .toMap
    )
end RecordEncoder

/** Bidirectional conversion. Decoding an encoded value must recover an equal value. */
trait ConfigCodec[A] extends ConfigDecoder[A] with ConfigEncoder[A]:
  final def imap[B](read: A => B)(write: B => A): ConfigCodec[B] =
    ConfigCodec.from(map(read), contramap(write))

object ConfigCodec:
  def apply[A](using instance: ConfigCodec[A]): ConfigCodec[A] = instance
  def from[A](reader: ConfigDecoder[A], writer: ConfigEncoder[A]): ConfigCodec[A] =
    new ConfigCodec[A]:
      override protected[config] def acceptsSecret: Boolean = reader.acceptsSecret
      def encode(value: A) = writer.encode(value)
      def decode(node: ConfigNode) = reader.decode(node)
      override private[config] def decodeWithDefault(
          node: ConfigNode,
          default: Option[A]
      ): Result[DecodeError, A] = reader.decodeWithDefault(node, default)
      override private[config] def collectOrigins(
          prefix: Vector[String],
          node: Option[ConfigNode],
          default: Option[A]
      ): Map[KeyPath, Origin] = reader.collectOrigins(prefix, node, default)

  given [A](using reader: ConfigDecoder[A], writer: ConfigEncoder[A]): ConfigCodec[A] =
    from(reader, writer)

  inline def derived[A](using Mirror.ProductOf[A]): RecordCodec[A] =
    prepare(ConfigDecoder.derived[A], ConfigEncoder.derived[A])

  private[config] def prepare[A](
      decoder: RecordDecoder[A],
      encoder: RecordEncoder[A]
  ): RecordCodec[A] =
    new RecordCodec(decoder, encoder)
end ConfigCodec

/** Shared checked field mapping for both directions of a flat or nested product. */
final class RecordCodec[A] private[config] (
    val decoder: RecordDecoder[A],
    encoder: RecordEncoder[A]
) extends ConfigCodec[A]:
  def decode(node: ConfigNode): Result[DecodeError, A] = decoder.decode(node)
  def encode(value: A): ConfigValue = encoder.encode(value)

  override private[config] def decodeWithDefault(
      node: ConfigNode,
      default: Option[A]
  ): Result[DecodeError, A] = decoder.decodeWithDefault(node, default)

  override private[config] def collectOrigins(
      prefix: Vector[String],
      node: Option[ConfigNode],
      default: Option[A]
  ): Map[KeyPath, Origin] = decoder.collectOrigins(prefix, node, default)

  def aliased(aliases: Map[String, String]): Result[DecodeError, RecordCodec[A]] =
    decoder.aliased(aliases).map(read => new RecordCodec(read, encoder.renamed(read.names)))
end RecordCodec
