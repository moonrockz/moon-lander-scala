package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result

/** Path within a SignalR payload value tree, attached to every `CodecError`. */
final case class ValuePath private (private val rendered: String) derives CanEqual:
  /** Append an array/argument index segment (`[i]`). */
  def index(i: Int): ValuePath = ValuePath(s"$rendered[$i]")

  /** Append an object property segment (`.name`). */
  def key(name: String): ValuePath = ValuePath(s"$rendered.$name")

  override def toString: String = rendered

object ValuePath:
  /** Root path `$`. */
  val Root: ValuePath = ValuePath("$")

  /** Named root path such as `arguments`, `result`, or `item`. */
  def named(name: String): ValuePath = ValuePath(name)

/** Expected textual format reported by `CodecError.InvalidText`. */
enum TextFormat derives CanEqual:
  case Base64
  case Timestamp
  case Integer

/** Typed error returned when encoding or decoding a SignalR payload value fails. */
enum CodecError derives CanEqual:
  case TypeMismatch(path: ValuePath, expected: ValueKind, found: ValueKind)
  case LengthMismatch(path: ValuePath, expected: Int, found: Int)
  case MissingProperty(path: ValuePath, name: String)
  case NotAnInteger(path: ValuePath, value: Double)
  case IntegerOutOfRange(path: ValuePath, value: String, min: String, max: String)
  case NotFinite(path: ValuePath, value: Double)
  case UnknownEnumValue(path: ValuePath, value: String)
  case InvalidText(path: ValuePath, format: TextFormat, text: String)
  case NullInOption(path: ValuePath)
  case Rejected(path: ValuePath, detail: String, cause: Option[Any] = None)

  /** Path to the failing value. */
  def path: ValuePath

  /** Human-readable error text including path and violated rule. */
  def message: String = this match
    case TypeMismatch(p, expected, found) =>
      s"$p: expected ${expected.label}, found ${found.label}"
    case LengthMismatch(p, expected, found) =>
      s"$p: expected $expected items, found $found"
    case MissingProperty(p, name) =>
      s"$p: the property \"$name\" is missing"
    case NotAnInteger(p, value) =>
      s"$p: the number $value is not an exact 64-bit integer"
    case IntegerOutOfRange(p, value, min, max) =>
      s"$p: the integer $value is outside the range $min to $max"
    case NotFinite(p, value) =>
      s"$p: the number $value is not finite"
    case UnknownEnumValue(p, value) =>
      s"$p: $value is not a valid enum case"
    case InvalidText(p, format, text) =>
      val form = format match
        case TextFormat.Base64 => "Base64"
        case TextFormat.Timestamp => "ISO 8601 timestamp"
        case TextFormat.Integer => "integer"
      s"$p: \"$text\" is not valid $form text"
    case NullInOption(p) =>
      s"$p: a value that encodes as null cannot be inside an option"
    case Rejected(p, detail, _) =>
      s"$p: $detail"
end CodecError

/** Error raised when two distinct enum cases map to the same wire representation. */
final case class EnumMappingError(ambiguousWireValue: String) derives CanEqual:
  /** Human-readable error text. */
  def message: String =
    s"The wire value $ambiguousWireValue belongs to two different cases of the enum"

/** Validated bidirectional mapping between enum cases `T` and wire values `W`.
  *
  * One case may accept multiple wire aliases (encoding uses the first), while two distinct cases
  * cannot share a wire value.
  */
final class EnumMapping[T, W] private (private[signalr] val cases: Vector[(T, W)])

object EnumMapping:
  /** Construct a validated `EnumMapping`, failing if two distinct cases share a wire value. */
  def from[T, W](cases: Iterable[(T, W)]): Result[EnumMappingError, EnumMapping[T, W]] =
    val vec = cases.toVector
    var i = 0
    while i < vec.length do
      var j = 0
      while j < i do
        if vec(j)._2 == vec(i)._2 && vec(j)._1 != vec(i)._1 then
          return Result.fail(EnumMappingError(vec(i)._2.toString))
        j += 1
      i += 1
    Result.succeed(new EnumMapping(vec))

