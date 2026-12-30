package moonrockz.lander.notebooks

import kyo.{Chunk, Json, LimitExceededException, Result, Structure}
import scala.collection.immutable.ListMap
import scala.collection.mutable

/** Validated UTF-16 string containing only Unicode scalar values (no unpaired surrogates). */
opaque type ScalarString = String
object ScalarString:
  val Empty: ScalarString = ""

  def parse(raw: String): Result[JsonError, ScalarString] =
    if JsonCodec.hasUnpairedSurrogate(raw) then
      Result.fail(JsonError.InvalidUnicode("unpaired UTF-16 surrogate in JSON string"))
    else Result.succeed(raw)

  private[notebooks] def unsafe(raw: String): ScalarString = raw

  given CanEqual[ScalarString, ScalarString] = CanEqual.derived

  extension (self: ScalarString) def value: String = self

/** Validated positive byte/character limit for JSON source text. */
opaque type MaxSourceBytes = Int
object MaxSourceBytes:
  val Default: MaxSourceBytes = 8_388_608

  def parse(value: Int): Result[String, MaxSourceBytes] =
    if value > 0 then Result.succeed(value)
    else Result.fail(s"maxSource must be positive: $value")

  given CanEqual[MaxSourceBytes, MaxSourceBytes] = CanEqual.derived

  extension (self: MaxSourceBytes) def value: Int = self

/** Validated positive node count limit for JSON parsing and `Structure.Value` conversion. */
opaque type MaxJsonNodes = Int
object MaxJsonNodes:
  val Default: MaxJsonNodes = 100_000

  def parse(value: Int): Result[String, MaxJsonNodes] =
    if value > 0 then Result.succeed(value)
    else Result.fail(s"maxNodes must be positive: $value")

  given CanEqual[MaxJsonNodes, MaxJsonNodes] = CanEqual.derived

  extension (self: MaxJsonNodes) def value: Int = self

/** Validated positive container nesting depth limit for JSON parsing and conversion. */
opaque type MaxJsonDepth = Int
object MaxJsonDepth:
  val Default: MaxJsonDepth = 256

  def parse(value: Int): Result[String, MaxJsonDepth] =
    if value > 0 then Result.succeed(value)
    else Result.fail(s"maxDepth must be positive: $value")

  given CanEqual[MaxJsonDepth, MaxJsonDepth] = CanEqual.derived

  extension (self: MaxJsonDepth) def value: Int = self

/** Validated positive character length limit for a single JSON numeric token. */
opaque type MaxNumberLength = Int
object MaxNumberLength:
  val Default: MaxNumberLength = 4_096

  def parse(value: Int): Result[String, MaxNumberLength] =
    if value > 0 then Result.succeed(value)
    else Result.fail(s"maxNumberLength must be positive: $value")

  given CanEqual[MaxNumberLength, MaxNumberLength] = CanEqual.derived

  extension (self: MaxNumberLength) def value: Int = self

/** Explicit positive bounds protecting notebook JSON parsing and Kyo `Structure.Value` conversion.
  */
final case class JsonLimits(
    maxSource: MaxSourceBytes = MaxSourceBytes.Default,
    maxNodes: MaxJsonNodes = MaxJsonNodes.Default,
    maxDepth: MaxJsonDepth = MaxJsonDepth.Default,
    maxNumberLength: MaxNumberLength = MaxNumberLength.Default
) derives CanEqual

object JsonLimits:
  val Default: JsonLimits = JsonLimits()

/** Typed JSON parsing or Kyo `Structure.Value` conversion failure. */
enum JsonError derives CanEqual:
  case SyntaxError(detail: String)
  case DuplicateKey(key: String, path: JsonPath)
  case InvalidNumber(token: String)
  case InvalidUnicode(detail: String)
  case LimitExceeded(detail: String)
  case UnsupportedStructure(path: JsonPath, reason: String)

  def message: String = this match
    case SyntaxError(msg) => msg
    case DuplicateKey(key, path) => s"${path.value}: duplicate JSON object key '$key'"
    case InvalidNumber(token) => s"invalid JSON number: $token"
    case InvalidUnicode(msg) => msg
    case LimitExceeded(msg) => msg
    case UnsupportedStructure(path, reason) => s"${path.value}: $reason"
