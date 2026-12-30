package moonrockz.lander.notebooks

import kyo.{Chunk, Result, Structure}
import scala.collection.immutable.ListMap
import scala.collection.mutable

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
  case SyntaxError(detail: String, offset: Int)
  case DuplicateKey(key: String, offset: Int)
  case InvalidNumber(token: String)
  case InvalidUnicode(detail: String, offset: Int)
  case LimitExceeded(detail: String)
  case UnsupportedStructure(path: JsonPath, reason: String)

  def message: String = this match
    case SyntaxError(msg, off) => s"$msg at offset $off"
    case DuplicateKey(key, off) => s"duplicate JSON object key '$key' at offset $off"
    case InvalidNumber(token) => s"invalid JSON number: $token"
    case InvalidUnicode(msg, off) => s"$msg at offset $off"
    case LimitExceeded(msg) => msg
    case UnsupportedStructure(path, reason) => s"${path.value}: $reason"
end JsonError

/** Validated exact RFC 8259 JSON number preserving its original lexical token.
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

/** Immutable RFC 8259 JSON value preserving key order and exact numeric tokens. */
enum JsonValue derives CanEqual:
  case Null
  case Bool(value: Boolean)
  case Num(value: JsonNumber)
  case Str(value: String)
  case Arr(items: Vector[JsonValue])
  case Obj(fields: ListMap[String, JsonValue])

  def render: String = JsonCodec.render(this)

  def toStructureValue(
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, Structure.Value] =
    JsonCodec.toStructureValue(this, limits)

object JsonValue:
  val emptyObject: JsonValue = JsonValue.Obj(ListMap.empty)
  val emptyArray: JsonValue = JsonValue.Arr(Vector.empty)

  def obj(entries: (String, JsonValue)*): JsonValue.Obj =
    JsonValue.Obj(ListMap.from(entries))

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