/** Bidirectional conversion between a Scala type `A` and format-neutral `HubValue`. */
final class Codec[A] private (
    private[signalr] val encodeFn: (A, ValuePath) => Result[CodecError, HubValue],
    private[signalr] val decodeFn: (HubValue, ValuePath) => Result[CodecError, A],
    private[signalr] val absentDefault: Option[A],
    val hasNoResult: Boolean
):
  /** Encode `value` into a `HubValue`. */
  def encode(value: A, path: ValuePath = ValuePath.Root): Result[CodecError, HubValue] =
    encodeFn(value, path)

  /** Decode a `HubValue` into `A`. */
  def decode(value: HubValue, path: ValuePath = ValuePath.Root): Result[CodecError, A] =
    decodeFn(value, path)

  /** Adapt this codec through total functions `from` and `to`. */
  def map[B](from: A => B, to: B => A): Codec[B] =
    new Codec[B](
      (b, path) => encodeFn(to(b), path),
      (hv, path) => decodeFn(hv, path).map(from),
      absentDefault.map(from),
      hasNoResult = false
    )

  /** Build a domain-type codec that decodes only through the smart constructor `parseFn`. */
  def parse[B, E](
      parseFn: A => Result[E, B],
      toRaw: B => A
  )(using render: E => String = (e: E) => e.toString): Codec[B] =
    new Codec[B](
      (b, path) => encodeFn(toRaw(b), path),
      (hv, path) =>
        decodeFn(hv, path).flatMap { raw =>
          parseFn(raw) match
            case Result.Success(v) => Result.succeed(v)
            case Result.Failure(err) =>
              Result.fail(CodecError.Rejected(path, render(err), Some(err)))
            case Result.Panic(ex) => Result.panic(ex)
        },
      absentDefault = None,
      hasNoResult = false
    )
end Codec

/** A named field of a SignalR record codec. */
final case class Field[R, F] private[signalr] (
    property: String,
    codec: Codec[F],
    get: R => F
):
  private[signalr] def encodeInto(
      record: R,
      path: ValuePath,
      entries: scala.collection.mutable.Builder[(String, HubValue), Vector[(String, HubValue)]]
  ): Result[CodecError, Unit] =
    codec.encode(get(record), path.key(property)).map { hv =>
      entries += (property -> hv)
    }

  private[signalr] def decodeFrom(map: HubMap, path: ValuePath): Result[CodecError, F] =
    map.getIgnoreCase(property) match
      case Some(hv) => codec.decode(hv, path.key(property))
      case None =>
        codec.absentDefault match
          case Some(defaultVal) => Result.succeed(defaultVal)
          case None => Result.fail(CodecError.MissingProperty(path, property))
end Field

