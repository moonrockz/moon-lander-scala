package moonrockz.lander.core

import kyo.Duration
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

/** Typed error returned when parsing or constructing an invalid time limit. */
final case class TimeLimitError(input: String, rule: TimeLimitRule) derives CanEqual:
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
        s"unknown unit \"$unit\"; use ms, s, m or h"
      case TimeLimitRule.UnitsOutOfOrder =>
        "write larger units before smaller units, for example 1m30s"
      case TimeLimitRule.RepeatedUnit =>
        "each unit may appear at most once"
      case TimeLimitRule.NotWholeMilliseconds =>
        "each part must be a whole number of milliseconds"
      case TimeLimitRule.NotPositive =>
        "the time limit must be greater than zero"
      case TimeLimitRule.AboveLargest =>
        s"the time limit must not exceed ${TimeLimit.MaxMillis}ms"
    s"Invalid time limit \"$input\": $reason"
  end message
end TimeLimitError

/** Validated positive finite time limit in whole milliseconds (1..Int.MaxValue).
  *
  * Zero-allocation opaque wrapper over `Int`, bridging directly to `kyo.Duration`.
  */
opaque type TimeLimit = Int

object TimeLimit:
  /** Largest representable time limit in milliseconds (`Int.MaxValue`). */
  val MaxMillis: Int = Int.MaxValue

  given CanEqual[TimeLimit, TimeLimit] = CanEqual.derived
  given Ordering[TimeLimit] = Ordering.Int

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
    else if hasDisallowedWhitespace(text) then fail(TimeLimitRule.UnexpectedSpace)
    else if text.charAt(0) == ' ' || text.charAt(text.length - 1) == ' ' then
      fail(TimeLimitRule.UnexpectedSpace)
    else
      parseParts(text, 0, Vector.empty) match
        case Left(rule) => fail(rule)
        case Right(parts) => evaluateParts(parts).fold(fail, Result.succeed)

  private def hasDisallowedWhitespace(text: String): Boolean =
    var i = 0
    while i < text.length do
      val c = text.charAt(i)
      if c != ' ' && c.isWhitespace then return true
      i += 1
    false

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
