package moonrockz.lander.logging

import kyo.{Json, Schema, Result}

enum Level(val short: String):
  case Trace extends Level("TRC")
  case Debug extends Level("DBG")
  case Information extends Level("INF")
  case Warning extends Level("WRN")
  case Error extends Level("ERR")
  case Critical extends Level("CRT")

enum LevelFilter:
  case Off
  case AtLeast(minimum: Level)
  def allows(level: Level): Boolean = this match
    case Off => false
    case AtLeast(min) => level.ordinal >= min.ordinal

opaque type CategoryPrefix = String
object CategoryPrefix:
  enum Invalid:
    case Length, EmptyPart, Character
  def parse(s: String): Result[Invalid, CategoryPrefix] =
    if s.isEmpty || s.length > 256 then Result.fail(Invalid.Length)
    else if s.startsWith(".") || s.endsWith(".") || s.contains("..") then
      Result.fail(Invalid.EmptyPart)
    else if s.exists(c => c < '!' || c > '~') then Result.fail(Invalid.Character)
    else Result.succeed(s)
  extension (prefix: CategoryPrefix)
    def value: String = prefix
    def matches(s: String): Boolean = s == prefix || s.startsWith(prefix + ".")

final case class FilterRules(
    default: LevelFilter = LevelFilter.AtLeast(Level.Information),
    categories: Map[CategoryPrefix, LevelFilter] = Map.empty
):
  private val priority = categories.toVector.sortBy(p => -p._1.value.length)
  def allows(category: Option[String], level: Level): Boolean =
    category
      .flatMap(c => priority.collectFirst { case (prefix, f) if prefix.matches(c) => f })
      .getOrElse(default)
      .allows(level)

/** A frozen JSON fragment and its template display value. */
final case class LogValue private (json: String, text: String)
object LogValue:
  private[logging] def raw(json: String, text: String): LogValue = new LogValue(json, text)
  private[logging] val trueVal: LogValue = new LogValue("true", "true")
  private[logging] val falseVal: LogValue = new LogValue("false", "false")
  private[logging] val redactedVal: LogValue = new LogValue("\"[redacted]\"", "[redacted]")

  def encode[A: Schema](a: A): LogValue =
    val json = summon[Schema[A]].encodeString[PropertyJson.type](a)(using PropertyJson)
    new LogValue(
      json,
      if json.startsWith("\"") then Json.decode[String](json).getOrElse(json) else json
    )
  val empty: LogValue = new LogValue("null", "null")

trait LogEncoder[-A]:
  self =>
  def encode(a: A): LogValue
  final def contramap[B](f: B => A): LogEncoder[B] = b => self.encode(f(b))
object LogEncoder:
  def apply[A](using enc: LogEncoder[A]): LogEncoder[A] = enc
  def derived[A: Schema]: LogEncoder[A] = a => LogValue.encode(a)
  given LogEncoder[String] = s =>
    if s == null then LogValue.empty else LogValue.raw(JsonString.quote(s), s)
  given LogEncoder[Int] = i =>
    val s = i.toString
    LogValue.raw(s, s)
  given LogEncoder[Long] = l =>
    val s = l.toString
    LogValue.raw(s, s)
  given LogEncoder[Boolean] = b => if b then LogValue.trueVal else LogValue.falseVal
  given LogEncoder[Double] = d =>
    if d.isFinite then
      val s = JsonString.formatDouble(d)
      LogValue.raw(s, s)
    else LogValue.empty
  given LogEncoder[LogValue] = v => v
  def redacted[A]: LogEncoder[A] = _ => LogValue.redactedVal
end LogEncoder

final class Arg private (private[logging] val evaluate: () => LogValue)
object Arg:
  def apply[A](value: => A)(using enc: LogEncoder[A]): Arg = new Arg(() => enc.encode(value))
  def later(value: => LogValue): Arg = new Arg(() => value)

final case class Property(name: String, value: LogValue)
enum Segment:
  case Literal(s: String)
  case Bound(property: Property)
  def text: String = this match
    case Literal(s) => s
    case Bound(p) => p.value.text

final case class LogEvent private (
    level: Level,
    category: Option[String],
    template: String,
    properties: Vector[Property],
    context: Vector[Property],
    segments: Vector[Segment],
    error: Option[String]
):
  lazy val message: String = segments.iterator.map(_.text).mkString
  def allProperties: Vector[Property] = context ++ properties
  private[logging] def enrich(values: Vector[Property]) = copy(context = values ++ context)
  private[logging] def named(name: String) = copy(category = Some(name))

object LogEvent:
  /** Scan once. Repeated holes display the first binding but retain every positional property. */
  def bind(
      level: Level,
      category: Option[String],
      template: String,
      args: Seq[Arg],
      error: Option[String] = None
  ): LogEvent =
    val first = scala.collection.mutable.Map.empty[String, Property]
    val properties = Vector.newBuilder[Property]
    val segments = Vector.newBuilder[Segment]
    val literal = new StringBuilder
    val values = args.iterator
    def flush(): Unit = if literal.nonEmpty then
      segments += Segment.Literal(literal.result())
      literal.clear()
    var i = 0
    while i < template.length do
      val c = template(i)
      if (c == '{' || c == '}') && i + 1 < template.length && template(i + 1) == c then
        literal.append(c)
        i += 2
      else if c == '{' then
        var end = i + 1
        while end < template.length && (template(end) == '_' || (template(end) <= 127 && template(
            end
          ).isLetterOrDigit))
        do end += 1
        if end > i + 1 && end < template.length && template(end) == '}' then
          val key = template.substring(i + 1, end)
          if values.hasNext then
            val property = Property(key, values.next().evaluate())
            properties += property
            val _ = first.getOrElseUpdate(key, property)
          first.get(key) match
            case Some(p) =>
              flush()
              segments += Segment.Bound(p)
            case None => literal.append(template.substring(i, end + 1))
          i = end + 1
        else
          literal.append(c)
          i += 1
        end if
      else
        literal.append(c)
        i += 1
      end if
    end while
    flush()
    new LogEvent(
      level,
      category,
      template,
      properties.result(),
      Vector.empty,
      segments.result(),
      error
    )
  end bind
end LogEvent

/** Only numeric NaN and infinity become null. Literal strings retain their original text. */
private object PropertyJson extends kyo.Codec:
  private val json = summon[Json]
  def newReader(input: kyo.Span[Byte])(using kyo.Frame) = json.newReader(input)
  def newWriter(): kyo.Codec.Writer = new kyo.Codec.Writer:
    private val delegate = json.newWriter()
    export delegate.{
      objectStart,
      objectEnd,
      arrayStart,
      arrayEnd,
      fieldBytes,
      string,
      int,
      long,
      boolean,
      short,
      byte,
      nil,
      mapStart,
      mapEnd,
      bytes,
      bigInt,
      bigDecimal,
      instant,
      duration,
      result
    }
    override def canWriteTopLevelNonObject = true
    override def codecName = "Json"
    def char(value: Char): Unit = delegate.string(value.toString)
    def float(value: Float): Unit = if value.isFinite then delegate.float(value) else delegate.nil()
    def double(value: Double): Unit =
      if value.isFinite then delegate.double(value) else delegate.nil()
end PropertyJson