/** Standard SignalR payload codecs matching `System.Text.Json` Web defaults. */
object Codec:
  /** Largest integer represented exactly by an IEEE-754 JavaScript number (`2^53 - 1`). */
  val MaxSafeInteger: Long = 9007199254740991L

  /** Construct a custom `Codec[A]`. */
  def make[A](
      encode: (A, ValuePath) => Result[CodecError, HubValue],
      decode: (HubValue, ValuePath) => Result[CodecError, A]
  ): Codec[A] =
    new Codec[A](encode, decode, absentDefault = None, hasNoResult = false)

  /** Identity codec for raw `HubValue`. */
  val hubValue: Codec[HubValue] =
    make((v, _) => Result.succeed(v), (v, _) => Result.succeed(v))

  /** Unit codec encoding as `null` and marking hub methods with no result (`Outcome.NoResult`). */
  val unit: Codec[Unit] =
    new Codec[Unit](
      (_, _) => Result.succeed(HubValue.Null),
      (hv, path) =>
        hv match
          case HubValue.Null => Result.succeed(())
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Null, other.kind)),
      absentDefault = None,
      hasNoResult = true
    )

  /** Boolean codec. */
  val bool: Codec[Boolean] =
    make(
      (b, _) => Result.succeed(HubValue.Bool(b)),
      (hv, path) =>
        hv match
          case HubValue.Bool(b) => Result.succeed(b)
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Bool, other.kind))
    )

  /** String codec. */
  val string: Codec[String] =
    make(
      (s, _) => Result.succeed(HubValue.Str(s)),
      (hv, path) =>
        hv match
          case HubValue.Str(s) => Result.succeed(s)
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.String, other.kind))
    )

  final private case class Whole(negative: Boolean, magnitudeUnsigned: Long):
    def render: String =
      if negative then "-" + java.lang.Long.toUnsignedString(magnitudeUnsigned)
      else java.lang.Long.toUnsignedString(magnitudeUnsigned)

  private def wholeOfSigned(n: Long): Whole =
    if n < 0L then Whole(negative = true, magnitudeUnsigned = -(n + 1L) + 1L)
    else Whole(negative = false, magnitudeUnsigned = n)

  private def wholeOfValue(hv: HubValue, path: ValuePath): Result[CodecError, Whole] =
    hv match
      case HubValue.Int64(n) => Result.succeed(wholeOfSigned(n))
      case HubValue.UInt64(bits) =>
        Result.succeed(Whole(negative = false, magnitudeUnsigned = bits))
      case HubValue.DoubleVal(fd) => Result.fail(CodecError.NotAnInteger(path, fd.value))
      case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Integer, other.kind))

  private def wholeInSignedRange(
      w: Whole,
      min: Long,
      max: Long,
      path: ValuePath
  ): Result[CodecError, Long] =
    val low = wholeOfSigned(min)
    val high = wholeOfSigned(max)
    val below =
      if w.negative then
        !low.negative || java.lang.Long
          .compareUnsigned(w.magnitudeUnsigned, low.magnitudeUnsigned) > 0
      else false
    val above =
      if w.negative then false
      else
        !high.negative && java.lang.Long
          .compareUnsigned(w.magnitudeUnsigned, high.magnitudeUnsigned) > 0
    if below || above then
      Result.fail(CodecError.IntegerOutOfRange(path, w.render, min.toString, max.toString))
    else if w.negative then
      if w.magnitudeUnsigned == Long.MinValue then Result.succeed(Long.MinValue)
      else Result.succeed(-w.magnitudeUnsigned)
    else Result.succeed(w.magnitudeUnsigned)
  end wholeInSignedRange

  private def wholeInUnsignedRange(
      w: Whole,
      maxUnsigned: Long,
      path: ValuePath
  ): Result[CodecError, Long] =
    if (w.negative && w.magnitudeUnsigned != 0L) ||
      java.lang.Long.compareUnsigned(w.magnitudeUnsigned, maxUnsigned) > 0
    then
      Result.fail(
        CodecError.IntegerOutOfRange(
          path,
          w.render,
          "0",
          java.lang.Long.toUnsignedString(maxUnsigned)
        )
      )
    else Result.succeed(w.magnitudeUnsigned)

  private def wholeOfDecimalText(text: String, path: ValuePath): Result[CodecError, Whole] =
    val negative = text.startsWith("-")
    val digits = if negative then text.substring(1) else text
    if digits.isEmpty then Result.fail(CodecError.InvalidText(path, TextFormat.Integer, text))
    else
      var mag = 0L
      val maxDiv10 = java.lang.Long.divideUnsigned(-1L, 10L)
      val maxMod10 = java.lang.Long.remainderUnsigned(-1L, 10L)
      var i = 0
      while i < digits.length do
        val c = digits.charAt(i)
        if !Identifiers.isAsciiDigit(c) then
          return Result.fail(CodecError.InvalidText(path, TextFormat.Integer, text))
        val d = (c - '0').toLong
        val cmp = java.lang.Long.compareUnsigned(mag, maxDiv10)
        if cmp > 0 || (cmp == 0 && d > maxMod10) then
          return Result.fail(
            CodecError.IntegerOutOfRange(
              path,
              text,
              "-18446744073709551615",
              "18446744073709551615"
            )
          )
        mag = mag * 10L + d
        i += 1
      end while
      Result.succeed(Whole(negative = negative && mag != 0L, magnitudeUnsigned = mag))
    end if
  end wholeOfDecimalText

  /** Strict 32-bit signed integer codec (never rounds doubles). */
  val int: Codec[Int] =
    make(
      (n, _) => Result.succeed(HubValue.Int64(n.toLong)),
      (hv, path) =>
        wholeOfValue(hv, path)
          .flatMap(wholeInSignedRange(_, Int.MinValue.toLong, Int.MaxValue.toLong, path))
          .map(_.toInt)
    )

  /** Safe JavaScript 64-bit signed integer codec (`-(2^53 - 1)` to `2^53 - 1`). */
  val int64: Codec[Long] =
    make(
      (n, path) =>
        wholeInSignedRange(wholeOfSigned(n), -MaxSafeInteger, MaxSafeInteger, path)
          .map(HubValue.Int64(_)),
      (hv, path) =>
        wholeOfValue(hv, path).flatMap(wholeInSignedRange(_, -MaxSafeInteger, MaxSafeInteger, path))
    )

  /** Explicit full-range 64-bit signed integer codec encoded as decimal JSON text. */
  val int64AsText: Codec[Long] =
    make(
      (n, _) => Result.succeed(HubValue.Str(n.toString)),
      (hv, path) =>
        val whole = hv match
          case HubValue.Str(text) => wholeOfDecimalText(text, path)
          case other => wholeOfValue(other, path)
        whole.flatMap(wholeInSignedRange(_, Long.MinValue, Long.MaxValue, path))
    )

  /** Safe JavaScript unsigned 64-bit integer codec (`0` to `2^53 - 1`, stored as unsigned `Long`
    * bits).
    */
  val uint64: Codec[Long] =
    make(
      (bits, path) =>
        wholeInUnsignedRange(
          Whole(negative = false, magnitudeUnsigned = bits),
          MaxSafeInteger,
          path
        )
          .map(HubValue.UInt64(_)),
      (hv, path) => wholeOfValue(hv, path).flatMap(wholeInUnsignedRange(_, MaxSafeInteger, path))
    )

  /** Explicit full-range unsigned 64-bit integer codec (`0` to `2^64 - 1`) encoded as decimal JSON
    * text.
    */
  val uint64AsText: Codec[Long] =
    make(
      (bits, _) => Result.succeed(HubValue.Str(java.lang.Long.toUnsignedString(bits))),
      (hv, path) =>
        val whole = hv match
          case HubValue.Str(text) => wholeOfDecimalText(text, path)
          case other => wholeOfValue(other, path)
        whole.flatMap(wholeInUnsignedRange(_, -1L, path))
    )

  /** Finite IEEE-754 double codec (rejects NaN and infinity; decodes integers as doubles). */
  val double: Codec[Double] =
    make(
      (d, path) =>
        FiniteDouble.parse(d) match
          case Result.Success(fd) => Result.succeed(HubValue.DoubleVal(fd))
          case Result.Failure(_) => Result.fail(CodecError.NotFinite(path, d))
          case Result.Panic(ex) => Result.panic(ex),
      (hv, path) =>
        hv match
          case HubValue.DoubleVal(fd) => Result.succeed(fd.value)
          case HubValue.Int64(n) => Result.succeed(n.toDouble)
          case HubValue.UInt64(bits) =>
            val d =
              if bits >= 0L then bits.toDouble
              else ((bits >>> 1).toDouble * 2.0) + (bits & 1L).toDouble
            Result.succeed(d)
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Double, other.kind))
    )

  /** Immutable bytes codec (encoded in JSON as padded RFC 4648 Base64). */
  val bytes: Codec[Chunk[Byte]] =
    make(
      (data, _) => Result.succeed(HubValue.Bytes(data)),
      (hv, path) =>
        hv match
          case HubValue.Bytes(data) => Result.succeed(data)
          case HubValue.Str(text) =>
            Base64.decode(text) match
              case Some(data) => Result.succeed(data)
              case None => Result.fail(CodecError.InvalidText(path, TextFormat.Base64, text))
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Bytes, other.kind))
    )

  /** .NET-compatible UTC timestamp codec (100-ns tick resolution, ISO-8601 text in JSON). */
  val timestamp: Codec[Timestamp] =
    make(
      (ts, _) => Result.succeed(HubValue.TimestampVal(ts)),
      (hv, path) =>
        hv match
          case HubValue.TimestampVal(ts) => Result.succeed(ts)
          case HubValue.Str(text) =>
            Timestamp.parse(text) match
              case Result.Success(ts) => Result.succeed(ts)
              case Result.Failure(_) =>
                Result.fail(CodecError.InvalidText(path, TextFormat.Timestamp, text))
              case Result.Panic(ex) => Result.panic(ex)
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Timestamp, other.kind))
    )

  /** Optional value codec (`None` as null; missing record property decodes to `None`; rejects
    * nested `Some` whose inner value encodes as `null`).
    */
  def option[A](inner: Codec[A]): Codec[Option[A]] =
    new Codec[Option[A]](
      (opt, path) =>
        opt match
          case None => Result.succeed(HubValue.Null)
          case Some(a) =>
            inner.encode(a, path).flatMap {
              case HubValue.Null => Result.fail(CodecError.NullInOption(path))
              case hv => Result.succeed(hv)
            },
      (hv, path) =>
        hv match
          case HubValue.Null => Result.succeed(None)
          case other => inner.decode(other, path).map(Some(_)),
      absentDefault = Some(None),
      hasNoResult = false
    )

  /** Homogeneous immutable vector codec. */
  def vector[A](elem: Codec[A]): Codec[Vector[A]] =
    def encodeVec(values: Vector[A], path: ValuePath): Result[CodecError, HubValue] =
      val out = Vector.newBuilder[HubValue]
      var i = 0
      while i < values.length do
        elem.encode(values(i), path.index(i)) match
          case Result.Success(hv) => out += hv
          case Result.Failure(e) => return Result.fail(e)
          case Result.Panic(ex) => return Result.panic(ex)
        i += 1
      Result.succeed(HubValue.Arr(out.result()))

    def decodeVec(hv: HubValue, path: ValuePath): Result[CodecError, Vector[A]] =
      hv match
        case HubValue.Arr(items) =>
          val out = Vector.newBuilder[A]
          var i = 0
          while i < items.length do
            elem.decode(items(i), path.index(i)) match
              case Result.Success(a) => out += a
              case Result.Failure(e) => return Result.fail(e)
              case Result.Panic(ex) => return Result.panic(ex)
            i += 1
          Result.succeed(out.result())
        case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Array, other.kind))

    make(encodeVec, decodeVec)
  end vector

  private def requireItems(
      hv: HubValue,
      expected: Int,
      path: ValuePath
  ): Result[CodecError, Vector[HubValue]] =
    hv match
      case HubValue.Arr(items) =>
        if items.length == expected then Result.succeed(items)
        else Result.fail(CodecError.LengthMismatch(path, expected, items.length))
      case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Array, other.kind))

  /** Positional 2-tuple codec. */
  def tuple2[A, B](a: Codec[A], b: Codec[B]): Codec[(A, B)] =
    make(
      (v, path) =>
        for
          va <- a.encode(v._1, path.index(0))
          vb <- b.encode(v._2, path.index(1))
        yield HubValue.Arr(Vector(va, vb)),
      (hv, path) =>
        for
          items <- requireItems(hv, 2, path)
          va <- a.decode(items(0), path.index(0))
          vb <- b.decode(items(1), path.index(1))
        yield (va, vb)
    )

  /** Positional 3-tuple codec. */
  def tuple3[A, B, C](a: Codec[A], b: Codec[B], c: Codec[C]): Codec[(A, B, C)] =
    make(
      (v, path) =>
        for
          va <- a.encode(v._1, path.index(0))
          vb <- b.encode(v._2, path.index(1))
          vc <- c.encode(v._3, path.index(2))
        yield HubValue.Arr(Vector(va, vb, vc)),
      (hv, path) =>
        for
          items <- requireItems(hv, 3, path)
          va <- a.decode(items(0), path.index(0))
          vb <- b.decode(items(1), path.index(1))
          vc <- c.decode(items(2), path.index(2))
        yield (va, vb, vc)
    )

  /** Positional 4-tuple codec. */
  def tuple4[A, B, C, D](
      a: Codec[A],
      b: Codec[B],
      c: Codec[C],
      d: Codec[D]
  ): Codec[(A, B, C, D)] =
    make(
      (v, path) =>
        for
          va <- a.encode(v._1, path.index(0))
          vb <- b.encode(v._2, path.index(1))
          vc <- c.encode(v._3, path.index(2))
          vd <- d.encode(v._4, path.index(3))
        yield HubValue.Arr(Vector(va, vb, vc, vd)),
      (hv, path) =>
        for
          items <- requireItems(hv, 4, path)
          va <- a.decode(items(0), path.index(0))
          vb <- b.decode(items(1), path.index(1))
          vc <- c.decode(items(2), path.index(2))
          vd <- d.decode(items(3), path.index(3))
        yield (va, vb, vc, vd)
    )

  /** Default .NET numeric ordinal enum codec (0-based position in `cases`). */
  def enumeration[T](cases: Vector[T]): Codec[T] =
    val indexed = cases.zipWithIndex
    // Every position is unique so mapping construction cannot fail.
    val mapping = EnumMapping.from(indexed).getOrElse(sys.error("unique ordinal mapping"))
    enumNumbers(mapping)

  /** Numeric enum codec with explicit integer wire values. */
  def enumNumbers[T](mapping: EnumMapping[T, Int]): Codec[T] =
    make(
      (value, path) =>
        mapping.cases.collectFirst { case (t, w) if t == value => w } match
          case Some(w) => Result.succeed(HubValue.Int64(w.toLong))
          case None => Result.fail(CodecError.UnknownEnumValue(path, value.toString)),
      (hv, path) =>
        wholeOfValue(hv, path)
          .flatMap(wholeInSignedRange(_, Int.MinValue.toLong, Int.MaxValue.toLong, path))
          .flatMap { n =>
            val i = n.toInt
            mapping.cases.collectFirst { case (t, w) if w == i => t } match
              case Some(t) => Result.succeed(t)
              case None => Result.fail(CodecError.UnknownEnumValue(path, i.toString))
          }
    )

  /** Explicit string-named enum codec (exact match first, ASCII case-insensitive fallback). */
  def enumNames[T](mapping: EnumMapping[T, String]): Codec[T] =
    make(
      (value, path) =>
        mapping.cases.collectFirst { case (t, w) if t == value => w } match
          case Some(w) => Result.succeed(HubValue.Str(w))
          case None => Result.fail(CodecError.UnknownEnumValue(path, value.toString)),
      (hv, path) =>
        hv match
          case HubValue.Str(text) =>
            mapping.cases
              .collectFirst { case (t, w) if w == text => t }
              .orElse {
                val lower = HubMap.toAsciiLower(text)
                mapping.cases.collectFirst { case (t, w) if HubMap.toAsciiLower(w) == lower => t }
              } match
              case Some(t) => Result.succeed(t)
              case None => Result.fail(CodecError.UnknownEnumValue(path, text))
          case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.String, other.kind))
    )

  /** Convert snake_case or PascalCase field names to `System.Text.Json` camelCase (`user_name` ->
    * `userName`, `UserName` -> `userName`, `URLValue` -> `urlValue`).
    */
  def camelCase(name: String): String =
    val parts = name.split("_").filter(_.nonEmpty)
    val sb = new StringBuilder(name.length)
    var i = 0
    while i < parts.length do
      val part = parts(i)
      if i == 0 then sb.append(lowerFirstWord(part))
      else
        var j = 0
        while j < part.length do
          val c = part.charAt(j)
          sb.append(if j == 0 && c >= 'a' && c <= 'z' then (c - 32).toChar else c)
          j += 1
      i += 1
    sb.toString
  end camelCase

  private def lowerFirstWord(word: String): String =
    val chars = word.toCharArray
    var i = 0
    var done = false
    while i < chars.length && !done do
      val c = chars(i)
      if !(c >= 'A' && c <= 'Z') then done = true
      else
        val startsNextWord =
          i > 0 && i + 1 < chars.length && !(chars(i + 1) >= 'A' && chars(i + 1) <= 'Z')
        if startsNextWord then done = true
        else
          chars(i) = (c + 32).toChar
          i += 1
    new String(chars)
  end lowerFirstWord

  /** Define a record field whose JSON property defaults to `camelCase(name)` unless overridden. */
  def field[R, F](
      name: String,
      codec: Codec[F],
      get: R => F,
      property: Option[String] = None
  ): Field[R, F] =
    Field(property.getOrElse(camelCase(name)), codec, get)

  private def mapOf(hv: HubValue, path: ValuePath): Result[CodecError, HubMap] =
    hv match
      case HubValue.Obj(m) => Result.succeed(m)
      case other => Result.fail(CodecError.TypeMismatch(path, ValueKind.Map, other.kind))

  private def buildObj(
      entries: Vector[(String, HubValue)],
      path: ValuePath
  ): Result[CodecError, HubValue] =
    HubMap.from(entries) match
      case Result.Success(m) => Result.succeed(HubValue.Obj(m))
      case Result.Failure(err) => Result.fail(CodecError.Rejected(path, err.message, Some(err)))
      case Result.Panic(ex) => Result.panic(ex)

  /** Record codec with 1 field (ignoring unknown JSON properties on decode). */
  def record1[R, A](makeFn: A => R, a: Field[R, A]): Codec[R] =
    make(
      (r, path) =>
        val entries = Vector.newBuilder[(String, HubValue)]
        a.encodeInto(r, path, entries).flatMap(_ => buildObj(entries.result(), path))
      ,
      (hv, path) => mapOf(hv, path).flatMap(m => a.decodeFrom(m, path).map(makeFn))
    )

  /** Record codec with 2 fields. */
  def record2[R, A, B](makeFn: (A, B) => R, a: Field[R, A], b: Field[R, B]): Codec[R] =
    make(
      (r, path) =>
        val entries = Vector.newBuilder[(String, HubValue)]
        for
          _ <- a.encodeInto(r, path, entries)
          _ <- b.encodeInto(r, path, entries)
          obj <- buildObj(entries.result(), path)
        yield obj
      ,
      (hv, path) =>
        for
          m <- mapOf(hv, path)
          va <- a.decodeFrom(m, path)
          vb <- b.decodeFrom(m, path)
        yield makeFn(va, vb)
    )

  /** Record codec with 3 fields. */
  def record3[R, A, B, C](
      makeFn: (A, B, C) => R,
      a: Field[R, A],
      b: Field[R, B],
      c: Field[R, C]
  ): Codec[R] =
    make(
      (r, path) =>
        val entries = Vector.newBuilder[(String, HubValue)]
        for
          _ <- a.encodeInto(r, path, entries)
          _ <- b.encodeInto(r, path, entries)
          _ <- c.encodeInto(r, path, entries)
          obj <- buildObj(entries.result(), path)
        yield obj
      ,
      (hv, path) =>
        for
          m <- mapOf(hv, path)
          va <- a.decodeFrom(m, path)
          vb <- b.decodeFrom(m, path)
          vc <- c.decodeFrom(m, path)
        yield makeFn(va, vb, vc)
    )

  /** Record codec with 4 fields. */
  def record4[R, A, B, C, D](
      makeFn: (A, B, C, D) => R,
      a: Field[R, A],
      b: Field[R, B],
      c: Field[R, C],
      d: Field[R, D]
  ): Codec[R] =
    make(
      (r, path) =>
        val entries = Vector.newBuilder[(String, HubValue)]
        for
          _ <- a.encodeInto(r, path, entries)
          _ <- b.encodeInto(r, path, entries)
          _ <- c.encodeInto(r, path, entries)
          _ <- d.encodeInto(r, path, entries)
          obj <- buildObj(entries.result(), path)
        yield obj
      ,
      (hv, path) =>
        for
          m <- mapOf(hv, path)
          va <- a.decodeFrom(m, path)
          vb <- b.decodeFrom(m, path)
          vc <- c.decodeFrom(m, path)
          vd <- d.decodeFrom(m, path)
        yield makeFn(va, vb, vc, vd)
    )

  /** Record codec with 5 fields. */
  def record5[R, A, B, C, D, E](
      makeFn: (A, B, C, D, E) => R,
      a: Field[R, A],
      b: Field[R, B],
      c: Field[R, C],
      d: Field[R, D],
      e: Field[R, E]
  ): Codec[R] =
    make(
      (r, path) =>
        val entries = Vector.newBuilder[(String, HubValue)]
        for
          _ <- a.encodeInto(r, path, entries)
          _ <- b.encodeInto(r, path, entries)
          _ <- c.encodeInto(r, path, entries)
          _ <- d.encodeInto(r, path, entries)
          _ <- e.encodeInto(r, path, entries)
          obj <- buildObj(entries.result(), path)
        yield obj
      ,
      (hv, path) =>
        for
          m <- mapOf(hv, path)
          va <- a.decodeFrom(m, path)
          vb <- b.decodeFrom(m, path)
          vc <- c.decodeFrom(m, path)
          vd <- d.decodeFrom(m, path)
          ve <- e.decodeFrom(m, path)
        yield makeFn(va, vb, vc, vd, ve)
    )

  /** Record codec with 6 fields. */
  def record6[R, A, B, C, D, E, F](
      makeFn: (A, B, C, D, E, F) => R,
      a: Field[R, A],
      b: Field[R, B],
      c: Field[R, C],
      d: Field[R, D],
      e: Field[R, E],
      f: Field[R, F]
  ): Codec[R] =
    make(
      (r, path) =>
        val entries = Vector.newBuilder[(String, HubValue)]
        for
          _ <- a.encodeInto(r, path, entries)
          _ <- b.encodeInto(r, path, entries)
          _ <- c.encodeInto(r, path, entries)
          _ <- d.encodeInto(r, path, entries)
          _ <- e.encodeInto(r, path, entries)
          _ <- f.encodeInto(r, path, entries)
          obj <- buildObj(entries.result(), path)
        yield obj
      ,
      (hv, path) =>
        for
          m <- mapOf(hv, path)
          va <- a.decodeFrom(m, path)
          vb <- b.decodeFrom(m, path)
          vc <- c.decodeFrom(m, path)
          vd <- d.decodeFrom(m, path)
          ve <- e.decodeFrom(m, path)
          vf <- f.decodeFrom(m, path)
        yield makeFn(va, vb, vc, vd, ve, vf)
    )
