package moonrockz.lander.openrpc

import kyo.{Chunk, Result, Structure}
import scala.collection.mutable

/** Explicit resource bounds protecting parsing, lowering, comparison, writing, and validation. */
final case class JsonLimits(
    maxSource: Int = 8_388_608,
    maxNodes: Int = 100_000,
    maxDepth: Int = 256,
    maxNumberLength: Int = 4_096,
    maxFindings: Int = 256
) derives CanEqual

object JsonLimits:
  val Default: JsonLimits = JsonLimits()
  private[openrpc] val Unlimited: JsonLimits = JsonLimits(
    maxSource = Int.MaxValue,
    maxNodes = Int.MaxValue,
    maxDepth = 10_000,
    maxNumberLength = Int.MaxValue,
    maxFindings = Int.MaxValue
  )

/** Half-open UTF-16 code-unit span `[start, end)` in a JSON source string. */
final case class Span(start: Int, end: Int) derives CanEqual

/** 1-based line and UTF-16 code-unit column in a JSON source string. */
final case class Position(line: Int, column: Int) derives CanEqual

/** Formatting style for canonical or human-readable JSON emission. */
enum WriteFormat derives CanEqual:
  case Canonical
  case Pretty(indent: Int = 2)

/** Structured diagnostic codes across JSON, domain, schema, reference, and validation layers. */
enum DiagnosticCode derives CanEqual:
  case SyntaxError
  case DuplicateKey
  case InvalidNumber
  case InvalidValue
  case LimitExceeded
  case StaleNode
  case UnsupportedVersion
  case MissingField
  case WrongType
  case UnknownField
  case InvalidSchema
  case UnsupportedDialect
  case UnsupportedCheck
  case InvalidPointer
  case InvalidReference
  case UnresolvedReference
  case UnavailableResource
  case MissingBaseUri
  case ConflictingIdentifier
  case ReferenceCycle
  case DuplicateName
  case DuplicateErrorCode
  case ParameterOrder
  case UnknownMethod
end DiagnosticCode

/** Typed diagnostic returned by exact JSON, domain, pointer, URI, and AST operations. */
final case class JsonDiagnostic(
    code: DiagnosticCode,
    message: String,
    path: Vector[String] = Vector.empty,
    span: Option[Span] = None,
    relatedSpans: Vector[Span] = Vector.empty
) derives CanEqual

/** Value-node handle bound to the exact owning `CstDocument` instance. */
final class NodeId private[openrpc] (
    val index: Int,
    private[openrpc] val owner: AnyRef
):
  override def equals(that: Any): Boolean =
    that match
      case other: NodeId => this.index == other.index && (this.owner eq other.owner)
      case _ => false

  override def hashCode: Int =
    31 * index + System.identityHashCode(owner)

  override def toString: String = s"NodeId($index)"

object NodeId:
  given CanEqual[NodeId, NodeId] = CanEqual.derived

/** Exact arbitrary-precision RFC 8259 JSON number preserving its original lexical token.
  *
  * `equals` and `hashCode` compare exact tokens (`"1" != "1.0"`). Mathematical equality and total
  * ordering are provided by `numericEqual`, `numericCompare`, and `numericKey` without binary
  * floating-point rounding or large-exponent expansion.
  */
final class JsonNumber private[openrpc] (
    val token: String,
    private[openrpc] val negative: Boolean,
    private[openrpc] val digits: String,
    private[openrpc] val exponent: BigInt
):
  /** Canonical mathematical key: `"0"` for all zeros, otherwise `"-?<digits>e<exponent>"`. */
  def numericKey: String =
    if digits == "0" then "0"
    else (if negative then "-" else "") + digits + "e" + exponent.toString

  def isZero: Boolean = digits == "0"
  def isPositive: Boolean = !isZero && !negative
  def isNegative: Boolean = !isZero && negative

  /** True iff this number represents an exact mathematical integer (e.g. `1`, `1.0`, `1e3`). */
  def isInteger: Boolean = isZero || exponent >= 0

  def numericEqual(other: JsonNumber): Boolean =
    this.negative == other.negative &&
      this.digits == other.digits &&
      this.exponent == other.exponent

  def numericCompare(other: JsonNumber): Int =
    if this.isZero && other.isZero then 0
    else if this.isZero then if other.negative then 1 else -1
    else if other.isZero then if this.negative then -1 else 1
    else if this.negative != other.negative then if this.negative then -1 else 1
    else
      val magA = this.exponent + BigInt(this.digits.length - 1)
      val magB = other.exponent + BigInt(other.digits.length - 1)
      val magCmp = magA.compare(magB)
      val absCmp =
        if magCmp != 0 then magCmp
        else this.digits.compareTo(other.digits)
      if this.negative then -absCmp else absCmp

  /** Convert to `BigDecimal` when the exponent fits within a safe scale bound. */
  def toBigDecimal(limits: JsonLimits = JsonLimits.Default): Result[JsonDiagnostic, BigDecimal] =
    if isZero then Result.succeed(BigDecimal(0))
    else
      val maxScale = 1_000_000
      if exponent.abs > maxScale then
        Result.fail(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Exponent out of BigDecimal conversion range: $token"
          )
        )
      else if token.length > limits.maxNumberLength then
        Result.fail(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Number exceeds maxNumberLength (${limits.maxNumberLength})"
          )
        )
      else
        try
          Result.succeed(
            BigDecimal(token, java.math.MathContext.UNLIMITED)
          )
        catch
          case _: NumberFormatException =>
            Result.fail(
              JsonDiagnostic(DiagnosticCode.InvalidNumber, s"Invalid BigDecimal: $token")
            )
      end if

  override def equals(that: Any): Boolean =
    that match
      case other: JsonNumber => this.token == other.token
      case _ => false

  override def hashCode: Int = token.hashCode

  override def toString: String = token
end JsonNumber