end JsonError

/** Validated exact RFC 8259 JSON number preserving its lexical token.
  *
  * Mathematical predicates (`isNonNegativeInteger`, `toExactInt`, `toExactLong`) operate
  * algebraically on the parsed decimal mantissa and exponent, never expanding unbounded exponents
  * like `1e99999999999999999999` and never overflowing signed `Long` arithmetic.
  */
final class JsonNumber private[notebooks] (
    val token: String,
    private[notebooks] val negative: Boolean,
    private[notebooks] val digits: JsonNumber.MantissaDigits,
    private[notebooks] val scale: Long
):
  def isZero: Boolean = digits.raw == "0"

  def isNegative: Boolean = negative && !isZero

  def isInteger: Boolean = isZero || scale <= 0L

  def isNonNegativeInteger: Boolean = !isNegative && isInteger

  /** Convert to an exact 32-bit signed `Int` when integral and within
    * `[Int.MinValue, Int.MaxValue]`.
    */
  def toExactInt: Option[Int] =
    if isZero then Some(0)
    else if !isInteger || scale < -10L || digits.raw.length > 10 then None
    else
      val trailingZeros = (-scale).toInt
      val totalDigits = digits.raw.length + trailingZeros
      if totalDigits > 10 then None
      else
        val expanded = digits.raw + ("0" * trailingZeros)
        val signed = if negative then "-" + expanded else expanded
        val parsed = signed.toLong
        if parsed >= Int.MinValue.toLong && parsed <= Int.MaxValue.toLong then Some(parsed.toInt)
        else None

  /** Convert to an exact 64-bit signed `Long` when integral and within
    * `[Long.MinValue, Long.MaxValue]`.
    */
  def toExactLong: Option[Long] =
    if isZero then Some(0L)
    else if !isInteger || scale < -19L || digits.raw.length > 19 then None
    else
      val trailingZeros = (-scale).toInt
      val totalDigits = digits.raw.length + trailingZeros
      if totalDigits > 19 then None
      else
        val expanded = digits.raw + ("0" * trailingZeros)
        val signed = if negative then "-" + expanded else expanded
        val parsed = BigInt(signed)
        if parsed >= JsonNumber.MinLongBigInt && parsed <= JsonNumber.MaxLongBigInt then
          Some(parsed.toLong)
        else None

  /** Convert to an exact 32-bit non-negative `Int` in `[0, Int.MaxValue]`. */
  def toExactNonNegativeInt: Option[Int] =
    toExactInt.filter(_ >= 0)

  /** Convert to an exact finite `Double` when representable without overflow to Infinity. */
  def toFiniteDouble: Option[Double] =
    val parsed = token.toDouble
    if parsed.isNaN || parsed.isInfinite then None else Some(parsed)

  /** Convert to `BigDecimal` when the exponent scale is safely bounded (`|scale| <= 1000`). */
  def toBoundedBigDecimal: Option[BigDecimal] =
    if isZero then Some(BigDecimal(0))
    else if scale < -1000L || scale > 1000L then None
    else
      try Some(BigDecimal(token))
      catch case _: NumberFormatException => None

  override def equals(that: Any): Boolean =
    that match
      case other: JsonNumber => this.token == other.token
      case _ => false

  override def hashCode: Int = token.hashCode

  override def toString: String = token
end JsonNumber

