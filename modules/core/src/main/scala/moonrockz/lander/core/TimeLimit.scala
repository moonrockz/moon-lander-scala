package moonrockz.lander.core

import kyo.Duration
import kyo.Render
import kyo.Result
import scala.annotation.tailrec

/** The rule of a time limit that an input breaks. */
enum TimeLimitRule derives CanEqual:
  case Empty
  case UnexpectedSpace
  case NotANumber
  case MissingUnit
  case UnknownUnit(unit: String)
  case UnitsOutOfOrder
  case RepeatedUnit
  case NotWholeMilliseconds
  case NotPositive
  case AboveLargest

/** Typed error returned when parsing or constructing an invalid time limit.
  *
  * For a constructor that takes a count, `input` is the count with its unit, for example `-1ms`.
  */
final case class TimeLimitError(input: String, rule: TimeLimitRule) derives CanEqual:
  /** Text for people that describes the fault.
    *
    * The wording is the wording of `moonrockz/moon-lander`. The input and an unknown unit are
    * quoted and escaped, so no character below U+0020 appears in the message.
    */
  def message: String =
    val reason = rule match
      case TimeLimitRule.Empty => "the text is empty"
      case TimeLimitRule.UnexpectedSpace =>
        "use at most one space, and only between a number and its unit or between parts"
      case TimeLimitRule.NotANumber =>
        "each part must start with a number such as 10 or 1.5"
      case TimeLimitRule.MissingUnit =>
        "each number needs a unit, such as ms, s, m or h"
      case TimeLimitRule.UnknownUnit(unit) =>
        s"the unit ${TimeLimitError.quoted(unit)} is not known; " +
          "use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s)"
      case TimeLimitRule.UnitsOutOfOrder =>
        "the parts must go from the largest unit to the smallest"
      case TimeLimitRule.RepeatedUnit =>
        "each unit can occur only one time"
      case TimeLimitRule.NotWholeMilliseconds =>
        "each part must be a whole number of milliseconds"
      case TimeLimitRule.NotPositive =>
        "the value must be greater than zero"
      case TimeLimitRule.AboveLargest =>
        s"the value must not be more than ${TimeLimit.MaxMillis} milliseconds " +
          s"(${TimeLimit.LargestText})"
    s"Invalid time limit ${TimeLimitError.quoted(input)}: $reason"
  end message
end TimeLimitError

object TimeLimitError:
  private val hex = "0123456789abcdef"

  /** `text` in double quotes with the escapes of a MoonBit string literal: `\"`, `\\`, `\n`, `\r`,
    * `\b`, `\t`, and `\u{hh}` for every other character below U+0020. Other characters stay.
    */
  private def quoted(text: String): String =
    val out = new StringBuilder(text.length + 2)
    out.append('"')
    var i = 0
    while i < text.length do
      text.charAt(i) match
        case '"' => out.append("\\\"")
        case '\\' => out.append("\\\\")
        case '\n' => out.append("\\n")
        case '\r' => out.append("\\r")
        case '\b' => out.append("\\b")
        case '\t' => out.append("\\t")
        case c if c < ' ' =>
          out.append("\\u{").append(hex.charAt(c >> 4)).append(hex.charAt(c & 0xf)).append('}')
        case c => out.append(c)
      i += 1
    out.append('"').toString
  end quoted
end TimeLimitError

/** Validated positive finite time limit in whole milliseconds (1..Int.MaxValue).
  *
  * Zero-allocation opaque wrapper over `Int`, bridging directly to `kyo.Duration`.
  */
opaque type TimeLimit = Int