object JsonNumber:
  given CanEqual[JsonNumber, JsonNumber] = CanEqual.derived

  private[openrpc] val Zero: JsonNumber = new JsonNumber("0", false, "0", BigInt(0))
  private[openrpc] val MinLong: JsonNumber = fromLong(Long.MinValue)
  private[openrpc] val MaxLong: JsonNumber = fromLong(Long.MaxValue)

  def fromLong(value: Long): JsonNumber =
    parse(value.toString, JsonLimits.Unlimited) match
      case Result.Success(n) => n
      case _ => Zero

  def parse(
      token: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, JsonNumber] =
    if token == null || token.isEmpty then
      Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, "JSON number must not be empty"))
    else if token.length > limits.maxNumberLength then
      Result.fail(
        JsonDiagnostic(
          DiagnosticCode.LimitExceeded,
          s"JSON number length ${token.length} exceeds maxNumberLength (${limits.maxNumberLength})"
        )
      )
    else
      val len = token.length
      var idx = 0
      val negative =
        if token.charAt(0) == '-' then
          idx = 1
          true
        else false

      if idx >= len then
        Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, s"Invalid JSON number: $token"))
      else
        val intStart = idx
        val firstDigit = token.charAt(idx)
        if firstDigit == '0' then idx += 1
        else if firstDigit >= '1' && firstDigit <= '9' then
          idx += 1
          while idx < len && token.charAt(idx) >= '0' && token.charAt(idx) <= '9' do idx += 1
        else
          return Result.fail(
            JsonDiagnostic(DiagnosticCode.InvalidNumber, s"Invalid JSON number: $token")
          )
        val intEnd = idx

        var fracStart = -1
        var fracEnd = -1
        if idx < len && token.charAt(idx) == '.' then
          idx += 1
          fracStart = idx
          while idx < len && token.charAt(idx) >= '0' && token.charAt(idx) <= '9' do idx += 1
          fracEnd = idx
          if fracEnd == fracStart then
            return Result.fail(
              JsonDiagnostic(DiagnosticCode.InvalidNumber, s"Invalid JSON number: $token")
            )

        var expStart = -1
        var expNeg = false
        if idx < len && (token.charAt(idx) == 'e' || token.charAt(idx) == 'E') then
          idx += 1
          if idx < len && (token.charAt(idx) == '+' || token.charAt(idx) == '-') then
            expNeg = token.charAt(idx) == '-'
            idx += 1
          expStart = idx
          while idx < len && token.charAt(idx) >= '0' && token.charAt(idx) <= '9' do idx += 1
          if idx == expStart then
            return Result.fail(
              JsonDiagnostic(DiagnosticCode.InvalidNumber, s"Invalid JSON number: $token")
            )

        if idx != len then
          Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, s"Invalid JSON number: $token"))
        else
          // Collect raw mantissa digits without leading or trailing zeros.
          // Short-circuit all-zero mantissas BEFORE parsing the exponent to avoid BigInt DoS.
          val rawMantissa = new java.lang.StringBuilder(
            (intEnd - intStart) + (if fracStart >= 0 then fracEnd - fracStart else 0)
          )
          var i = intStart
          while i < intEnd do
            rawMantissa.append(token.charAt(i))
            i += 1
          val fracLen =
            if fracStart >= 0 then
              var j = fracStart
              while j < fracEnd do
                rawMantissa.append(token.charAt(j))
                j += 1
              fracEnd - fracStart
            else 0

          val mLen = rawMantissa.length
          var firstNonZero = 0
          while firstNonZero < mLen && rawMantissa.charAt(firstNonZero) == '0' do firstNonZero += 1

          if firstNonZero == mLen then Result.succeed(new JsonNumber(token, false, "0", BigInt(0)))
          else
            var lastNonZero = mLen - 1
            while lastNonZero > firstNonZero && rawMantissa.charAt(lastNonZero) == '0' do
              lastNonZero -= 1
            val sigDigits = rawMantissa.substring(firstNonZero, lastNonZero + 1)
            val strippedTrailing = (mLen - 1) - lastNonZero
            val rawExp =
              if expStart >= 0 then
                val expDigits = token.substring(expStart, len)
                val unsigned = BigInt(expDigits)
                if expNeg then -unsigned else unsigned
              else BigInt(0)
            val normExp = rawExp - BigInt(fracLen) + BigInt(strippedTrailing)
            Result.succeed(new JsonNumber(token, negative, sigDigits, normExp))
          end if
        end if
      end if
  end parse
end JsonNumber

/** Immutable exact JSON value preserving arbitrary numeric tokens and duplicate-free objects. */
sealed trait JsonValue derives CanEqual:
  def asString: Option[String] = this match
    case JsonValue.Str(s) => Some(s)
    case _ => None

  def asBool: Option[Boolean] = this match
    case JsonValue.Bool(b) => Some(b)
    case _ => None

  def asNumber: Option[JsonNumber] = this match
    case JsonValue.Num(n) => Some(n)
    case _ => None

  def asArray: Option[Vector[JsonValue]] = this match
    case JsonValue.Arr(items) => Some(items)
    case _ => None

  def asObj: Option[JsonValue.Obj] = this match
    case o: JsonValue.Obj => Some(o)
    case _ => None

  def get(key: String): Option[JsonValue] = this match
    case o: JsonValue.Obj => o.get(key)
    case _ => None

  /** Iterative structural equality bounded by `limits`. When `numeric = true`, numbers compare via
    * `JsonNumber.numericEqual` (e.g., `1 == 1.0` for draft-07 `enum` uniqueness); otherwise exact
    * token equality is used.
    */
  def deepEquals(
      other: JsonValue,
      numeric: Boolean = false,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Boolean] =
    JsonValue.deepEquals(this, other, numeric, limits)

  /** Bounded, fallible, iterative conversion to Kyo's `Structure.Value`. */
  def toStructureValue(
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Structure.Value] =
    JsonValue.toStructureValue(this, limits)
end JsonValue

