package moonrockz.lander.signalr

import kyo.Result

/** Field within an ISO-8601 timestamp that failed range validation. */
enum TimestampField derives CanEqual:
  case Year
  case Month
  case Day
  case Hour
  case Minute
  case Second
  case OffsetHour
  case OffsetMinute

/** Rule violated when parsing or constructing a `Timestamp`. */
enum TimestampRule derives CanEqual:
  case Syntax
  case FieldOutOfRange(field: TimestampField)
  case TooPrecise
  case InvalidNanoseconds(nanos: Int)
  case OutOfRange

/** Typed error returned for invalid SignalR timestamps. */
final case class TimestampError(input: String, rule: TimestampRule) derives CanEqual:
  /** Human-readable error message. */
  def message: String =
    val detail = rule match
      case TimestampRule.Syntax =>
        "expected RFC 3339 / ISO-8601 timestamp with Z or +/-HH:MM offset"
      case TimestampRule.FieldOutOfRange(f) => s"field $f is out of range"
      case TimestampRule.TooPrecise =>
        "fractional seconds exceed 7 digits (100-nanosecond .NET tick precision)"
      case TimestampRule.InvalidNanoseconds(ns) =>
        s"nanoseconds $ns must be in 0..999999900 and a multiple of 100"
      case TimestampRule.OutOfRange =>
        "timestamp must be between 0001-01-01T00:00:00Z and 9999-12-31T23:59:59.9999999Z"
    s"Invalid timestamp \"$input\": $detail"

/** UTC timestamp with .NET-compatible 100-nanosecond tick resolution (years 0001..9999).
  *
  * Stores UTC Unix seconds and nanoseconds in `0..999_999_900` (multiples of 100). Formats
  * canonically as UTC ISO-8601 with `Z` and trailing fractional zeros trimmed.
  */
final case class Timestamp private (unixSeconds: Long, nanoseconds: Int) derives CanEqual:
  override def toString: String =
    val totalDays = Math.floorDiv(unixSeconds, 86400L)
    val secOfDay = Math.floorMod(unixSeconds, 86400L).toInt
    val (year, month, day) = Timestamp.civilFromDays(totalDays)
    val hour = secOfDay / 3600
    val minute = (secOfDay % 3600) / 60
    val second = secOfDay % 60
    val base = f"$year%04d-$month%02d-$day%02dT$hour%02d:$minute%02d:$second%02d"
    if nanoseconds == 0 then base + "Z"
    else
      val ticks = nanoseconds / 100 // 7-digit fractional part
      val rawFrac = f"$ticks%07d"
      var end = rawFrac.length
      while end > 0 && rawFrac.charAt(end - 1) == '0' do end -= 1
      s"$base.${rawFrac.substring(0, end)}Z"
  end toString
end Timestamp

