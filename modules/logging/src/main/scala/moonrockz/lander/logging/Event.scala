package moonrockz.lander.logging

import kyo.{Json, Render, Schema, Result}
import moonrockz.lander.core.Quoted
import scala.annotation.tailrec

/** The six severities of an event, from the lowest to the highest. */
enum Level(val short: String):
  case Trace extends Level("TRC")
  case Debug extends Level("DBG")
  case Information extends Level("INF")
  case Warning extends Level("WRN")
  case Error extends Level("ERR")
  case Critical extends Level("CRT")

object Level:
  /** Levels compare by severity. */
  given Ordering[Level] = Ordering.by(_.ordinal)

  extension (level: Level)
    /** True when `level` is less severe than `other`. */
    inline def <(other: Level): Boolean = level.ordinal < other.ordinal

    /** True when `level` is `other` or less severe. */
    inline def <=(other: Level): Boolean = level.ordinal <= other.ordinal

    /** True when `level` is more severe than `other`. */
    inline def >(other: Level): Boolean = level.ordinal > other.ordinal

    /** True when `level` is `other` or more severe. */
    inline def >=(other: Level): Boolean = level.ordinal >= other.ordinal
end Level

/** A threshold for events. `Off` rejects every level, `Critical` too. */
enum LevelFilter:
  case Off
  case AtLeast(minimum: Level)
  def allows(level: Level): Boolean = this match
    case Off => false
    case AtLeast(min) => level >= min

object LevelFilter:
  /** The filter of a logger with no setting: `AtLeast(Information)`. */
  val default: LevelFilter = AtLeast(Level.Information)

  /** The text of a filter: the level name, or `Off`. */
  given Render[LevelFilter] = Render.from {
    case Off => "Off"
    case AtLeast(minimum) => minimum.toString
  }

/** The rule of a category prefix that an input breaks. */
enum CategoryPrefixRule:
  case Empty
  case TooLong
  case LeadingDot
  case TrailingDot
  case EmptySegment

  /** The first code point outside U+0021 to U+007E. */
  case InvalidCharacter(codePoint: Int)

/** Typed error of a logging filter rule. It holds the input and names the broken rule. */
enum FilterError:
  case InvalidCategoryPrefix(input: String, rule: CategoryPrefixRule)

  /** Text for people that describes the fault, in the wording of `moonrockz/moon-lander`. The input
    * and the character are quoted and escaped.
    */
  def message: String = this match
    case InvalidCategoryPrefix(input, _) =>
      s"Invalid category prefix ${Quoted.text(input)}: $reason"

  /** The broken rule in words, without the input. A character that breaks the rule is quoted. */
  def reason: String = this match
    case InvalidCategoryPrefix(_, rule) =>
      rule match
        case CategoryPrefixRule.Empty => "prefix must not be empty"
        case CategoryPrefixRule.TooLong =>
          s"prefix must be at most ${CategoryPrefix.MaxLength} characters"
        case CategoryPrefixRule.LeadingDot => "prefix must not start with '.'"
        case CategoryPrefixRule.TrailingDot => "prefix must not end with '.'"
        case CategoryPrefixRule.EmptySegment => "prefix must not contain an empty segment ('..')"
        case CategoryPrefixRule.InvalidCharacter(codePoint) =>
          s"character ${Quoted.character(codePoint)} is not allowed in a category prefix"
end FilterError