object JsonValue:
  case object Null extends JsonValue
  final case class Bool(value: Boolean) extends JsonValue
  final case class Num(value: JsonNumber) extends JsonValue
  final case class Str(value: String) extends JsonValue
  final case class Arr(items: Vector[JsonValue]) extends JsonValue

  /** Duplicate-free JSON object retaining exact field order and O(1) lookup. */
  final class Obj private[openrpc] (
      val fields: Vector[(String, JsonValue)],
      private val index: Map[String, JsonValue]
  ) extends JsonValue:
    override def get(key: String): Option[JsonValue] = index.get(key)
    def contains(key: String): Boolean = index.contains(key)
    def keys: Vector[String] = fields.map(_._1)
    def size: Int = fields.size
    def isEmpty: Boolean = fields.isEmpty
    def nonEmpty: Boolean = fields.nonEmpty

    def updated(key: String, value: JsonValue): Obj =
      if index.contains(key) then
        new Obj(
          fields.map(kv => if kv._1 == key then (key, value) else kv),
          index.updated(key, value)
        )
      else new Obj(fields :+ (key, value), index.updated(key, value))

    def removed(key: String): Obj =
      if !index.contains(key) then this
      else new Obj(fields.filterNot(_._1 == key), index.removed(key))

    override def equals(that: Any): Boolean =
      that match
        case other: Obj => this.index == other.index
        case _ => false

    override def hashCode: Int = index.hashCode

    override def toString: String =
      fields.map { case (k, v) => s"$k=$v" }.mkString("Obj(", ", ", ")")
  end Obj

  object Obj:
    given CanEqual[Obj, Obj] = CanEqual.derived
    def unapply(o: Obj): Some[Vector[(String, JsonValue)]] = Some(o.fields)

  val emptyObj: Obj = new Obj(Vector.empty, Map.empty)

  def obj(fields: Vector[(String, JsonValue)]): Result[JsonDiagnostic, Obj] =
    val mapBuilder = Map.newBuilder[String, JsonValue]
    val seen = mutable.HashSet.empty[String]
    var i = 0
    while i < fields.length do
      val (k, v) = fields(i)
      if k == null then
        return Result.fail(
          JsonDiagnostic(DiagnosticCode.InvalidValue, "Object key must not be null")
        )
      if !seen.add(k) then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.DuplicateKey,
            s"Duplicate object key '$k'",
            path = Vector(k)
          )
        )
      mapBuilder += (k -> v)
      i += 1
    end while
    Result.succeed(new Obj(fields, mapBuilder.result()))
  end obj

  def obj(fields: (String, JsonValue)*): Result[JsonDiagnostic, Obj] =
    obj(fields.toVector)

  private[openrpc] def objUnsafe(fields: Vector[(String, JsonValue)]): Obj =
    val mapBuilder = Map.newBuilder[String, JsonValue]
    var i = 0
    while i < fields.length do
      mapBuilder += fields(i)
      i += 1
    new Obj(fields, mapBuilder.result())

  def deepEquals(
      left: JsonValue,
      right: JsonValue,
      numeric: Boolean = false,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Boolean] =
    deepEqualsBudget(left, right, numeric, limits.maxDepth, limits.maxNodes).map(_._1)

  private[openrpc] def deepEqualsBudget(
      left: JsonValue,
      right: JsonValue,
      numeric: Boolean,
      maxDepth: Int,
      budget: Int
  ): Result[JsonDiagnostic, (Boolean, Int)] =
    val stack = mutable.Stack[(JsonValue, JsonValue, Int)]()
    stack.push((left, right, 0))
    var remaining = budget
    while stack.nonEmpty do
      val (a, b, depth) = stack.pop()
      remaining -= 1
      if remaining < 0 then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Comparison budget exceeded maxNodes"
          )
        )
      if depth > maxDepth then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.LimitExceeded,
            s"Comparison depth exceeded maxDepth ($maxDepth)"
          )
        )
      (a, b) match
        case (Null, Null) => ()
        case (Bool(x), Bool(y)) =>
          if x != y then return Result.succeed((false, remaining))
        case (Str(x), Str(y)) =>
          if x != y then return Result.succeed((false, remaining))
        case (Num(x), Num(y)) =>
          val eq = if numeric then x.numericEqual(y) else x.token == y.token
          if !eq then return Result.succeed((false, remaining))
        case (Arr(xs), Arr(ys)) =>
          if xs.length != ys.length then return Result.succeed((false, remaining))
          var i = xs.length - 1
          while i >= 0 do
            stack.push((xs(i), ys(i), depth + 1))
            i -= 1
        case (ox: Obj, oy: Obj) =>
          if ox.size != oy.size then return Result.succeed((false, remaining))
          var i = ox.fields.length - 1
          while i >= 0 do
            val (k, vx) = ox.fields(i)
            oy.get(k) match
              case Some(vy) => stack.push((vx, vy, depth + 1))
              case None => return Result.succeed((false, remaining))
            i -= 1
        case _ =>
          return Result.succeed((false, remaining))
      end match
    end while
    Result.succeed((true, remaining))
  end deepEqualsBudget

  private enum ToSvFrame:
    case Enter(value: JsonValue, depth: Int)
    case FinishArr(count: Int)
    case FinishObj(keys: Vector[String])

  def toStructureValue(
      value: JsonValue,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, Structure.Value] =
    val work = mutable.Stack[ToSvFrame]()
    val out = mutable.Stack[Structure.Value]()
    work.push(ToSvFrame.Enter(value, 0))
    var nodes = 0
    while work.nonEmpty do
      work.pop() match
        case ToSvFrame.Enter(v, depth) =>
          nodes += 1
          if nodes > limits.maxNodes then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Node limit ${limits.maxNodes} exceeded"
              )
            )
          if depth > limits.maxDepth then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Depth limit ${limits.maxDepth} exceeded"
              )
            )
          v match
            case Null => out.push(Structure.Value.Null)
            case Bool(b) => out.push(Structure.Value.Bool(b))
            case Str(s) =>
              if s == null then
                return Result.fail(
                  JsonDiagnostic(DiagnosticCode.InvalidValue, "String value must not be null")
                )
              out.push(Structure.Value.Str(s))
            case Num(n) =>
              n.toBigDecimal(limits) match
                case Result.Success(bd) =>
                  if n.isInteger &&
                    n.numericCompare(JsonNumber.MinLong) >= 0 &&
                    n.numericCompare(JsonNumber.MaxLong) <= 0
                  then out.push(Structure.Value.Integer(bd.toBigInt.longValue))
                  else out.push(Structure.Value.BigNum(bd))
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, ex.getMessage))
            case Arr(items) =>
              work.push(ToSvFrame.FinishArr(items.length))
              var i = items.length - 1
              while i >= 0 do
                work.push(ToSvFrame.Enter(items(i), depth + 1))
                i -= 1
            case o: Obj =>
              work.push(ToSvFrame.FinishObj(o.fields.map(_._1)))
              var i = o.fields.length - 1
              while i >= 0 do
                work.push(ToSvFrame.Enter(o.fields(i)._2, depth + 1))
                i -= 1
          end match
        case ToSvFrame.FinishArr(count) =>
          val arr = new Array[Structure.Value](count)
          var i = count - 1
          while i >= 0 do
            arr(i) = out.pop()
            i -= 1
          out.push(Structure.Value.Sequence(Chunk.from(arr)))
        case ToSvFrame.FinishObj(keys) =>
          val count = keys.length
          val pairs = new Array[(String, Structure.Value)](count)
          var i = count - 1
          while i >= 0 do
            pairs(i) = (keys(i), out.pop())
            i -= 1
          out.push(Structure.Value.Record(Chunk.from(pairs)))
    end while
    Result.succeed(out.pop())
  end toStructureValue

  private enum FromSvFrame:
    case Enter(value: Structure.Value, depth: Int)
    case FinishArr(count: Int)
    case FinishObj(keys: Vector[String])

  def fromStructureValue(
      value: Structure.Value,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, JsonValue] =
    if value == null then
      return Result.fail(
        JsonDiagnostic(DiagnosticCode.InvalidValue, "Structure.Value must not be null")
      )
    val work = mutable.Stack[FromSvFrame]()
    val out = mutable.Stack[JsonValue]()
    work.push(FromSvFrame.Enter(value, 0))
    var nodes = 0
    while work.nonEmpty do
      work.pop() match
        case FromSvFrame.Enter(v, depth) =>
          nodes += 1
          if nodes > limits.maxNodes then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Node limit ${limits.maxNodes} exceeded"
              )
            )
          if depth > limits.maxDepth then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Depth limit ${limits.maxDepth} exceeded"
              )
            )
          v match
            case null =>
              return Result.fail(
                JsonDiagnostic(
                  DiagnosticCode.InvalidValue,
                  "Nested Structure.Value must not be null"
                )
              )
            case Structure.Value.Null => out.push(Null)
            case Structure.Value.Bool(b) => out.push(Bool(b))
            case Structure.Value.Str(s) =>
              if s == null then
                return Result.fail(
                  JsonDiagnostic(DiagnosticCode.InvalidValue, "String value must not be null")
                )
              out.push(Str(s))
            case Structure.Value.Integer(l) =>
              JsonNumber.parse(l.toString, limits) match
                case Result.Success(n) => out.push(Num(n))
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, ex.getMessage))
            case Structure.Value.Decimal(d) =>
              if !java.lang.Double.isFinite(d) then
                return Result.fail(
                  JsonDiagnostic(
                    DiagnosticCode.InvalidNumber,
                    s"Non-finite Double cannot be JSON: $d"
                  )
                )
              JsonNumber.parse(d.toString, limits) match
                case Result.Success(n) => out.push(Num(n))
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, ex.getMessage))
            case Structure.Value.BigNum(bd) =>
              if bd == null then
                return Result.fail(
                  JsonDiagnostic(DiagnosticCode.InvalidNumber, "BigDecimal value must not be null")
                )
              JsonNumber.parse(bd.toString, limits) match
                case Result.Success(n) => out.push(Num(n))
                case Result.Failure(err) => return Result.fail(err)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidNumber, ex.getMessage))
            case Structure.Value.Sequence(items) =>
              work.push(FromSvFrame.FinishArr(items.size))
              var i = items.size - 1
              while i >= 0 do
                work.push(FromSvFrame.Enter(items(i), depth + 1))
                i -= 1
            case Structure.Value.Record(fields) =>
              val keys = Vector.newBuilder[String]
              val seen = mutable.HashSet.empty[String]
              var i = 0
              while i < fields.size do
                val k = fields(i)._1
                if k == null then
                  return Result.fail(
                    JsonDiagnostic(DiagnosticCode.InvalidValue, "Record key must not be null")
                  )
                if !seen.add(k) then
                  return Result.fail(
                    JsonDiagnostic(
                      DiagnosticCode.DuplicateKey,
                      s"Duplicate record key '$k'",
                      path = Vector(k)
                    )
                  )
                keys += k
                i += 1
              end while
              work.push(FromSvFrame.FinishObj(keys.result()))
              var j = fields.size - 1
              while j >= 0 do
                work.push(FromSvFrame.Enter(fields(j)._2, depth + 1))
                j -= 1
            case Structure.Value.MapEntries(entries) =>
              val keys = Vector.newBuilder[String]
              val seen = mutable.HashSet.empty[String]
              var i = 0
              while i < entries.size do
                entries(i)._1 match
                  case Structure.Value.Str(k) if k != null =>
                    if !seen.add(k) then
                      return Result.fail(
                        JsonDiagnostic(
                          DiagnosticCode.DuplicateKey,
                          s"Duplicate map key '$k'",
                          path = Vector(k)
                        )
                      )
                    keys += k
                  case _ =>
                    return Result.fail(
                      JsonDiagnostic(
                        DiagnosticCode.InvalidValue,
                        "MapEntries keys must be non-null strings for JSON objects"
                      )
                    )
                end match
                i += 1
              end while
              work.push(FromSvFrame.FinishObj(keys.result()))
              var j = entries.size - 1
              while j >= 0 do
                work.push(FromSvFrame.Enter(entries(j)._2, depth + 1))
                j -= 1
            case other =>
              return Result.fail(
                JsonDiagnostic(
                  DiagnosticCode.InvalidValue,
                  s"Unsupported Structure.Value variant for JSON: ${other.productPrefix}"
                )
              )
          end match
        case FromSvFrame.FinishArr(count) =>
          val arr = new Array[JsonValue](count)
          var i = count - 1
          while i >= 0 do
            arr(i) = out.pop()
            i -= 1
          out.push(Arr(arr.toVector))
        case FromSvFrame.FinishObj(keys) =>
          val count = keys.length
          val pairs = new Array[(String, JsonValue)](count)
          var i = count - 1
          while i >= 0 do
            pairs(i) = (keys(i), out.pop())
            i -= 1
          out.push(objUnsafe(pairs.toVector))
    end while
    Result.succeed(out.pop())
  end fromStructureValue