object JsonNumber:
  private[notebooks] opaque type MantissaDigits = String
  private[notebooks] object MantissaDigits:
    val Zero: MantissaDigits = "0"
    val One: MantissaDigits = "1"
    def unsafe(raw: String): MantissaDigits = raw
    extension (self: MantissaDigits) def raw: String = self

  private val MinLongBigInt: BigInt = BigInt(Long.MinValue)
  private val MaxLongBigInt: BigInt = BigInt(Long.MaxValue)

  given CanEqual[JsonNumber, JsonNumber] = CanEqual.derived

  val Zero: JsonNumber = new JsonNumber("0", false, MantissaDigits.Zero, 0L)
  val One: JsonNumber = new JsonNumber("1", false, MantissaDigits.One, 0L)

  def fromInt(value: Int): JsonNumber =
    if value == 0 then Zero
    else if value == 1 then One
    else
      val s = value.toString
      val neg = value < 0
      val raw = if neg then s.substring(1) else s
      fromNormalized(s, neg, MantissaDigits.unsafe(raw), 0L)

  def fromLong(value: Long): JsonNumber =
    if value == 0L then Zero
    else if value == 1L then One
    else
      val s = value.toString
      val neg = value < 0L
      val raw = if neg then s.substring(1) else s
      fromNormalized(s, neg, MantissaDigits.unsafe(raw), 0L)

  def fromDouble(
      value: Double,
      maxNumberLength: MaxNumberLength = MaxNumberLength.Default
  ): Result[JsonError, JsonNumber] =
    if value.isNaN || value.isInfinite then Result.fail(JsonError.InvalidNumber(value.toString))
    else
      val token = if value == 0.0 then "0" else value.toString
      parse(token, maxNumberLength)

  def parse(
      token: String,
      maxNumberLength: MaxNumberLength = MaxNumberLength.Default
  ): Result[JsonError, JsonNumber] =
    val len = token.length
    val maxLen = maxNumberLength.value
    if len == 0 then Result.fail(JsonError.InvalidNumber(token))
    else if len > maxLen then
      Result.fail(JsonError.LimitExceeded(s"JSON number length $len exceeds limit $maxLen"))
    else
      var i = 0
      val negative = token.charAt(i) == '-'
      if negative then i += 1
      if i >= len then return Result.fail(JsonError.InvalidNumber(token))
      val intStart = i
      if token.charAt(i) == '0' then i += 1
      else if token.charAt(i) >= '1' && token.charAt(i) <= '9' then
        while i < len && token.charAt(i) >= '0' && token.charAt(i) <= '9' do i += 1
      else return Result.fail(JsonError.InvalidNumber(token))
      val intPart = token.substring(intStart, i)

      var fracPart = ""
      if i < len && token.charAt(i) == '.' then
        i += 1
        val fracStart = i
        while i < len && token.charAt(i) >= '0' && token.charAt(i) <= '9' do i += 1
        if i == fracStart then return Result.fail(JsonError.InvalidNumber(token))
        fracPart = token.substring(fracStart, i)

      var exp: Long = 0L
      var expState = ExpState.Exact
      if i < len && (token.charAt(i) == 'e' || token.charAt(i) == 'E') then
        i += 1
        if i >= len then return Result.fail(JsonError.InvalidNumber(token))
        val expNeg = token.charAt(i) == '-'
        if expNeg || token.charAt(i) == '+' then i += 1
        val expStart = i
        while i < len && token.charAt(i) >= '0' && token.charAt(i) <= '9' do
          val d = (token.charAt(i) - '0').toLong
          if expState == ExpState.Exact then
            if exp > (Long.MaxValue - d) / 10L then expState = ExpState.Overflow
            else exp = exp * 10L + d
          i += 1
        if i == expStart then return Result.fail(JsonError.InvalidNumber(token))
        if expNeg then exp = if expState == ExpState.Overflow then Long.MinValue else -exp
        else if expState == ExpState.Overflow then exp = Long.MaxValue
      end if

      if i != len then Result.fail(JsonError.InvalidNumber(token))
      else
        val combined = intPart + fracPart
        var lead = 0
        while lead < combined.length && combined.charAt(lead) == '0' do lead += 1
        if lead == combined.length then
          Result.succeed(new JsonNumber(token, negative, MantissaDigits.Zero, 0L))
        else
          var trail = combined.length
          while trail > lead && combined.charAt(trail - 1) == '0' do trail -= 1
          val trimmedZeros = (combined.length - trail).toLong
          val stripped = combined.substring(lead, trail)
          val rawScale = fracPart.length.toLong - trimmedZeros
          val finalScale =
            if exp == Long.MaxValue then Long.MinValue
            else if exp == Long.MinValue then Long.MaxValue
            else
              val s = BigInt(rawScale) - BigInt(exp)
              if s > MaxLongBigInt then Long.MaxValue
              else if s < MinLongBigInt then Long.MinValue
              else s.toLong
          Result.succeed(
            new JsonNumber(token, negative, MantissaDigits.unsafe(stripped), finalScale)
          )
        end if
      end if
    end if
  end parse

  private enum ExpState:
    case Exact
    case Overflow

  private def fromNormalized(
      token: String,
      negative: Boolean,
      rawDigits: MantissaDigits,
      rawScale: Long
  ): JsonNumber =
    val digits: String = rawDigits
    var trail = digits.length
    while trail > 1 && digits.charAt(trail - 1) == '0' do trail -= 1
    val trimmed = (digits.length - trail).toLong
    new JsonNumber(
      token,
      negative,
      MantissaDigits.unsafe(digits.substring(0, trail)),
      rawScale - trimmed
    )
  end fromNormalized