/** Strict iterative RFC 8259 JSON parser, canonical renderer, and Kyo `Structure.Value` bridge. */
object JsonCodec:
  sealed private trait Frame
  final private class ArrFrame(val items: mutable.ArrayBuffer[JsonValue]) extends Frame
  final private class ObjFrame(
      val fields: mutable.Builder[(String, JsonValue), ListMap[String, JsonValue]],
      val seen: mutable.HashSet[String],
      var pendingKey: String
  ) extends Frame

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

  def parse(
      source: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonError, JsonValue] =
    if source.length > limits.maxSource.value then
      return Result.fail(
        JsonError.LimitExceeded(
          s"JSON source length ${source.length} exceeds limit ${limits.maxSource.value}"
        )
      )
    val len = source.length
    var i = 0
    var nodes = 0
    val stack = mutable.ArrayBuffer.empty[Frame]

    def skipWs(): Unit =
      while i < len && {
          val c = source.charAt(i)
          c == ' ' || c == '\t' || c == '\n' || c == '\r'
        }
      do i += 1

    def countNode(): Option[JsonError] =
      nodes += 1
      if nodes > limits.maxNodes.value then
        Some(JsonError.LimitExceeded(s"JSON node count exceeds limit ${limits.maxNodes.value}"))
      else None

    def readString(): Result[JsonError, String] =
      val start = i
      if i >= len || source.charAt(i) != '"' then
        return Result.fail(JsonError.SyntaxError("expected '\"'", i))
      i += 1
      val sb = new StringBuilder
      while i < len do
        val c = source.charAt(i)
        if c == '"' then
          i += 1
          return Result.succeed(sb.toString)
        else if c == '\\' then
          i += 1
          if i >= len then
            return Result.fail(JsonError.SyntaxError("unterminated escape sequence", i))
          source.charAt(i) match
            case '"' => sb.append('"'); i += 1
            case '\\' => sb.append('\\'); i += 1
            case '/' => sb.append('/'); i += 1
            case 'b' => sb.append('\b'); i += 1
            case 'f' => sb.append('\f'); i += 1
            case 'n' => sb.append('\n'); i += 1
            case 'r' => sb.append('\r'); i += 1
            case 't' => sb.append('\t'); i += 1
            case 'u' =>
              i += 1
              parseHex4(source, i) match
                case None =>
                  return Result.fail(JsonError.SyntaxError("invalid \\uXXXX escape", i))
                case Some(cu) =>
                  i += 4
                  val ch = cu.toChar
                  if Character.isHighSurrogate(ch) then
                    if i + 6 <= len && source.charAt(i) == '\\' && source.charAt(i + 1) == 'u' then
                      parseHex4(source, i + 2) match
                        case Some(low) if Character.isLowSurrogate(low.toChar) =>
                          sb.append(ch).append(low.toChar)
                          i += 6
                        case _ =>
                          return Result.fail(
                            JsonError
                              .InvalidUnicode("unpaired high surrogate in JSON string", i - 6)
                          )
                    else
                      return Result.fail(
                        JsonError.InvalidUnicode("unpaired high surrogate in JSON string", i - 6)
                      )
                  else if Character.isLowSurrogate(ch) then
                    return Result.fail(
                      JsonError.InvalidUnicode("unpaired low surrogate in JSON string", i - 6)
                    )
                  else sb.append(ch)
                  end if
              end match
            case other =>
              return Result.fail(JsonError.SyntaxError(s"invalid escape '\\$other'", i))
          end match
        else if c < 0x20 then
          return Result.fail(JsonError.SyntaxError("unescaped control character in string", i))
        else if Character.isHighSurrogate(c) then
          if i + 1 < len && Character.isLowSurrogate(source.charAt(i + 1)) then
            sb.append(c).append(source.charAt(i + 1))
            i += 2
          else return Result.fail(JsonError.InvalidUnicode("unpaired high surrogate in string", i))
        else if Character.isLowSurrogate(c) then
          return Result.fail(JsonError.InvalidUnicode("unpaired low surrogate in string", i))
        else
          sb.append(c)
          i += 1
        end if
      end while
      Result.fail(JsonError.SyntaxError("unterminated string", start))
    end readString

    def readNumber(): Result[JsonError, JsonValue] =
      val start = i
      while i < len && {
          val c = source.charAt(i)
          (c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E'
        }
      do i += 1
      val token = source.substring(start, i)
      JsonNumber.parse(token, limits.maxNumberLength).map(JsonValue.Num.apply)

    def readScalarOrOpen(): Result[JsonError, Option[JsonValue]] =
      skipWs()
      if i >= len then return Result.fail(JsonError.SyntaxError("unexpected end of JSON input", i))
      countNode() match
        case Some(err) => return Result.fail(err)
        case None => ()
      source.charAt(i) match
        case '{' =>
          if stack.size + 1 > limits.maxDepth.value then
            return Result.fail(
              JsonError.LimitExceeded(s"JSON nesting depth exceeds limit ${limits.maxDepth.value}")
            )
          i += 1
          skipWs()
          if i < len && source.charAt(i) == '}' then
            i += 1
            Result.succeed(Some(JsonValue.emptyObject))
          else
            readString() match
              case Result.Failure(err) => Result.fail(err)
              case Result.Panic(ex) => Result.Panic(ex)
              case Result.Success(key) =>
                skipWs()
                if i >= len || source.charAt(i) != ':' then
                  Result.fail(JsonError.SyntaxError("expected ':' after object key", i))
                else
                  i += 1
                  val seen = mutable.HashSet(key)
                  stack += new ObjFrame(ListMap.newBuilder, seen, key)
                  Result.succeed(None)
          end if
        case '[' =>
          if stack.size + 1 > limits.maxDepth.value then
            return Result.fail(
              JsonError.LimitExceeded(s"JSON nesting depth exceeds limit ${limits.maxDepth.value}")
            )
          i += 1
          skipWs()
          if i < len && source.charAt(i) == ']' then
            i += 1
            Result.succeed(Some(JsonValue.emptyArray))
          else
            stack += new ArrFrame(mutable.ArrayBuffer.empty)
            Result.succeed(None)
        case '"' =>
          readString().map(s => Some(JsonValue.Str(s)))
        case 't' =>
          if source.startsWith("true", i) then
            i += 4
            Result.succeed(Some(JsonValue.Bool(true)))
          else Result.fail(JsonError.SyntaxError("invalid literal", i))
        case 'f' =>
          if source.startsWith("false", i) then
            i += 5
            Result.succeed(Some(JsonValue.Bool(false)))
          else Result.fail(JsonError.SyntaxError("invalid literal", i))
        case 'n' =>
          if source.startsWith("null", i) then
            i += 4
            Result.succeed(Some(JsonValue.Null))
          else Result.fail(JsonError.SyntaxError("invalid literal", i))
        case c if c == '-' || (c >= '0' && c <= '9') =>
          readNumber().map(Some.apply)
        case other =>
          Result.fail(JsonError.SyntaxError(s"unexpected character '$other'", i))
      end match
    end readScalarOrOpen

    var result: Option[JsonValue] = None
    while result.isEmpty do
      readScalarOrOpen() match
        case Result.Failure(err) => return Result.fail(err)
        case Result.Panic(ex) => return Result.Panic(ex)
        case Result.Success(None) => ()
        case Result.Success(Some(initialValue)) =>
          var completed: Option[JsonValue] = Some(initialValue)
          while completed.isDefined do
            val v = completed.get
            if stack.isEmpty then
              result = Some(v)
              completed = None
            else
              stack.last match
                case arr: ArrFrame =>
                  arr.items += v
                  skipWs()
                  if i < len && source.charAt(i) == ',' then
                    i += 1
                    completed = None
                  else if i < len && source.charAt(i) == ']' then
                    i += 1
                    stack.remove(stack.size - 1)
                    completed = Some(JsonValue.Arr(arr.items.toVector))
                  else return Result.fail(JsonError.SyntaxError("expected ',' or ']'", i))
                case obj: ObjFrame =>
                  obj.fields += (obj.pendingKey -> v)
                  skipWs()
                  if i < len && source.charAt(i) == ',' then
                    i += 1
                    skipWs()
                    val keyOff = i
                    readString() match
                      case Result.Failure(err) => return Result.fail(err)
                      case Result.Panic(ex) => return Result.Panic(ex)
                      case Result.Success(nextKey) =>
                        skipWs()
                        if i >= len || source.charAt(i) != ':' then
                          return Result.fail(
                            JsonError.SyntaxError("expected ':' after object key", i)
                          )
                        i += 1
                        if !obj.seen.add(nextKey) then
                          return Result.fail(JsonError.DuplicateKey(nextKey, keyOff))
                        obj.pendingKey = nextKey
                        completed = None
                  else if i < len && source.charAt(i) == '}' then
                    i += 1
                    stack.remove(stack.size - 1)
                    completed = Some(JsonValue.Obj(obj.fields.result()))
                  else return Result.fail(JsonError.SyntaxError("expected ',' or '}'", i))
                  end if
            end if
          end while
    end while

    skipWs()
    if i != len then Result.fail(JsonError.SyntaxError("unexpected trailing content", i))
    else Result.succeed(result.get)
  end parse

  def render(value: JsonValue): String =
    val sb = new StringBuilder
    renderInto(value, sb)
    sb.toString

  def quoteString(value: String): String =
    val sb = new StringBuilder(value.length + 2)
    appendQuoted(value, sb)
    sb.toString

  private def renderInto(root: JsonValue, sb: StringBuilder): Unit =
    sealed trait RenderOp
    case class EmitValue(v: JsonValue) extends RenderOp
    case class EmitRaw(text: String) extends RenderOp
    case class EmitKey(key: String) extends RenderOp

    val stack = mutable.ArrayBuffer[RenderOp](EmitValue(root))
    while stack.nonEmpty do
      stack.remove(stack.size - 1) match
        case EmitRaw(text) => sb.append(text)
        case EmitKey(key) =>
          appendQuoted(key, sb)
          sb.append(':')
        case EmitValue(v) =>
          v match
            case JsonValue.Null => sb.append("null")
            case JsonValue.Bool(b) => sb.append(if b then "true" else "false")
            case JsonValue.Num(n) => sb.append(n.token)
            case JsonValue.Str(s) => appendQuoted(s, sb)
            case JsonValue.Arr(items) =>
              if items.isEmpty then sb.append("[]")
              else
                sb.append('[')
                stack += EmitRaw("]")
                var idx = items.size - 1
                while idx >= 0 do
                  stack += EmitValue(items(idx))
                  if idx > 0 then stack += EmitRaw(",")
                  idx -= 1
            case JsonValue.Obj(fields) =>
              if fields.isEmpty then sb.append("{}")
              else
                sb.append('{')
                stack += EmitRaw("}")
                val entries = fields.toVector
                var idx = entries.size - 1
                while idx >= 0 do
                  val (k, fv) = entries(idx)
                  stack += EmitValue(fv)
                  stack += EmitKey(k)
                  if idx > 0 then stack += EmitRaw(",")
                  idx -= 1
    end while
  end renderInto

  private def appendQuoted(s: String, sb: StringBuilder): Unit =
    sb.append('"')
    var i = 0
    while i < s.length do
      s.charAt(i) match
        case '"' => sb.append("\\\"")
        case '\\' => sb.append("\\\\")
        case '\b' => sb.append("\\b")
        case '\f' => sb.append("\\f")
        case '\n' => sb.append("\\n")
        case '\r' => sb.append("\\r")
        case '\t' => sb.append("\\t")
        case c if c < 0x20 =>
          sb.append("\\u00")
          sb.append(hexDigit((c >> 4) & 0xf))
          sb.append(hexDigit(c & 0xf))
        case c => sb.append(c)
      i += 1
    end while
    sb.append('"')
  end appendQuoted

  private def hexDigit(n: Int): Char =
    if n < 10 then ('0' + n).toChar else ('a' + (n - 10)).toChar

  private def parseHex4(s: String, offset: Int): Option[Int] =
    if offset + 4 > s.length then None
    else
      var acc = 0
      var j = 0
      while j < 4 do
        val c = s.charAt(offset + j)
        val v =
          if c >= '0' && c <= '9' then c - '0'
          else if c >= 'a' && c <= 'f' then 10 + (c - 'a')
          else if c >= 'A' && c <= 'F' then 10 + (c - 'A')
          else return None
        acc = (acc << 4) | v
        j += 1
      Some(acc)

  private enum ToSvFrame:
    case Enter(value: JsonValue, path: JsonPath, depth: Int)
    case FinishArr(count: Int)
    case FinishObj(keys: Vector[String])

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
            case JsonValue.Str(s) => out += Structure.Value.Str(s)
            case JsonValue.Num(n) =>
              n.toExactLong match
                case Some(l) => out += Structure.Value.Integer(l)
                case None =>
                  n.toFiniteDouble match
                    case Some(d) => out += Structure.Value.Decimal(d)
                    case None =>
                      return Result.fail(
                        JsonError.UnsupportedStructure(
                          path,
                          s"number ${n.token} cannot be represented as a finite Double"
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
              work += ToSvFrame.FinishObj(entries.map(_._1))
              var idx = entries.size - 1
              while idx >= 0 do
                val (k, fv) = entries(idx)
                work += ToSvFrame.Enter(fv, path.field(k), depth + 1)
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
    case FinishObj(keys: Vector[String])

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
            case Structure.Value.Str(s) => out += JsonValue.Str(s)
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
              val keys = Vector.newBuilder[String]
              val seen = mutable.HashSet.empty[String]
              var idx = 0
              while idx < fields.size do
                val k = fields(idx)._1
                if !seen.add(k) then
                  return Result.fail(
                    JsonError.UnsupportedStructure(path.field(k), s"duplicate record field: $k")
                  )
                keys += k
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
              val keys = Vector.newBuilder[String]
              val seen = mutable.HashSet.empty[String]
              var idx = 0
              while idx < entries.size do
                entries(idx)._1 match
                  case Structure.Value.Str(k) =>
                    if !seen.add(k) then
                      return Result.fail(
                        JsonError.UnsupportedStructure(path.field(k), s"duplicate map key: $k")
                      )
                    keys += k
                  case _ =>
                    return Result.fail(
                      JsonError.UnsupportedStructure(path, "non-string map key cannot be JSON")
                    )
                idx += 1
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
          val pairs = new Array[(String, JsonValue)](count)
          var idx = count - 1
          while idx >= 0 do
            pairs(idx) = (keys(idx), out.remove(out.size - 1))
            idx -= 1
          out += JsonValue.Obj(ListMap.from(pairs))
    end while
    Result.succeed(out.remove(out.size - 1))
  end fromStructureValue
end JsonCodec