object Timestamp:
  /** Minimum valid UTC Unix seconds (`0001-01-01T00:00:00Z`). */
  val MinUnixSeconds: Long = -62135596800L

  /** Maximum valid UTC Unix seconds (`9999-12-31T23:59:59Z`). */
  val MaxUnixSeconds: Long = 253402300799L

  given Ordering[Timestamp] = Ordering.by(ts => (ts.unixSeconds, ts.nanoseconds))

  /** Construct a validated `Timestamp` from UTC Unix seconds and 100-ns aligned nanoseconds. */
  def fromUnix(unixSeconds: Long, nanoseconds: Int = 0): Result[TimestampError, Timestamp] =
    if nanoseconds < 0 || nanoseconds > 999_999_900 || (nanoseconds % 100 != 0) then
      Result.fail(
        TimestampError(
          s"$unixSeconds.${nanoseconds}ns",
          TimestampRule.InvalidNanoseconds(nanoseconds)
        )
      )
    else if unixSeconds < MinUnixSeconds || unixSeconds > MaxUnixSeconds then
      Result.fail(TimestampError(s"$unixSeconds", TimestampRule.OutOfRange))
    else Result.succeed(Timestamp(unixSeconds, nanoseconds))

  /** Parse an RFC 3339 / ISO-8601 timestamp with `Z` or `±HH:MM` offset and at most 7 fractional
    * digits.
    */
  def parse(input: String): Result[TimestampError, Timestamp] =
    def fail[A](rule: TimestampRule): Result[TimestampError, A] =
      Result.fail(TimestampError(input, rule))

    if input.length < 20 then fail(TimestampRule.Syntax)
    else if input.charAt(4) != '-' || input.charAt(7) != '-' ||
      (input.charAt(10) != 'T' && input.charAt(10) != 't') ||
      input.charAt(13) != ':' || input.charAt(16) != ':'
    then fail(TimestampRule.Syntax)
    else
      val yearOpt = parseDigits(input, 0, 4)
      val monthOpt = parseDigits(input, 5, 2)
      val dayOpt = parseDigits(input, 8, 2)
      val hourOpt = parseDigits(input, 11, 2)
      val minuteOpt = parseDigits(input, 14, 2)
      val secondOpt = parseDigits(input, 17, 2)
      (yearOpt, monthOpt, dayOpt, hourOpt, minuteOpt, secondOpt) match
        case (Some(y), Some(mo), Some(d), Some(h), Some(mi), Some(s)) =>
          if y < 1 || y > 9999 then fail(TimestampRule.FieldOutOfRange(TimestampField.Year))
          else if mo < 1 || mo > 12 then fail(TimestampRule.FieldOutOfRange(TimestampField.Month))
          else if d < 1 || d > daysInMonth(y, mo) then
            fail(TimestampRule.FieldOutOfRange(TimestampField.Day))
          else if h < 0 || h > 23 then fail(TimestampRule.FieldOutOfRange(TimestampField.Hour))
          else if mi < 0 || mi > 59 then fail(TimestampRule.FieldOutOfRange(TimestampField.Minute))
          else if s < 0 || s > 59 then fail(TimestampRule.FieldOutOfRange(TimestampField.Second))
          else
            var pos = 19
            var nanos = 0
            if pos < input.length && input.charAt(pos) == '.' then
              pos += 1
              val fracStart = pos
              while pos < input.length && Identifiers.isAsciiDigit(input.charAt(pos)) do pos += 1
              val fracLen = pos - fracStart
              if fracLen == 0 then return fail(TimestampRule.Syntax)
              if fracLen > 7 then return fail(TimestampRule.TooPrecise)
              var scale = 100_000_000
              var k = fracStart
              while k < pos do
                nanos += (input.charAt(k) - '0') * scale
                scale /= 10
                k += 1

            val offsetResult: Result[TimestampError, Long] =
              if pos == input.length - 1 && (input.charAt(pos) == 'Z' || input.charAt(pos) == 'z')
              then Result.succeed(0L)
              else if pos + 6 == input.length &&
                (input.charAt(pos) == '+' || input.charAt(pos) == '-') &&
                input.charAt(pos + 3) == ':'
              then
                val sign = if input.charAt(pos) == '+' then 1L else -1L
                (parseDigits(input, pos + 1, 2), parseDigits(input, pos + 4, 2)) match
                  case (Some(oh), Some(om)) =>
                    if oh < 0 || oh > 23 then
                      fail(TimestampRule.FieldOutOfRange(TimestampField.OffsetHour))
                    else if om < 0 || om > 59 then
                      fail(TimestampRule.FieldOutOfRange(TimestampField.OffsetMinute))
                    else Result.succeed(sign * (oh * 3600L + om * 60L))
                  case _ => fail(TimestampRule.Syntax)
              else fail(TimestampRule.Syntax)

            offsetResult.flatMap { offsetSecs =>
              val days = daysFromCivil(y, mo, d)
              val utcSecs = days * 86400L + h * 3600L + mi * 60L + s - offsetSecs
              if utcSecs < MinUnixSeconds || utcSecs > MaxUnixSeconds then
                fail(TimestampRule.OutOfRange)
              else Result.succeed(Timestamp(utcSecs, nanos))
            }
        case _ => fail(TimestampRule.Syntax)
      end match
    end if
  end parse

  private def parseDigits(s: String, start: Int, count: Int): Option[Int] =
    var acc = 0
    var i = 0
    while i < count do
      val c = s.charAt(start + i)
      if !Identifiers.isAsciiDigit(c) then return None
      acc = acc * 10 + (c - '0')
      i += 1
    Some(acc)

  private def isLeapYear(y: Int): Boolean =
    (y % 4 == 0) && (y % 100 != 0 || y % 400 == 0)

  private def daysInMonth(y: Int, m: Int): Int = m match
    case 1 | 3 | 5 | 7 | 8 | 10 | 12 => 31
    case 4 | 6 | 9 | 11 => 30
    case 2 => if isLeapYear(y) then 29 else 28
    case _ => 0

  // Howard Hinnant's proleptic Gregorian calendar conversion (days since 1970-01-01).
  private def daysFromCivil(year: Int, month: Int, day: Int): Long =
    val y = (if month <= 2 then year - 1 else year).toLong
    val era = (if y >= 0 then y else y - 399) / 400
    val yoe = y - era * 400
    val m = month.toLong
    val doy = (153 * (m + (if m > 2 then -3 else 9)) + 2) / 5 + day.toLong - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    era * 146097 + doe - 719468

  private[signalr] def civilFromDays(z0: Long): (Int, Int, Int) =
    val z = z0 + 719468
    val era = (if z >= 0 then z else z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = (doy - (153 * mp + 2) / 5 + 1).toInt
    val m = (mp + (if mp < 10 then 3 else -9)).toInt
    val finalYear = (y + (if m <= 2 then 1 else 0)).toInt
    (finalYear, m, d)
end Timestamp