end JsonNumber

/** Immutable RFC 8259 JSON value preserving key order, Unicode scalars, and exact numbers. */
enum JsonValue derives CanEqual:
  case Null
  case Bool(value: Boolean)
  case Num(value: JsonNumber)
  case Str(value: ScalarString)
  case Arr(items: Vector[JsonValue])
  case Obj(fields: ListMap[ScalarString, JsonValue])

  def render: String = JsonCodec.render(this)

  def toStructureValue(
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, Structure.Value] =
    JsonCodec.toStructureValue(this, limits)

object JsonValue:
  val emptyObject: JsonValue.Obj = JsonValue.Obj(ListMap.empty)
  val emptyArray: JsonValue.Arr = JsonValue.Arr(Vector.empty)

  extension (self: JsonValue.Obj)
    def get(key: String): Option[JsonValue] =
      if JsonCodec.hasUnpairedSurrogate(key) then None
      else self.fields.get(ScalarString.unsafe(key))

    def contains(key: String): Boolean =
      get(key).isDefined

    private[notebooks] def updatedLiteral(key: String, value: JsonValue): JsonValue.Obj =
      JsonValue.Obj(self.fields.updated(ScalarString.unsafe(key), value))

  def str(raw: String): Result[JsonError, JsonValue.Str] =
    ScalarString.parse(raw).map(JsonValue.Str.apply)

  def obj(entries: (String, JsonValue)*): Result[JsonError, JsonValue.Obj] =
    val builder = ListMap.newBuilder[ScalarString, JsonValue]
    val seen = mutable.HashSet.empty[String]
    val it = entries.iterator
    while it.hasNext do
      val (k, v) = it.next()
      ScalarString.parse(k) match
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
        case Result.Success(sk) =>
          if !seen.add(k) then return Result.fail(JsonError.DuplicateKey(k, JsonPath.Root.field(k)))
          builder += (sk -> v)
    Result.succeed(JsonValue.Obj(builder.result()))

  private[notebooks] def unsafeStr(raw: String): JsonValue.Str =
    JsonValue.Str(ScalarString.unsafe(raw))

  private[notebooks] def unsafeObj(entries: (String, JsonValue)*): JsonValue.Obj =
    JsonValue.Obj(ListMap.from(entries.map((k, v) => ScalarString.unsafe(k) -> v)))

  def arr(items: JsonValue*): JsonValue.Arr =
    JsonValue.Arr(items.toVector)

  def fromInt(value: Int): JsonValue = JsonValue.Num(JsonNumber.fromInt(value))

  def fromLong(value: Long): JsonValue = JsonValue.Num(JsonNumber.fromLong(value))

  def parse(
      source: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, JsonValue] =
    JsonCodec.parse(source, limits)

  def fromStructureValue(
      value: Structure.Value,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, JsonValue] =
    JsonCodec.fromStructureValue(value, limits)