end JsonValue

/** Kind of a CST value node. */
enum CstKind derives CanEqual:
  case Null, Bool, Number, String, Array, Object

/** One value node in a parsed concrete syntax tree. Object member keys live on the member's value
  * node so `NodeId` always identifies a replaceable JSON value span.
  */
final case class CstNode(
    id: NodeId,
    kind: CstKind,
    valueSpan: Span,
    key: Option[String],
    keySpan: Option[Span],
    path: Vector[String],
    children: Vector[NodeId],
    numberToken: Option[String] = None,
    stringValue: Option[String] = None,
    boolValue: Option[Boolean] = None
) derives CanEqual

/** Location entry recorded in a `SourceMap`, including duplicates for repeated decoded keys. */
final case class SourceLocation(
    nodeId: NodeId,
    path: Vector[String],
    valueSpan: Span,
    keySpan: Option[Span],
    sourceId: Option[String]
) derives CanEqual

/** Path-to-span index and UTF-16 offset-to-line/column resolver for one parsed JSON source. */
final class SourceMap private[openrpc] (
    private val source: String,
    private val byPath: Map[Vector[String], Vector[SourceLocation]],
    val allLocations: Vector[SourceLocation]
):
  private lazy val lineStarts: Array[Int] =
    val buf = mutable.ArrayBuffer[Int](0)
    val len = source.length
    var i = 0
    while i < len do
      val c = source.charAt(i)
      if c == '\r' then
        if i + 1 < len && source.charAt(i + 1) == '\n' then i += 1
        buf += (i + 1)
      else if c == '\n' then buf += (i + 1)
      i += 1
    buf.toArray

  def locations(path: Vector[String]): Vector[SourceLocation] =
    byPath.getOrElse(path, Vector.empty)

  def first(path: Vector[String]): Option[SourceLocation] =
    byPath.get(path).flatMap(_.headOption)

  /** Convert a 0-based UTF-16 code-unit offset into a 1-based `(line, column)` `Position`. */
  def positionOf(offset: Int): Position =
    val clamped = math.max(0, math.min(offset, source.length))
    val starts = lineStarts
    var lo = 0
    var hi = starts.length - 1
    while lo < hi do
      val mid = (lo + hi + 1) >>> 1
      if starts(mid) <= clamped then lo = mid else hi = mid - 1
    Position(line = lo + 1, column = (clamped - starts(lo)) + 1)
end SourceMap

/** Source-preserving concrete syntax tree for a single strict RFC 8259 JSON document. */
final class CstDocument private[openrpc] (
    val source: String,
    val sourceId: Option[String],
    val root: NodeId,
    val nodes: Vector[CstNode],
    val sourceMap: SourceMap,
    private[openrpc] val owner: AnyRef
):
  /** Exact input source text, preserved byte-for-byte (UTF-16 code-unit for code-unit). */
  def reproduce: String = source

  def node(id: NodeId): Option[CstNode] =
    if id != null && (id.owner eq this.owner) && id.index >= 0 && id.index < nodes.length then
      Some(nodes(id.index))
    else None

  /** Lower this CST into a duplicate-free `JsonValue`, reporting any duplicate decoded keys with
    * both spans while leaving the CST intact.
    */
  def lower(limits: JsonLimits = JsonLimits.Default): Result[JsonDiagnostic, JsonValue] =
    ExactJson.lower(this, limits)

  /** Replace the value span of `node` with `replacement`, preserving all surrounding source text
    * and re-parsing under `limits`. Rejects stale or foreign `NodeId`s with `StaleNode`.
    */
  def replaceValue(
      nodeId: NodeId,
      replacement: JsonValue,
      format: WriteFormat = WriteFormat.Canonical,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, CstDocument] =
    node(nodeId) match
      case None =>
        Result.fail(
          JsonDiagnostic(
            DiagnosticCode.StaleNode,
            s"NodeId ${nodeId.index} does not belong to this CST document"
          )
        )
      case Some(target) =>
        ExactJson.write(replacement, format, limits).flatMap { rendered =>
          val kept = source.length - (target.valueSpan.end - target.valueSpan.start)
          if rendered.length.toLong + kept.toLong > limits.maxSource.toLong then
            Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Edited source exceeds maxSource (${limits.maxSource})",
                path = target.path,
                span = Some(target.valueSpan)
              )
            )
          else
            val updated =
              source.substring(0, target.valueSpan.start) +
                rendered +
                source.substring(target.valueSpan.end)
            ExactJson.parse(updated, sourceId, limits)
          end if
        }