end Codec

/** Positional argument list codec for a SignalR hub or client method.
  *
  * Enforces exact arity and roots all decode errors at `arguments` (`arguments[0]`, etc.).
  */
final class Arguments[A] private (
    val count: Int,
    private val encoder: A => Result[CodecError, Vector[HubValue]],
    private val decoder: Vector[HubValue] => Result[CodecError, A]
):
  /** Encode typed arguments into a positional `Vector[HubValue]`. */
  def encode(value: A): Result[CodecError, Vector[HubValue]] = encoder(value)

  /** Decode a positional `Vector[HubValue]` into typed arguments `A`. */
  def decode(values: Vector[HubValue]): Result[CodecError, A] = decoder(values)

object Arguments:
  private val ArgsPath: ValuePath = ValuePath.named("arguments")

  private def checkCount(values: Vector[HubValue], expected: Int): Result[CodecError, Unit] =
    if values.length == expected then Result.succeed(())
    else Result.fail(CodecError.LengthMismatch(ArgsPath, expected, values.length))

  /** Zero-parameter argument codec. */
  val args0: Arguments[Unit] =
    new Arguments[Unit](0, _ => Result.succeed(Vector.empty), checkCount(_, 0))

  /** One-parameter argument codec. */
  def args1[A](a: Codec[A]): Arguments[A] =
    new Arguments[A](
      1,
      v => a.encode(v, ArgsPath.index(0)).map(Vector(_)),
      values => checkCount(values, 1).flatMap(_ => a.decode(values(0), ArgsPath.index(0)))
    )

  private def ofTuple[A](codec: Codec[A], count: Int): Arguments[A] =
    new Arguments[A](
      count,
      v =>
        codec.encode(v, ArgsPath).map {
          case HubValue.Arr(items) => items
          case _ => Vector.empty
        },
      values => checkCount(values, count).flatMap(_ => codec.decode(HubValue.Arr(values), ArgsPath))
    )

  /** Two-parameter argument codec. */
  def args2[A, B](a: Codec[A], b: Codec[B]): Arguments[(A, B)] =
    ofTuple(Codec.tuple2(a, b), 2)

  /** Three-parameter argument codec. */
  def args3[A, B, C](a: Codec[A], b: Codec[B], c: Codec[C]): Arguments[(A, B, C)] =
    ofTuple(Codec.tuple3(a, b, c), 3)

  /** Four-parameter argument codec. */
  def args4[A, B, C, D](
      a: Codec[A],
      b: Codec[B],
      c: Codec[C],
      d: Codec[D]
  ): Arguments[(A, B, C, D)] =
    ofTuple(Codec.tuple4(a, b, c, d), 4)
end Arguments