end JsonValue

/** JSON codec backed directly by `kyo.Json` (`kyo-schema-json`) with duplicate-key, Unicode-scalar,
  * and explicit depth/size bounds validation.
  */
object JsonCodec:
  /** True when `text` contains an unpaired UTF-16 high or low surrogate code unit. */
  def hasUnpairedSurrogate(text: String): Boolean =
    val len = text.length
    var i = 0
    while i < len do
      val c = text.charAt(i)
      if Character.isHighSurrogate(c) then
        if i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1)) then i += 2
        else return true
      else if Character.isLowSurrogate(c) then return true
      else i += 1
    false

  /** Parse strict RFC 8259 JSON via `kyo.Json`, enforcing bounds, scalar Unicode, and unique keys.
    */
  def parse(
      source: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, JsonValue] =
    if source.length > limits.maxSource.value then
      Result.fail(
        JsonError.LimitExceeded(
          s"JSON source length ${source.length} exceeds limit ${limits.maxSource.value}"
        )
      )
    else if hasUnpairedSurrogate(source) then
      Result.fail(JsonError.InvalidUnicode("unpaired UTF-16 surrogate in JSON input"))
    else
      Json.decode[Structure.Value](source, maxDepth = limits.maxDepth.value) match
        case Result.Success(sv) =>
          fromStructureValue(sv, limits)
        case Result.Failure(err: LimitExceededException) =>
          Result.fail(JsonError.LimitExceeded(err.getMessage))
        case Result.Failure(err) =>
          val msg = Option(err.getMessage).getOrElse(err.toString)
          if msg.toLowerCase(java.util.Locale.ROOT).contains("surrogate") then
            Result.fail(JsonError.InvalidUnicode(msg))
          else Result.fail(JsonError.SyntaxError(msg))
        case Result.Panic(ex: NumberFormatException) =>
          Result.fail(JsonError.InvalidNumber(Option(ex.getMessage).getOrElse("number overflow")))
        case Result.Panic(ex) =>
          Result.Panic(ex)

  /** Render a `JsonValue` via `kyo.Json.encode`. */
  def render(value: JsonValue): String =
    toStructureValueUnchecked(value) match
      case Result.Success(sv) => Json.encode(sv)
      case _ =>
        throw new IllegalArgumentException(
          "JsonValue contains a number outside kyo.Json Structure.Value range"
        )

  /** Render a JSON-quoted string literal via `kyo.Json.encode`. */
  def quoteString(value: String): String =
    Json.encode(value)

  private enum ToSvFrame:
    case Enter(value: JsonValue, path: JsonPath, depth: Int)
    case FinishArr(count: Int)
    case FinishObj(keys: Vector[String])

  private def toStructureValueUnchecked(value: JsonValue): Result[JsonError, Structure.Value] =
    toStructureValue(
      value,
      JsonLimits(
        maxNodes = MaxJsonNodes.parse(Int.MaxValue).getOrElse(MaxJsonNodes.Default),
        maxDepth = MaxJsonDepth.parse(Int.MaxValue).getOrElse(MaxJsonDepth.Default)
      )
    )

  /** Iterative bounded conversion from `JsonValue` to Kyo `Structure.Value`. */
  def toStructureValue(
      value: JsonValue,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, Structure.Value] =
    val work = mutable.ArrayBuffer[ToSvFrame](ToSvFrame.Enter(value, JsonPath.Root, 0))
    val out = mutable.ArrayBuffer.empty[Structure.Value]
    var nodes = 0
    val maxNodes = limits.maxNodes.value
    val maxDepth = limits.maxDepth.value

    while work.nonEmpty do
      work.remove(work.size - 1) match
        case ToSvFrame.Enter(v, path, depth) =>
          nodes += 1
          if nodes > maxNodes then
            return Result.fail(JsonError.LimitExceeded(s"node count exceeds limit $maxNodes"))
          v match
            case JsonValue.Null => out += Structure.Value.Null
            case JsonValue.Bool(b) => out += Structure.Value.Bool(b)
            case JsonValue.Str(s) => out += Structure.Value.Str(s.value)
            case JsonValue.Num(n) =>
              n.toExactLong match
                case Some(l) => out += Structure.Value.Integer(l)
                case None =>
                  n.toBoundedBigDecimal match
                    case Some(bd) => out += Structure.Value.BigNum(bd)
                    case None =>
                      n.toFiniteDouble match
                        case Some(d) => out += Structure.Value.Decimal(d)
                        case None =>
                          return Result.fail(
                            JsonError.UnsupportedStructure(
                              path,
                              s"number ${n.token} cannot be represented as a finite JSON number"
                            )
                          )
            case JsonValue.Arr(items) =>
              if depth + 1 > maxDepth then
                return Result.fail(JsonError.LimitExceeded(s"depth exceeds limit $maxDepth"))
              work += ToSvFrame.FinishArr(items.size)
              var idx = items.size - 1
              while idx >= 0 do
                work += ToSvFrame.Enter(items(idx), path.index(idx), depth + 1)
                idx -= 1
            case JsonValue.Obj(fields) =>
              if depth + 1 > maxDepth then
                return Result.fail(JsonError.LimitExceeded(s"depth exceeds limit $maxDepth"))
              val entries = fields.toVector
              work += ToSvFrame.FinishObj(entries.map(_._1.value))
              var idx = entries.size - 1
              while idx >= 0 do
                val (k, fv) = entries(idx)
                work += ToSvFrame.Enter(fv, path.field(k.value), depth + 1)
                idx -= 1
          end match
        case ToSvFrame.FinishArr(count) =>
          val arr = new Array[Structure.Value](count)
          var idx = count - 1
          while idx >= 0 do
            arr(idx) = out.remove(out.size - 1)
            idx -= 1
          out += Structure.Value.Sequence(Chunk.from(arr))
        case ToSvFrame.FinishObj(keys) =>
          val count = keys.size
          val pairs = new Array[(String, Structure.Value)](count)
          var idx = count - 1
          while idx >= 0 do
            pairs(idx) = (keys(idx), out.remove(out.size - 1))
            idx -= 1
          out += Structure.Value.Record(Chunk.from(pairs))
    end while
    Result.succeed(out.remove(out.size - 1))
  end toStructureValue

  private enum FromSvFrame:
    case Enter(value: Structure.Value, path: JsonPath, depth: Int)
    case FinishArr(count: Int)
    case FinishObj(keys: Vector[ScalarString])

  /** Iterative bounded conversion from Kyo `Structure.Value` to `JsonValue`. */
  def fromStructureValue(
      value: Structure.Value,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, JsonValue] =
    val work = mutable.ArrayBuffer[FromSvFrame](FromSvFrame.Enter(value, JsonPath.Root, 0))
    val out = mutable.ArrayBuffer.empty[JsonValue]
    var nodes = 0
    val maxNodes = limits.maxNodes.value
    val maxDepth = limits.maxDepth.value

    while work.nonEmpty do
      work.remove(work.size - 1) match
        case FromSvFrame.Enter(v, path, depth) =>
          nodes += 1
          if nodes > maxNodes then
            return Result.fail(JsonError.LimitExceeded(s"node count exceeds limit $maxNodes"))
          v match
            case Structure.Value.Null => out += JsonValue.Null
            case Structure.Value.Bool(b) => out += JsonValue.Bool(b)
            case Structure.Value.Str(s) =>
              ScalarString.parse(s) match
                case Result.Success(ss) => out += JsonValue.Str(ss)
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) => return Result.Panic(ex)
            case Structure.Value.Integer(l) =>
              JsonNumber.parse(l.toString, limits.maxNumberLength) match
                case Result.Success(n) => out += JsonValue.Num(n)
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) => return Result.Panic(ex)
            case Structure.Value.Decimal(d) =>
              JsonNumber.fromDouble(d, limits.maxNumberLength) match
                case Result.Success(n) => out += JsonValue.Num(n)
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) => return Result.Panic(ex)
            case Structure.Value.BigNum(bd) =>
              JsonNumber.parse(bd.toString, limits.maxNumberLength) match
                case Result.Success(n) => out += JsonValue.Num(n)
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) => return Result.Panic(ex)
            case Structure.Value.Sequence(items) =>
              if depth + 1 > maxDepth then
                return Result.fail(JsonError.LimitExceeded(s"depth exceeds limit $maxDepth"))
              work += FromSvFrame.FinishArr(items.size)
              var idx = items.size - 1
              while idx >= 0 do
                work += FromSvFrame.Enter(items(idx), path.index(idx), depth + 1)
                idx -= 1
            case Structure.Value.Record(fields) =>
              if depth + 1 > maxDepth then
                return Result.fail(JsonError.LimitExceeded(s"depth exceeds limit $maxDepth"))
              val keys = Vector.newBuilder[ScalarString]
              val seen = mutable.HashSet.empty[String]
              var idx = 0
              while idx < fields.size do
                val k = fields(idx)._1
                ScalarString.parse(k) match
                  case Result.Failure(err) => return Result.fail(err)
                  case Result.Panic(ex) => return Result.Panic(ex)
                  case Result.Success(sk) =>
                    if !seen.add(k) then
                      return Result.fail(JsonError.DuplicateKey(k, path.field(k)))
                    keys += sk
                idx += 1
              work += FromSvFrame.FinishObj(keys.result())
              var j = fields.size - 1
              while j >= 0 do
                val (k, fv) = fields(j)
                work += FromSvFrame.Enter(fv, path.field(k), depth + 1)
                j -= 1
            case Structure.Value.MapEntries(entries) =>
              if depth + 1 > maxDepth then
                return Result.fail(JsonError.LimitExceeded(s"depth exceeds limit $maxDepth"))
              val keys = Vector.newBuilder[ScalarString]
              val seen = mutable.HashSet.empty[String]
              var idx = 0
              while idx < entries.size do
                entries(idx)._1 match
                  case Structure.Value.Str(k) =>
                    ScalarString.parse(k) match
                      case Result.Failure(err) => return Result.fail(err)
                      case Result.Panic(ex) => return Result.Panic(ex)
                      case Result.Success(sk) =>
                        if !seen.add(k) then
                          return Result.fail(JsonError.DuplicateKey(k, path.field(k)))
                        keys += sk
                  case _ =>
                    return Result.fail(
                      JsonError.UnsupportedStructure(path, "non-string map key cannot be JSON")
                    )
                idx += 1
              end while
              work += FromSvFrame.FinishObj(keys.result())
              var j = entries.size - 1
              while j >= 0 do
                val (kv, fv) = entries(j)
                val k = kv match
                  case Structure.Value.Str(s) => s
                  case _ => ""
                work += FromSvFrame.Enter(fv, path.field(k), depth + 1)
                j -= 1
            case other =>
              return Result.fail(
                JsonError.UnsupportedStructure(
                  path,
                  s"unsupported Structure.Value variant: ${other.productPrefix}"
                )
              )
          end match
        case FromSvFrame.FinishArr(count) =>
          val arr = new Array[JsonValue](count)
          var idx = count - 1
          while idx >= 0 do
            arr(idx) = out.remove(out.size - 1)
            idx -= 1
          out += JsonValue.Arr(arr.toVector)
        case FromSvFrame.FinishObj(keys) =>
          val count = keys.size
          val pairs = new Array[(ScalarString, JsonValue)](count)
          var idx = count - 1
          while idx >= 0 do
            pairs(idx) = (keys(idx), out.remove(out.size - 1))
            idx -= 1
          out += JsonValue.Obj(ListMap.from(pairs))
    end while
    Result.succeed(out.remove(out.size - 1))
  end fromStructureValue
end JsonCodec
