package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result

/** Fault raised when constructing an invalid `HubValue` or `HubMap`. */
enum HubValueError derives CanEqual:
  case DuplicateKey(key: String)
  case NotFinite(value: Double)

  /** Human-readable description of the construction fault. */
  def message: String = this match
    case DuplicateKey(key) => s"The map already has the key \"$key\""
    case NotFinite(value) => s"The double $value is not finite; a payload value must be finite"

/** Validated finite IEEE-754 double (neither NaN nor infinite). */
opaque type FiniteDouble = Double

object FiniteDouble:
  given CanEqual[FiniteDouble, FiniteDouble] = CanEqual.derived
  given Ordering[FiniteDouble] = Ordering.Double.IeeeOrdering

  /** Parse a finite double. */
  def parse(value: Double): Result[HubValueError, FiniteDouble] =
    if value.isNaN || value.isInfinite then Result.fail(HubValueError.NotFinite(value))
    else Result.succeed(value)

  extension (d: FiniteDouble)
    /** Underlying finite double value. */
    def value: Double = d

/** Immutable map of unique string keys to `HubValue`, preserving insertion order. */
final case class HubMap private (entries: Vector[(String, HubValue)]) derives CanEqual:
  /** Append `(key, value)` if `key` is not already present. */
  def add(key: String, value: HubValue): Result[HubValueError, HubMap] =
    if entries.exists(_._1 == key) then Result.fail(HubValueError.DuplicateKey(key))
    else Result.succeed(HubMap(entries :+ (key -> value)))

  /** Look up `key` by exact string match. */
  def get(key: String): Option[HubValue] =
    entries.collectFirst { case (k, v) if k == key => v }

  /** Look up `key` by exact match first, falling back to ASCII case-insensitive match (matching
    * `System.Text.Json` `PropertyNameCaseInsensitive`).
    */
  def getIgnoreCase(key: String): Option[HubValue] =
    get(key).orElse {
      val lower = HubMap.toAsciiLower(key)
      entries.collectFirst { case (k, v) if HubMap.toAsciiLower(k) == lower => v }
    }

  /** Keys in insertion order. */
  def keys: Vector[String] = entries.map(_._1)

  /** Number of entries. */
  def size: Int = entries.size

  /** True when the map holds no entries. */
  def isEmpty: Boolean = entries.isEmpty
end HubMap

object HubMap:
  /** Empty `HubMap`. */
  val Empty: HubMap = HubMap(Vector.empty)

  /** Construct a `HubMap` from ordered key-value pairs, rejecting duplicate keys. */
  def from(entries: Iterable[(String, HubValue)]): Result[HubValueError, HubMap] =
    val seen = scala.collection.mutable.HashSet.empty[String]
    val builder = Vector.newBuilder[(String, HubValue)]
    val it = entries.iterator
    while it.hasNext do
      val pair = it.next()
      if !seen.add(pair._1) then return Result.fail(HubValueError.DuplicateKey(pair._1))
      builder += pair
    Result.succeed(HubMap(builder.result()))

  private[signalr] def toAsciiLower(s: String): String =
    val sb = new StringBuilder(s.length)
    var i = 0
    while i < s.length do
      val c = s.charAt(i)
      sb.append(if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)
      i += 1
    sb.toString
end HubMap

/** High-level kind of a `HubValue`, used in typed codec errors. */
enum ValueKind derives CanEqual:
  case Null
  case Bool
  case Integer
  case Double
  case String
  case Bytes
  case Timestamp
  case Array
  case Map

  /** Human-readable label for error messages. */
  def label: String = this match
    case Null => "null"
    case Bool => "a boolean"
    case Integer => "an integer"
    case Double => "a number"
    case String => "a string"
    case Bytes => "bytes"
    case Timestamp => "a timestamp"
    case Array => "an array"
    case Map => "an object"
end ValueKind

/** Format-neutral SignalR payload value tree.
  *
  * `UInt64` stores an unsigned 64-bit integer in a `Long` bit pattern, compared and formatted with
  * `java.lang.Long.compareUnsigned` / `toUnsignedString`.
  */
enum HubValue derives CanEqual:
  case Null
  case Bool(value: Boolean)
  case Int64(value: Long)
  case UInt64(unsignedBits: Long)
  case DoubleVal(value: FiniteDouble)
  case Str(value: String)
  case Bytes(value: Chunk[Byte])
  case TimestampVal(value: Timestamp)
  case Arr(items: Vector[HubValue])
  case Obj(map: HubMap)

  /** High-level value kind (`Int64` and `UInt64` both report `ValueKind.Integer`). */
  def kind: ValueKind = this match
    case Null => ValueKind.Null
    case Bool(_) => ValueKind.Bool
    case Int64(_) | UInt64(_) => ValueKind.Integer
    case DoubleVal(_) => ValueKind.Double
    case Str(_) => ValueKind.String
    case Bytes(_) => ValueKind.Bytes
    case TimestampVal(_) => ValueKind.Timestamp
    case Arr(_) => ValueKind.Array
    case Obj(_) => ValueKind.Map

  /** Serialize to compact JSON text iteratively without call-stack recursion. */
  def toJsonText: String = JsonWire.writeHubValue(this)
end HubValue

object HubValue:
  /** Construct an array `HubValue` from items. */
  def array(items: HubValue*): HubValue = Arr(items.toVector)

  /** Parse JSON text into a `HubValue` enforcing `maxDepth` iteratively. */
  def parseJson(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, HubValue] =
    JsonWire.parse(text, maxDepth).flatMap(JsonWire.toHubValue(_, maxDepth))