/** A validated category prefix with dot-separated segments, for example `morphir.build`. */
opaque type CategoryPrefix = String
object CategoryPrefix:
  /** The largest number of characters in a prefix. */
  val MaxLength: Int = 256

  given Ordering[CategoryPrefix] = Ordering.String
  given Render[CategoryPrefix] = Render.from(identity)

  /** A prefix has 1 to 256 characters from U+0021 to U+007E. It does not start or end with a dot
    * and has no empty segment. The rules are checked in this order: empty, too long, leading dot,
    * trailing dot, and then the first bad character or empty segment from the left.
    */
  def parse(input: String): Result[FilterError, CategoryPrefix] =
    val length = input.codePointCount(0, input.length)
    if length == 0 then invalid(input, CategoryPrefixRule.Empty)
    else if length > MaxLength then invalid(input, CategoryPrefixRule.TooLong)
    else if input.charAt(0) == '.' then invalid(input, CategoryPrefixRule.LeadingDot)
    else if input.charAt(input.length - 1) == '.' then
      invalid(input, CategoryPrefixRule.TrailingDot)
    else scan(input, 0, previousDot = false)

  private def invalid(input: String, rule: CategoryPrefixRule): Result[FilterError, Nothing] =
    Result.fail(FilterError.InvalidCategoryPrefix(input, rule))

  @tailrec
  private def scan(
      input: String,
      index: Int,
      previousDot: Boolean
  ): Result[FilterError, CategoryPrefix] =
    if index >= input.length then Result.succeed(input)
    else
      val codePoint = input.codePointAt(index)
      val dot = codePoint == 0x2e
      if codePoint < 0x21 || codePoint > 0x7e then
        invalid(input, CategoryPrefixRule.InvalidCharacter(codePoint))
      else if dot && previousDot then invalid(input, CategoryPrefixRule.EmptySegment)
      else scan(input, index + Character.charCount(codePoint), dot)

  extension (prefix: CategoryPrefix)
    def value: String = prefix

    /** True when `category` is the prefix or starts with the prefix and a dot. */
    def matches(category: String): Boolean =
      category == prefix || category.startsWith(prefix + ".")
end CategoryPrefix

/** A default filter and filters for category prefixes. The longest matching prefix decides. */
final case class FilterRules(
    default: LevelFilter = LevelFilter.default,
    categories: Map[CategoryPrefix, LevelFilter] = Map.empty
):
  /** The prefix rules from the longest prefix to the shortest, and by text for equal lengths. */
  val rules: Vector[(CategoryPrefix, LevelFilter)] =
    categories.toVector.sortBy((prefix, _) => (-prefix.value.length, prefix.value))

  /** A copy with `prefix` set to `filter`. A rule that the prefix had is replaced. */
  def withRule(prefix: CategoryPrefix, filter: LevelFilter): FilterRules =
    copy(categories = categories.updated(prefix, filter))

  /** The filter for `category`: the longest matching prefix rule, or the default. */
  def resolve(category: Option[String]): LevelFilter =
    category
      .flatMap(name =>
        rules.collectFirst { case (prefix, filter) if prefix.matches(name) => filter }
      )
      .getOrElse(default)

  def allows(category: Option[String], level: Level): Boolean = resolve(category).allows(level)
end FilterRules

object FilterRules:
  /** Rules with the default `AtLeast(level)` and no prefix rule. */
  def fromLevel(level: Level): FilterRules = FilterRules(LevelFilter.AtLeast(level))

  /** Rules that reject every event. */
  val off: FilterRules = FilterRules(LevelFilter.Off)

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
object Property:
  /** A property with `value` encoded now. A later change to `value` does not reach it. */
  def of[A: LogEncoder](name: String, value: A): Property =
    Property(name, LogEncoder[A].encode(value))

/** The error given to a write, and its text read one time when the event was bound. Only
  * `LogEvent.bind` makes one, so the text is always the text of the value.
  */
final case class LogError private[logging] (value: Throwable, text: String)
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
    error: Option[LogError]
):
  lazy val message: String = segments.iterator.map(_.text).mkString

  /** Context properties from the outer scope to the inner scope, then the template properties. */
  def allProperties: Vector[Property] = context ++ properties

  /** The value of the first template property `name`. Context properties are not searched. */
  def property(name: String): Option[LogValue] = properties.collectFirst {
    case Property(`name`, value) => value
  }
  private[logging] def enrich(values: Vector[Property]) = copy(context = values ++ context)

  /** Set the category when the event has none. A category from the call site stays. */
  private[logging] def named(name: String) =
    if category.isEmpty then copy(category = Some(name)) else this
end LogEvent

object LogEvent:
  /** Scan once. Repeated holes display the first binding but retain every positional property. */
  def bind(
      level: Level,
      category: Option[String],
      template: String,
      args: Seq[Arg],
      error: Option[Throwable] = None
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
      error.map(value => LogError(value, String.valueOf(value)))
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