end CstDocument

object CstDocument:
  given CanEqual[CstDocument, CstDocument] = CanEqual.derived

/** Strict RFC 8259 explicit-stack parser, lowering engine, and canonical/pretty UTF-16 writer. */
object ExactJson:

  final private class MutableNode(
      val index: Int,
      val kind: CstKind,
      val start: Int,
      var end: Int,
      val key: Option[String],
      val keySpan: Option[Span],
      val path: Vector[String],
      val children: mutable.ArrayBuffer[NodeId] = mutable.ArrayBuffer.empty,
      val numberToken: Option[String] = None,
      val stringValue: Option[String] = None,
      val boolValue: Option[Boolean] = None
  )

  private enum ParseState:
    case ExpectValue(
        key: Option[String],
        keySpan: Option[Span],
        path: Vector[String],
        parent: Option[MutableNode]
    )
    case AfterArrayValue(parent: MutableNode, nextIndex: Int)
    case ExpectObjectKeyOrEnd(parent: MutableNode, first: Boolean)
    case AfterObjectValue(parent: MutableNode)

  private def isWs(c: Char): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\r'

  private def hexDigit(c: Char): Int =
    if c >= '0' && c <= '9' then c - '0'
    else if c >= 'a' && c <= 'f' then c - 'a' + 10
    else if c >= 'A' && c <= 'F' then c - 'A' + 10
    else -1

  private[openrpc] def hasUnpairedSurrogate(s: String): Boolean =
    val len = s.length
    var i = 0
    while i < len do
      val c = s.charAt(i)
      if Character.isHighSurrogate(c) then
        if i + 1 >= len || !Character.isLowSurrogate(s.charAt(i + 1)) then return true
        i += 2
      else if Character.isLowSurrogate(c) then return true
      else i += 1
    false

  def parse(
      source: String,
      sourceId: Option[String] = None,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, CstDocument] =
    if source == null then
      return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, "JSON source must not be null"))
    val len = source.length
    if len > limits.maxSource then
      return Result.fail(
        JsonDiagnostic(
          DiagnosticCode.LimitExceeded,
          s"Source length $len exceeds maxSource (${limits.maxSource})"
        )
      )

    val owner = new AnyRef
    val nodes = mutable.ArrayBuffer[MutableNode]()
    var pos = 0

    def skipWs(): Unit =
      while pos < len && isWs(source.charAt(pos)) do pos += 1

    def failAt(
        code: DiagnosticCode,
        msg: String,
        start: Int,
        end: Int,
        path: Vector[String]
    ): Result[JsonDiagnostic, Nothing] =
      Result.fail(
        JsonDiagnostic(
          code = code,
          message = msg,
          path = path,
          span = Some(Span(start, math.max(start, math.min(end, len))))
        )
      )

    def parseString(path: Vector[String]): Result[JsonDiagnostic, (String, Span)] =
      val start = pos
      pos += 1 // consume '"'
      val sb = new java.lang.StringBuilder()
      while pos < len do
        val c = source.charAt(pos)
        if c == '"' then
          pos += 1
          return Result.succeed((sb.toString, Span(start, pos)))
        else if c == '\\' then
          pos += 1
          if pos >= len then
            return failAt(
              DiagnosticCode.SyntaxError,
              "Unterminated escape sequence",
              start,
              pos,
              path
            )
          source.charAt(pos) match
            case '"' => sb.append('"'); pos += 1
            case '\\' => sb.append('\\'); pos += 1
            case '/' => sb.append('/'); pos += 1
            case 'b' => sb.append('\b'); pos += 1
            case 'f' => sb.append('\f'); pos += 1
            case 'n' => sb.append('\n'); pos += 1
            case 'r' => sb.append('\r'); pos += 1
            case 't' => sb.append('\t'); pos += 1
            case 'u' =>
              if pos + 4 >= len then
                return failAt(
                  DiagnosticCode.SyntaxError,
                  "Incomplete \\u escape",
                  pos - 1,
                  len,
                  path
                )
              val h1 = hexDigit(source.charAt(pos + 1))
              val h2 = hexDigit(source.charAt(pos + 2))
              val h3 = hexDigit(source.charAt(pos + 3))
              val h4 = hexDigit(source.charAt(pos + 4))
              if h1 < 0 || h2 < 0 || h3 < 0 || h4 < 0 then
                return failAt(
                  DiagnosticCode.SyntaxError,
                  "Invalid hex digit in \\u escape",
                  pos - 1,
                  pos + 5,
                  path
                )
              val codeUnit = ((h1 << 12) | (h2 << 8) | (h3 << 4) | h4).toChar
              sb.append(codeUnit)
              pos += 5
            case other =>
              return failAt(
                DiagnosticCode.SyntaxError,
                s"Invalid escape character '\\$other'",
                pos - 1,
                pos + 1,
                path
              )
          end match
        else if c < 0x20 then
          return failAt(
            DiagnosticCode.SyntaxError,
            s"Unescaped control character U+${c.toInt.toHexString.toUpperCase}",
            pos,
            pos + 1,
            path
          )
        else
          sb.append(c)
          pos += 1
        end if
      end while
      failAt(DiagnosticCode.SyntaxError, "Unterminated string literal", start, pos, path)
    end parseString

    def parseNumber(path: Vector[String]): Result[JsonDiagnostic, (String, Span)] =
      val start = pos
      if pos < len && source.charAt(pos) == '-' then pos += 1
      if pos >= len then
        return failAt(DiagnosticCode.SyntaxError, "Expected digit after '-'", start, pos, path)
      val first = source.charAt(pos)
      if first == '0' then pos += 1
      else if first >= '1' && first <= '9' then
        pos += 1
        while pos < len && source.charAt(pos) >= '0' && source.charAt(pos) <= '9' do pos += 1
      else
        return failAt(
          DiagnosticCode.SyntaxError,
          s"Unexpected character '$first' in number",
          pos,
          pos + 1,
          path
        )

      if pos < len && source.charAt(pos) == '.' then
        pos += 1
        val fracStart = pos
        while pos < len && source.charAt(pos) >= '0' && source.charAt(pos) <= '9' do pos += 1
        if pos == fracStart then
          return failAt(
            DiagnosticCode.SyntaxError,
            "Expected digit after decimal point",
            start,
            pos,
            path
          )

      if pos < len && (source.charAt(pos) == 'e' || source.charAt(pos) == 'E') then
        pos += 1
        if pos < len && (source.charAt(pos) == '+' || source.charAt(pos) == '-') then pos += 1
        val expStart = pos
        while pos < len && source.charAt(pos) >= '0' && source.charAt(pos) <= '9' do pos += 1
        if pos == expStart then
          return failAt(DiagnosticCode.SyntaxError, "Expected digit in exponent", start, pos, path)

      val numLen = pos - start
      if numLen > limits.maxNumberLength then
        return failAt(
          DiagnosticCode.LimitExceeded,
          s"JSON number length $numLen exceeds maxNumberLength (${limits.maxNumberLength})",
          start,
          pos,
          path
        )
      Result.succeed((source.substring(start, pos), Span(start, pos)))
    end parseNumber

    def addNode(node: MutableNode, parent: Option[MutableNode]): Result[JsonDiagnostic, NodeId] =
      if nodes.length >= limits.maxNodes then
        return failAt(
          DiagnosticCode.LimitExceeded,
          s"JSON node count exceeds maxNodes (${limits.maxNodes})",
          node.start,
          node.end,
          node.path
        )
      nodes += node
      val id = new NodeId(node.index, owner)
      parent.foreach(_.children += id)
      Result.succeed(id)

    val stack = mutable.Stack[ParseState]()
    stack.push(ParseState.ExpectValue(None, None, Vector.empty, None))
    var containerDepth = 0

    while stack.nonEmpty do
      skipWs()
      stack.pop() match
        case ParseState.ExpectValue(key, keySpan, path, parent) =>
          if pos >= len then
            return failAt(
              DiagnosticCode.SyntaxError,
              "Unexpected end of JSON input",
              pos,
              pos,
              path
            )
          val start = pos
          val c = source.charAt(pos)
          c match
            case '{' =>
              containerDepth += 1
              if containerDepth > limits.maxDepth then
                return failAt(
                  DiagnosticCode.LimitExceeded,
                  s"JSON nesting depth exceeds maxDepth (${limits.maxDepth})",
                  start,
                  start + 1,
                  path
                )
              pos += 1
              val m =
                new MutableNode(nodes.length, CstKind.Object, start, start, key, keySpan, path)
              addNode(m, parent) match
                case Result.Failure(d) => return Result.fail(d)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                case Result.Success(_) => ()
              stack.push(ParseState.ExpectObjectKeyOrEnd(m, first = true))
            case '[' =>
              containerDepth += 1
              if containerDepth > limits.maxDepth then
                return failAt(
                  DiagnosticCode.LimitExceeded,
                  s"JSON nesting depth exceeds maxDepth (${limits.maxDepth})",
                  start,
                  start + 1,
                  path
                )
              pos += 1
              val m = new MutableNode(nodes.length, CstKind.Array, start, start, key, keySpan, path)
              addNode(m, parent) match
                case Result.Failure(d) => return Result.fail(d)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                case Result.Success(_) => ()
              skipWs()
              if pos < len && source.charAt(pos) == ']' then
                pos += 1
                m.end = pos
                containerDepth -= 1
              else
                stack.push(ParseState.AfterArrayValue(m, nextIndex = 1))
                stack.push(ParseState.ExpectValue(None, None, path :+ "0", Some(m)))
            case '"' =>
              parseString(path) match
                case Result.Failure(d) => return Result.fail(d)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                case Result.Success((str, span)) =>
                  val m = new MutableNode(
                    nodes.length,
                    CstKind.String,
                    span.start,
                    span.end,
                    key,
                    keySpan,
                    path,
                    stringValue = Some(str)
                  )
                  addNode(m, parent) match
                    case Result.Failure(d) => return Result.fail(d)
                    case Result.Panic(ex) =>
                      return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                    case Result.Success(_) => ()
            case 't' =>
              if source.startsWith("true", pos) then
                pos += 4
                val m = new MutableNode(
                  nodes.length,
                  CstKind.Bool,
                  start,
                  pos,
                  key,
                  keySpan,
                  path,
                  boolValue = Some(true)
                )
                addNode(m, parent) match
                  case Result.Failure(d) => return Result.fail(d)
                  case Result.Panic(ex) =>
                    return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                  case Result.Success(_) => ()
              else
                return failAt(
                  DiagnosticCode.SyntaxError,
                  "Invalid literal",
                  start,
                  math.min(start + 4, len),
                  path
                )
            case 'f' =>
              if source.startsWith("false", pos) then
                pos += 5
                val m = new MutableNode(
                  nodes.length,
                  CstKind.Bool,
                  start,
                  pos,
                  key,
                  keySpan,
                  path,
                  boolValue = Some(false)
                )
                addNode(m, parent) match
                  case Result.Failure(d) => return Result.fail(d)
                  case Result.Panic(ex) =>
                    return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                  case Result.Success(_) => ()
              else
                return failAt(
                  DiagnosticCode.SyntaxError,
                  "Invalid literal",
                  start,
                  math.min(start + 5, len),
                  path
                )
            case 'n' =>
              if source.startsWith("null", pos) then
                pos += 4
                val m = new MutableNode(nodes.length, CstKind.Null, start, pos, key, keySpan, path)
                addNode(m, parent) match
                  case Result.Failure(d) => return Result.fail(d)
                  case Result.Panic(ex) =>
                    return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                  case Result.Success(_) => ()
              else
                return failAt(
                  DiagnosticCode.SyntaxError,
                  "Invalid literal",
                  start,
                  math.min(start + 4, len),
                  path
                )
            case '-' | '0' | '1' | '2' | '3' | '4' | '5' | '6' | '7' | '8' | '9' =>
              parseNumber(path) match
                case Result.Failure(d) => return Result.fail(d)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                case Result.Success((tok, span)) =>
                  val m = new MutableNode(
                    nodes.length,
                    CstKind.Number,
                    span.start,
                    span.end,
                    key,
                    keySpan,
                    path,
                    numberToken = Some(tok)
                  )
                  addNode(m, parent) match
                    case Result.Failure(d) => return Result.fail(d)
                    case Result.Panic(ex) =>
                      return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                    case Result.Success(_) => ()
            case other =>
              return failAt(
                DiagnosticCode.SyntaxError,
                s"Unexpected character '$other'",
                start,
                start + 1,
                path
              )
          end match

        case ParseState.AfterArrayValue(parent, nextIndex) =>
          if pos >= len then
            return failAt(
              DiagnosticCode.SyntaxError,
              "Unterminated array",
              parent.start,
              pos,
              parent.path
            )
          source.charAt(pos) match
            case ',' =>
              pos += 1
              stack.push(ParseState.AfterArrayValue(parent, nextIndex + 1))
              stack.push(
                ParseState.ExpectValue(None, None, parent.path :+ nextIndex.toString, Some(parent))
              )
            case ']' =>
              pos += 1
              parent.end = pos
              containerDepth -= 1
            case other =>
              return failAt(
                DiagnosticCode.SyntaxError,
                s"Expected ',' or ']' in array, found '$other'",
                pos,
                pos + 1,
                parent.path
              )
          end match

        case ParseState.ExpectObjectKeyOrEnd(parent, first) =>
          if pos >= len then
            return failAt(
              DiagnosticCode.SyntaxError,
              "Unterminated object",
              parent.start,
              pos,
              parent.path
            )
          source.charAt(pos) match
            case '}' if first =>
              pos += 1
              parent.end = pos
              containerDepth -= 1
            case '"' =>
              parseString(parent.path) match
                case Result.Failure(d) => return Result.fail(d)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.SyntaxError, ex.getMessage))
                case Result.Success((k, kSpan)) =>
                  skipWs()
                  if pos >= len || source.charAt(pos) != ':' then
                    return failAt(
                      DiagnosticCode.SyntaxError,
                      "Expected ':' after object key",
                      pos,
                      math.min(pos + 1, len),
                      parent.path :+ k
                    )
                  pos += 1
                  stack.push(ParseState.AfterObjectValue(parent))
                  stack.push(
                    ParseState.ExpectValue(Some(k), Some(kSpan), parent.path :+ k, Some(parent))
                  )
            case other =>
              return failAt(
                DiagnosticCode.SyntaxError,
                if first then s"Expected string key or '}' in object, found '$other'"
                else s"Expected string key after ',' in object, found '$other'",
                pos,
                pos + 1,
                parent.path
              )
          end match

        case ParseState.AfterObjectValue(parent) =>
          if pos >= len then
            return failAt(
              DiagnosticCode.SyntaxError,
              "Unterminated object",
              parent.start,
              pos,
              parent.path
            )
          source.charAt(pos) match
            case ',' =>
              pos += 1
              stack.push(ParseState.ExpectObjectKeyOrEnd(parent, first = false))
            case '}' =>
              pos += 1
              parent.end = pos
              containerDepth -= 1
            case other =>
              return failAt(
                DiagnosticCode.SyntaxError,
                s"Expected ',' or '}' in object, found '$other'",
                pos,
                pos + 1,
                parent.path
              )
          end match
      end match
    end while

    skipWs()
    if pos != len then
      return failAt(
        DiagnosticCode.SyntaxError,
        "Unexpected trailing content after root JSON value",
        pos,
        len,
        Vector.empty
      )

    val frozenNodes = Vector.newBuilder[CstNode]
    val byPath = mutable.HashMap.empty[Vector[String], mutable.ArrayBuffer[SourceLocation]]
    val allLocs = Vector.newBuilder[SourceLocation]

    var i = 0
    while i < nodes.length do
      val m = nodes(i)
      val id = new NodeId(m.index, owner)
      val vSpan = Span(m.start, m.end)
      val cstNode = CstNode(
        id = id,
        kind = m.kind,
        valueSpan = vSpan,
        key = m.key,
        keySpan = m.keySpan,
        path = m.path,
        children = m.children.toVector,
        numberToken = m.numberToken,
        stringValue = m.stringValue,
        boolValue = m.boolValue
      )
      frozenNodes += cstNode
      val loc = SourceLocation(id, m.path, vSpan, m.keySpan, sourceId)
      allLocs += loc
      byPath.getOrElseUpdate(m.path, mutable.ArrayBuffer.empty) += loc
      i += 1
    end while

    val frozenByPath = byPath.iterator.map { case (p, buf) => p -> buf.toVector }.toMap
    val sm = new SourceMap(source, frozenByPath, allLocs.result())
    Result.succeed(
      new CstDocument(source, sourceId, new NodeId(0, owner), frozenNodes.result(), sm, owner)
    )
  end parse

  private enum LowerFrame:
    case Enter(nodeIndex: Int, depth: Int)
    case FinishArr(count: Int)
    case FinishObj(keys: Vector[String])

  def lower(
      cst: CstDocument,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, JsonValue] =
    val work = mutable.Stack[LowerFrame]()
    val out = mutable.Stack[JsonValue]()
    work.push(LowerFrame.Enter(cst.root.index, 0))
    var count = 0

    while work.nonEmpty do
      work.pop() match
        case LowerFrame.Enter(idx, depth) =>
          count += 1
          if count > limits.maxNodes then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Lowering exceeded maxNodes (${limits.maxNodes})"
              )
            )
          if depth > limits.maxDepth then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Lowering exceeded maxDepth (${limits.maxDepth})"
              )
            )
          val n = cst.nodes(idx)
          n.kind match
            case CstKind.Null => out.push(JsonValue.Null)
            case CstKind.Bool => out.push(JsonValue.Bool(n.boolValue.getOrElse(false)))
            case CstKind.String => out.push(JsonValue.Str(n.stringValue.getOrElse("")))
            case CstKind.Number =>
              val tok = n.numberToken.getOrElse("")
              JsonNumber.parse(tok, limits) match
                case Result.Success(num) => out.push(JsonValue.Num(num))
                case Result.Failure(d) =>
                  return Result.fail(d.copy(path = n.path, span = Some(n.valueSpan)))
                case Result.Panic(ex) =>
                  return Result.fail(
                    JsonDiagnostic(
                      DiagnosticCode.InvalidNumber,
                      ex.getMessage,
                      n.path,
                      Some(n.valueSpan)
                    )
                  )
            case CstKind.Array =>
              work.push(LowerFrame.FinishArr(n.children.length))
              var i = n.children.length - 1
              while i >= 0 do
                work.push(LowerFrame.Enter(n.children(i).index, depth + 1))
                i -= 1
            case CstKind.Object =>
              val keys = Vector.newBuilder[String]
              val seen = mutable.HashMap.empty[String, Span]
              var i = 0
              while i < n.children.length do
                val child = cst.nodes(n.children(i).index)
                val k = child.key.getOrElse("")
                val kSpan = child.keySpan.getOrElse(child.valueSpan)
                seen.get(k) match
                  case Some(firstSpan) =>
                    return Result.fail(
                      JsonDiagnostic(
                        code = DiagnosticCode.DuplicateKey,
                        message = s"Duplicate decoded object key '$k'",
                        path = child.path,
                        span = Some(kSpan),
                        relatedSpans = Vector(firstSpan, kSpan)
                      )
                    )
                  case None =>
                    seen.put(k, kSpan)
                    keys += k
                i += 1
              end while
              work.push(LowerFrame.FinishObj(keys.result()))
              var j = n.children.length - 1
              while j >= 0 do
                work.push(LowerFrame.Enter(n.children(j).index, depth + 1))
                j -= 1
          end match
        case LowerFrame.FinishArr(n) =>
          val arr = new Array[JsonValue](n)
          var i = n - 1
          while i >= 0 do
            arr(i) = out.pop()
            i -= 1
          out.push(JsonValue.Arr(arr.toVector))
        case LowerFrame.FinishObj(keys) =>
          val n = keys.length
          val pairs = new Array[(String, JsonValue)](n)
          var i = n - 1
          while i >= 0 do
            pairs(i) = (keys(i), out.pop())
            i -= 1
          out.push(JsonValue.objUnsafe(pairs.toVector))
    end while
    Result.succeed(out.pop())
  end lower

  private enum WriteStep:
    case EmitValue(value: JsonValue, depth: Int)
    case EmitLiteral(text: String)
    case EmitIndent(depth: Int, suffix: String = "")
    case EmitKey(key: String)

  private[openrpc] def compareUtf16(a: String, b: String): Int =
    val minLen = math.min(a.length, b.length)
    var i = 0
    while i < minLen do
      val ca = a.charAt(i)
      val cb = b.charAt(i)
      if ca != cb then return ca.toInt - cb.toInt
      i += 1
    a.length - b.length

  private def writeEscapedString(
      sb: java.lang.StringBuilder,
      s: String,
      maxSource: Int
  ): Result[JsonDiagnostic, Unit] =
    if s == null then
      return Result.fail(
        JsonDiagnostic(DiagnosticCode.InvalidValue, "String value must not be null")
      )
    if hasUnpairedSurrogate(s) then
      return Result.fail(
        JsonDiagnostic(
          DiagnosticCode.InvalidValue,
          "String contains an unpaired UTF-16 surrogate code unit"
        )
      )
    sb.append('"')
    val len = s.length
    var i = 0
    while i < len do
      val c = s.charAt(i)
      c match
        case '"' => sb.append("\\\"")
        case '\\' => sb.append("\\\\")
        case '\b' => sb.append("\\b")
        case '\f' => sb.append("\\f")
        case '\n' => sb.append("\\n")
        case '\r' => sb.append("\\r")
        case '\t' => sb.append("\\t")
        case ch if ch < 0x20 =>
          sb.append("\\u00")
          val hi = (ch.toInt >>> 4) & 0xf
          val lo = ch.toInt & 0xf
          sb.append("0123456789abcdef".charAt(hi))
          sb.append("0123456789abcdef".charAt(lo))
        case ch => sb.append(ch)
      end match
      if sb.length > maxSource then
        return Result.fail(
          JsonDiagnostic(DiagnosticCode.LimitExceeded, s"Output exceeds maxSource ($maxSource)")
        )
      i += 1
    end while
    sb.append('"')
    if sb.length > maxSource then
      Result.fail(
        JsonDiagnostic(DiagnosticCode.LimitExceeded, s"Output exceeds maxSource ($maxSource)")
      )
    else Result.unit
  end writeEscapedString

  def write(
      value: JsonValue,
      format: WriteFormat = WriteFormat.Canonical,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, String] =
    val prettyIndent: Int = format match
      case WriteFormat.Canonical => -1
      case WriteFormat.Pretty(indent) => math.max(0, indent)

    val sb = new java.lang.StringBuilder()
    val stack = mutable.Stack[WriteStep]()
    stack.push(WriteStep.EmitValue(value, 0))
    var nodes = 0

    while stack.nonEmpty do
      stack.pop() match
        case WriteStep.EmitLiteral(lit) =>
          if lit.length.toLong > limits.maxSource.toLong - sb.length.toLong then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Output exceeds maxSource (${limits.maxSource})"
              )
            )
          val _ = sb.append(lit)
        case WriteStep.EmitIndent(depth, suffix) =>
          val spaces = prettyIndent.toLong * depth.toLong
          val needed = 1L + spaces + suffix.length.toLong
          if needed > limits.maxSource.toLong - sb.length.toLong then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Output exceeds maxSource (${limits.maxSource})"
              )
            )
          val _ = sb.append('\n')
          var s = 0L
          while s < spaces do
            val _ = sb.append(' ')
            s += 1L
          if suffix.nonEmpty then
            val _ = sb.append(suffix)
        case WriteStep.EmitKey(k) =>
          writeEscapedString(sb, k, limits.maxSource) match
            case Result.Failure(d) => return Result.fail(d)
            case Result.Panic(ex) =>
              return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidValue, ex.getMessage))
            case Result.Success(_) => ()
        case WriteStep.EmitValue(v, depth) =>
          nodes += 1
          if nodes > limits.maxNodes then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Write exceeded maxNodes (${limits.maxNodes})"
              )
            )
          if depth > limits.maxDepth then
            return Result.fail(
              JsonDiagnostic(
                DiagnosticCode.LimitExceeded,
                s"Write exceeded maxDepth (${limits.maxDepth})"
              )
            )
          v match
            case JsonValue.Null =>
              if 4L > limits.maxSource.toLong - sb.length.toLong then
                return Result.fail(
                  JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                )
              val _ = sb.append("null")
            case JsonValue.Bool(b) =>
              val s = if b then "true" else "false"
              if s.length.toLong > limits.maxSource.toLong - sb.length.toLong then
                return Result.fail(
                  JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                )
              val _ = sb.append(s)
            case JsonValue.Num(n) =>
              val tok = n.token
              if tok.length.toLong > limits.maxSource.toLong - sb.length.toLong then
                return Result.fail(
                  JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                )
              val _ = sb.append(tok)
            case JsonValue.Str(s) =>
              writeEscapedString(sb, s, limits.maxSource) match
                case Result.Failure(d) => return Result.fail(d)
                case Result.Panic(ex) =>
                  return Result.fail(JsonDiagnostic(DiagnosticCode.InvalidValue, ex.getMessage))
                case Result.Success(_) => ()
            case JsonValue.Arr(items) =>
              if items.isEmpty then
                if 2L > limits.maxSource.toLong - sb.length.toLong then
                  return Result.fail(
                    JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                  )
                val _ = sb.append("[]")
              else
                if 1L > limits.maxSource.toLong - sb.length.toLong then
                  return Result.fail(
                    JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                  )
                val _ = sb.append('[')
                stack.push(if prettyIndent >= 0 then WriteStep.EmitIndent(depth, "]")
                else WriteStep.EmitLiteral("]"))
                var i = items.length - 1
                while i >= 0 do
                  stack.push(WriteStep.EmitValue(items(i), depth + 1))
                  if prettyIndent >= 0 then stack.push(WriteStep.EmitIndent(depth + 1))
                  if i > 0 then stack.push(WriteStep.EmitLiteral(","))
                  i -= 1
            case o: JsonValue.Obj =>
              if o.isEmpty then
                if 2L > limits.maxSource.toLong - sb.length.toLong then
                  return Result.fail(
                    JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                  )
                val _ = sb.append("{}")
              else
                if 1L > limits.maxSource.toLong - sb.length.toLong then
                  return Result.fail(
                    JsonDiagnostic(DiagnosticCode.LimitExceeded, "Output exceeds maxSource")
                  )
                val _ = sb.append('{')
                val sorted = o.fields.sortWith((a, b) => compareUtf16(a._1, b._1) < 0)
                val colon = if prettyIndent >= 0 then ": " else ":"
                stack.push(if prettyIndent >= 0 then WriteStep.EmitIndent(depth, "}")
                else WriteStep.EmitLiteral("}"))
                var i = sorted.length - 1
                while i >= 0 do
                  val (k, fv) = sorted(i)
                  stack.push(WriteStep.EmitValue(fv, depth + 1))
                  stack.push(WriteStep.EmitLiteral(colon))
                  stack.push(WriteStep.EmitKey(k))
                  if prettyIndent >= 0 then stack.push(WriteStep.EmitIndent(depth + 1))
                  if i > 0 then stack.push(WriteStep.EmitLiteral(","))
                  i -= 1
          end match
    end while
    Result.succeed(sb.toString)
  end write
end ExactJson