object TimeLimit:
  /** Largest representable time limit in milliseconds (`Int.MaxValue`). */
  val MaxMillis: Int = Int.MaxValue

  /** The text form of the largest time limit. */
  private[core] val LargestText = "596h31m23s647ms"

  given CanEqual[TimeLimit, TimeLimit] = CanEqual.derived
  given Ordering[TimeLimit] = Ordering.Int

  /** Renders the canonical text, for example `2m30s`.
    *
    * Inside this object a `TimeLimit` is an `Int`, so this instance is also a `Render[Int]` here.
    * Do not render a plain `Int` in this object.
    */
  given Render[TimeLimit] = Render.from(_.canonical)

  private enum UnitKind(val millis: Long, val rank: Int, val shortName: String):
    case Hour extends UnitKind(3_600_000L, 3, "h")
    case Minute extends UnitKind(60_000L, 2, "m")
    case Second extends UnitKind(1_000L, 1, "s")
    case Millisecond extends UnitKind(1L, 0, "ms")

  final private case class ParsedPart(whole: String, fraction: String, unit: UnitKind)

  /** Construct a time limit from positive milliseconds. */
  def ofMillis(millis: Long): Result[TimeLimitError, TimeLimit] =
    if millis <= 0L then Result.fail(TimeLimitError(s"${millis}ms", TimeLimitRule.NotPositive))
    else if millis > MaxMillis.toLong then
      Result.fail(TimeLimitError(s"${millis}ms", TimeLimitRule.AboveLargest))
    else Result.succeed(millis.toInt)

  /** Construct a time limit from positive seconds. */
  def ofSeconds(seconds: Long): Result[TimeLimitError, TimeLimit] =
    if seconds <= 0L then Result.fail(TimeLimitError(s"${seconds}s", TimeLimitRule.NotPositive))
    else if seconds > (MaxMillis.toLong / 1_000L) then
      Result.fail(TimeLimitError(s"${seconds}s", TimeLimitRule.AboveLargest))
    else Result.succeed((seconds * 1_000L).toInt)

  /** Construct a time limit from a Kyo `Duration` (requires positive finite whole milliseconds). */
  def fromKyo(duration: Duration): Result[TimeLimitError, TimeLimit] =
    val nanos = duration.toNanos
    if nanos <= 0L then Result.fail(TimeLimitError(s"${nanos}ns", TimeLimitRule.NotPositive))
    else if nanos % 1_000_000L != 0L then
      Result.fail(TimeLimitError(s"${nanos}ns", TimeLimitRule.NotWholeMilliseconds))
    else ofMillis(nanos / 1_000_000L)

  /** Parse a human-readable time limit such as `2m30s`, `1.5s`, or `500ms`. */
  def parse(text: String): Result[TimeLimitError, TimeLimit] =
    def fail(rule: TimeLimitRule): Result[TimeLimitError, TimeLimit] =
      Result.fail(TimeLimitError(text, rule))

    if text.isEmpty then fail(TimeLimitRule.Empty)
    else if text.charAt(0) == ' ' || text.charAt(text.length - 1) == ' ' ||
      hasDisallowedWhitespace(text)
    then fail(TimeLimitRule.UnexpectedSpace)
    else
      parseParts(text, 0, Vector.empty) match
        case Left(rule) => fail(rule)
        case Right(parts) => evaluateParts(parts).fold(fail, Result.succeed)

  /** True for a character with the Unicode `White_Space` property.
    *
    * The set is fixed here, not read from a platform table: `Char.isWhitespace` leaves out U+0085,
    * U+00A0, U+2007 and U+202F and adds U+001C to U+001F. Every member is in the Basic Multilingual
    * Plane, so a scan by UTF-16 unit finds the same characters as a scan by code point.
    */
  private def isWhiteSpace(c: Char): Boolean =
    (c >= '\u0009' && c <= '\u000D') || c == ' ' || c == '\u0085' || c == '\u00A0' ||
      c == '\u1680' || (c >= '\u2000' && c <= '\u200A') || c == '\u2028' || c == '\u2029' ||
      c == '\u202F' || c == '\u205F' || c == '\u3000'

  @tailrec
  private def hasDisallowedWhitespace(text: String, index: Int = 0): Boolean =
    if index >= text.length then false
    else
      val c = text.charAt(index)
      (c != ' ' && isWhiteSpace(c)) || hasDisallowedWhitespace(text, index + 1)

  private def unitOf(raw: String): Option[UnitKind] =
    raw match
      case "ms" | "millisecond" | "milliseconds" => Some(UnitKind.Millisecond)
      case "s" | "second" | "seconds" => Some(UnitKind.Second)
      case "m" | "minute" | "minutes" => Some(UnitKind.Minute)
      case "h" | "hour" | "hours" => Some(UnitKind.Hour)
      case _ => None

  private def isDigit(c: Char): Boolean = c >= '0' && c <= '9'

  private def isUnitChar(c: Char): Boolean = !isDigit(c) && c != ' ' && c != '.'

  @tailrec
  private def takeWhileIndex(text: String, start: Int, pred: Char => Boolean): Int =
    if start < text.length && pred(text.charAt(start)) then takeWhileIndex(text, start + 1, pred)
    else start

  private def skipOptionalSingleSpace(text: String, index: Int): Either[TimeLimitRule, Int] =
    if index >= text.length || text.charAt(index) != ' ' then Right(index)
    else if index + 1 < text.length && text.charAt(index + 1) != ' ' then Right(index + 1)
    else Left(TimeLimitRule.UnexpectedSpace)

  @tailrec
  private def parseParts(
      text: String,
      index: Int,
      acc: Vector[ParsedPart]
  ): Either[TimeLimitRule, Vector[ParsedPart]] =
    if index >= text.length then Right(acc)
    else
      val wholeEnd = takeWhileIndex(text, index, isDigit)
      val whole = text.substring(index, wholeEnd)
      if whole.isEmpty then Left(TimeLimitRule.NotANumber)
      else
        val (fraction, afterNum) =
          if wholeEnd < text.length && text.charAt(wholeEnd) == '.' then
            val fracStart = wholeEnd + 1
            val fracEnd = takeWhileIndex(text, fracStart, isDigit)
            val frac = text.substring(fracStart, fracEnd)
            (Some(frac), fracEnd)
          else (None, wholeEnd)

        fraction match
          case Some("") => Left(TimeLimitRule.NotANumber)
          case _ =>
            val fracStr = fraction.getOrElse("")
            if afterNum < text.length && text.charAt(afterNum) == '.' then
              Left(TimeLimitRule.NotANumber)
            else
              skipOptionalSingleSpace(text, afterNum) match
                case Left(rule) => Left(rule)
                case Right(unitStart) =>
                  val unitEnd = takeWhileIndex(text, unitStart, isUnitChar)
                  val unitText = text.substring(unitStart, unitEnd)
                  if unitText.isEmpty then Left(TimeLimitRule.MissingUnit)
                  else
                    unitOf(unitText) match
                      case None => Left(TimeLimitRule.UnknownUnit(unitText))
                      case Some(unit) =>
                        val nextParts = acc :+ ParsedPart(whole, fracStr, unit)
                        skipOptionalSingleSpace(text, unitEnd) match
                          case Left(rule) => Left(rule)
                          case Right(nextIndex) => parseParts(text, nextIndex, nextParts)
            end if
        end match
      end if

  private def evaluateParts(parts: Vector[ParsedPart]): Either[TimeLimitRule, TimeLimit] =
    val orderCheck = parts.sliding(2).collectFirst {
      case Seq(prev, next) if next.unit.rank == prev.unit.rank => TimeLimitRule.RepeatedUnit
      case Seq(prev, next) if next.unit.rank > prev.unit.rank => TimeLimitRule.UnitsOutOfOrder
    }
    orderCheck match
      case Some(err) => Left(err)
      case None =>
        @tailrec
        def loop(idx: Int, total: Long, above: Boolean): Either[TimeLimitRule, TimeLimit] =
          if idx >= parts.length then
            if !above && total <= 0L then Left(TimeLimitRule.NotPositive)
            else if above || total > MaxMillis.toLong then Left(TimeLimitRule.AboveLargest)
            else Right(total.toInt)
          else
            val part = parts(idx)
            val whole = trimLeadingZeros(part.whole)
            val fraction = trimTrailingZeros(part.fraction)
            if fraction.length > 7 then Left(TimeLimitRule.NotWholeMilliseconds)
            else
              val unitMillis = part.unit.millis
              val divisor = powerOfTen(fraction.length)
              val scaledFrac = digitsValue(fraction) * unitMillis
              if scaledFrac % divisor != 0L then Left(TimeLimitRule.NotWholeMilliseconds)
              else if whole.length > 10 then loop(idx + 1, total, above = true)
              else
                val partMillis = digitsValue(whole) * unitMillis + (scaledFrac / divisor)
                loop(idx + 1, total + partMillis, above)

        loop(0, 0L, above = false)
    end match
  end evaluateParts

  private def trimLeadingZeros(s: String): String =
    var i = 0
    while i < s.length && s.charAt(i) == '0' do i += 1
    s.substring(i)

  private def trimTrailingZeros(s: String): String =
    var end = s.length
    while end > 0 && s.charAt(end - 1) == '0' do end -= 1
    s.substring(0, end)

  private def digitsValue(digits: String): Long =
    var acc = 0L
    var i = 0
    while i < digits.length do
      acc = acc * 10L + (digits.charAt(i) - '0').toLong
      i += 1
    acc

  private def powerOfTen(exponent: Int): Long =
    var acc = 1L
    var i = 0
    while i < exponent do
      acc *= 10L
      i += 1
    acc

  extension (limit: TimeLimit)
    /** Whole milliseconds (always in `1..Int.MaxValue`). */
    def millis: Int = limit

    /** Convert directly to a `kyo.Duration`. */
    def toKyoDuration: Duration = Duration.fromNanos(limit.toLong * 1_000_000L)

    /** True when this limit is shorter than `other`. A limit is an `Int` here, so each of the four
      * comparisons is the `Int` comparison and costs nothing at run time.
      */
    inline def <(other: TimeLimit): Boolean = (limit: Int) < (other: Int)

    /** True when this limit is shorter than `other` or equal to it. */
    inline def <=(other: TimeLimit): Boolean = (limit: Int) <= (other: Int)

    /** True when this limit is longer than `other`. */
    inline def >(other: TimeLimit): Boolean = (limit: Int) > (other: Int)

    /** True when this limit is longer than `other` or equal to it. */
    inline def >=(other: TimeLimit): Boolean = (limit: Int) >= (other: Int)

    /** Canonical shortest text (for example `2m30s` or `1s500ms`) that round-trips via `parse`. */
    def canonical: String =
      val sb = new StringBuilder
      var rest = limit
      val units = Array(
        UnitKind.Hour,
        UnitKind.Minute,
        UnitKind.Second,
        UnitKind.Millisecond
      )
      var i = 0
      while i < units.length do
        val u = units(i)
        val size = u.millis.toInt
        val count = rest / size
        rest = rest % size
        if count > 0 then
          sb.append(count)
          sb.append(u.shortName)
        i += 1
      sb.toString
    end canonical
  end extension
end TimeLimit
