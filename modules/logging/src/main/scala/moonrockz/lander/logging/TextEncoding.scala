package moonrockz.lander.logging

import kyo.Instant
import scala.annotation.tailrec

/** Pure integer UTC ISO-8601 millisecond formatter avoiding `DateTimeFormatter` and `Locale`. */
private[logging] object UtcFormat:
  def format(instant: Instant): String =
    val ji = instant.toJava
    formatEpochSecond(ji.getEpochSecond, ji.getNano / 1_000_000)

  /** A date of the proleptic Gregorian calendar: a year, a month from 1 to 12 and a day from 1. */
  final private case class Civil(year: Long, month: Int, day: Int)

  /** The date of the day `epochDay` days after 1970-01-01. This is the civil-from-days algorithm of
    * Howard Hinnant.
    */
  private def civil(epochDay: Long): Civil =
    val z = epochDay + 719468L
    val era = Math.floorDiv(z, 146097L)
    val doe = (z - era * 146097L).toInt
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe.toLong + era * 400L
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val day = doy - (153 * mp + 2) / 5 + 1
    val month = if mp < 10 then mp + 3 else mp - 9
    Civil(if month <= 2 then y + 1L else y, month, day)

  /** The whole UTC days from 1970-01-01 to the day of `instant`. The number is negative for a time
    * before 1970-01-01.
    */
  def epochDay(instant: Instant): Long = Math.floorDiv(instant.toJava.getEpochSecond, 86400L)

  /** The UTC date of the day `epochDay` days after 1970-01-01, as digits with no separator, for
    * example `20261027`. The text has eight digits for each day from 0000-01-01 to 9999-12-31.
    */
  def compactDate(epochDay: Long): String =
    val date = civil(epochDay)
    val sb = new java.lang.StringBuilder(8)
    appendYear(sb, date.year)
    append2(sb, date.month)
    append2(sb, date.day)
    sb.toString

  /** The number of days in `month` (1 to 12) of `year`. */
  def daysInMonth(year: Long, month: Int): Int = month match
    case 2 => if (year % 4L == 0L && year % 100L != 0L) || year % 400L == 0L then 29 else 28
    case 4 | 6 | 9 | 11 => 30
    case _ => 31

  /** The days from 1970-01-01 to a valid date. This is the days-from-civil algorithm of Howard
    * Hinnant, the inverse of the date that `compactDate` writes.
    */
  def daysFromCivil(year: Long, month: Int, day: Int): Long =
    val y = if month <= 2 then year - 1L else year
    val era = Math.floorDiv(y, 400L)
    val yoe = y - era * 400L
    val mp = if month > 2 then month - 3 else month + 9
    val doy = (153 * mp + 2) / 5 + day - 1
    val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
    era * 146097L + doe - 719468L

  def formatEpochSecond(epochSec: Long, milliOfSec: Int): String =
    val date = civil(Math.floorDiv(epochSec, 86400L))
    val secOfDay = Math.floorMod(epochSec, 86400L).toInt

    val hour = secOfDay / 3600
    val rem = secOfDay % 3600
    val minute = rem / 60
    val second = rem % 60

    val sb = new java.lang.StringBuilder(24)
    appendYear(sb, date.year)
    val _ = sb.append('-')
    append2(sb, date.month)
    val _ = sb.append('-')
    append2(sb, date.day)
    val _ = sb.append('T')
    append2(sb, hour)
    val _ = sb.append(':')
    append2(sb, minute)
    val _ = sb.append(':')
    append2(sb, second)
    val _ = sb.append('.')
    append3(sb, milliOfSec)
    val _ = sb.append('Z')
    sb.toString
  end formatEpochSecond

  private def appendYear(sb: java.lang.StringBuilder, year: Long): Unit =
    if year < 0 then
      val _ = sb.append('-')
      val absYear = -year
      if absYear < 10000L then append4(sb, absYear.toInt)
      else
        val _ = sb.append(absYear)
    else if year > 9999L then
      val _ = sb.append('+').append(year)
    else append4(sb, year.toInt)

  private def append2(sb: java.lang.StringBuilder, value: Int): Unit =
    val _ = sb.append(('0' + value / 10).toChar).append(('0' + value % 10).toChar)

  private def append3(sb: java.lang.StringBuilder, value: Int): Unit =
    val _ = sb
      .append(('0' + value / 100).toChar)
      .append(('0' + (value / 10) % 10).toChar)
      .append(('0' + value % 10).toChar)

  private def append4(sb: java.lang.StringBuilder, value: Int): Unit =
    val _ = sb
      .append(('0' + value / 1000).toChar)
      .append(('0' + (value / 100) % 10).toChar)
      .append(('0' + (value / 10) % 10).toChar)
      .append(('0' + value % 10).toChar)
end UtcFormat

/** Pure RFC 8259 JSON string escaping and finite number formatting for primitive log values. */
private[logging] object JsonString:
  private val Hex = "0123456789abcdef"

  private def appendHex4(sb: java.lang.StringBuilder, codeUnit: Int): Unit =
    val _ = sb
      .append("\\u")
      .append(Hex.charAt((codeUnit >>> 12) & 0xf))
      .append(Hex.charAt((codeUnit >>> 8) & 0xf))
      .append(Hex.charAt((codeUnit >>> 4) & 0xf))
      .append(Hex.charAt(codeUnit & 0xf))

  def quote(text: String): String =
    val len = text.length
    val sb = new java.lang.StringBuilder(len + 2)
    val _ = sb.append('"')
    var i = 0
    while i < len do
      val c = text.charAt(i)
      c match
        case '"' => val _ = sb.append("\\\"")
        case '\\' => val _ = sb.append("\\\\")
        case '\b' => val _ = sb.append("\\b")
        case '\f' => val _ = sb.append("\\f")
        case '\n' => val _ = sb.append("\\n")
        case '\r' => val _ = sb.append("\\r")
        case '\t' => val _ = sb.append("\\t")
        case ch if ch < 0x20 => appendHex4(sb, ch.toInt)
        case ch if Character.isHighSurrogate(ch) =>
          if i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1)) then
            val _ = sb.append(ch).append(text.charAt(i + 1))
            i += 1
          else appendHex4(sb, ch.toInt)
        case ch if Character.isLowSurrogate(ch) => appendHex4(sb, ch.toInt)
        case ch => val _ = sb.append(ch)
      end match
      i += 1
    end while
    val _ = sb.append('"')
    sb.toString
  end quote

  /** The text of a number in one layout on JVM, Scala.js and Scala Native.
    *
    * The digits are those of `Double.toString` on the target. The layout is the JVM layout: a
    * decimal point with a digit on each side, and an exponent after `E` for a magnitude below 0.001
    * or from 10 000 000 up. Scala.js alone prints `3` for 3.0 and `1e+21` for 1.0E21.
    *
    * The text reads back as the same number on each target. The targets can pick different digits
    * for a number below the smallest normal `Double` (about 2.2E-308): the smallest positive number
    * is `4.9E-324` on the JVM and `5.0E-324` on Scala.js. A number that is not finite keeps the
    * text of `Double.toString`.
    */
  def formatDouble(value: Double): String =
    if !value.isFinite then value.toString
    // Avoid `value == -0.0` so JS bundlers never emit `equals-negative-zero` warnings.
    else if value == 0.0 then if (1.0 / value) < 0.0 then "-0.0" else "0.0"
    else
      val raw = value.toString
      val negative = raw.charAt(0) == '-'
      val body = if negative then raw.substring(1) else raw
      val mark = body.indexWhere(c => c == 'e' || c == 'E')
      val mantissa = if mark < 0 then body else body.substring(0, mark)
      val exponent = if mark < 0 then 0 else body.substring(mark + 1).toInt
      val point = mantissa.indexOf('.')
      val whole = if point < 0 then mantissa else mantissa.substring(0, point)
      val all = if point < 0 then mantissa else whole + mantissa.substring(point + 1)
      // A finite number that is not zero has a digit that is not zero.
      val lead = all.indexWhere(_ != '0')
      val last = all.lastIndexWhere(_ != '0')
      val digits = all.substring(lead, last + 1)
      // The power of ten of the first digit.
      val power = exponent + whole.length - 1 - lead
      val text =
        if power >= 7 || power < -3 then
          val rest = if digits.length > 1 then digits.substring(1) else "0"
          s"${digits.charAt(0)}.${rest}E$power"
        else if power < 0 then "0." + "0" * (-power - 1) + digits
        else
          val rest = if digits.length > power + 1 then digits.substring(power + 1) else "0"
          digits.take(power + 1).padTo(power + 1, '0') + "." + rest
      if negative then "-" + text else text
    end if
  end formatDouble
end JsonString

/** One line of text for a terminal or a readable file. It has no line feed and no control character
  * but TAB: each other one has the visible form `\xNN`, for example `\x1b` for ESC. Only the
  * functions here make one, so no text comes to a terminal without them.
  */
private[logging] opaque type VisibleLine = String

private[logging] object VisibleLine:
  /** All of `text` on one line, with `\x0a` for each line feed. */
  def of(text: String): VisibleLine = escape(text, c => c.isControl && c != '\t')

  /** The lines of `text`, at least one. */
  def split(text: String): Vector[VisibleLine] =
    escape(text, c => c.isControl && c != '\t' && c != '\n').split("\n", -1).toVector

  extension (line: VisibleLine) def text: String = line

  private def escape(text: String, hidden: Char => Boolean): String =
    if text.exists(hidden) then text.flatMap(c => if hidden(c) then visible(c) else c.toString)
    else text

  private def visible(c: Char): String =
    "\\x" + Character.forDigit(c / 16, 16) + Character.forDigit(c % 16, 16)
end VisibleLine

/** The UTF-8 bytes of a text, the same on JVM, Scala.js and Scala Native. */
private[logging] object Utf8:
  /** The UTF-8 bytes of `text`. Half of a surrogate pair is written as U+FFFD, which has three
    * bytes, so the array has the number of bytes that `ByteCount.ofText` counts. An encoder of the
    * platform library writes one byte for it on some targets.
    */
  def encode(text: String): Array[Byte] =
    val bytes = new Array[Byte](ByteCount.ofText(text).value.toInt)
    @tailrec def fill(index: Int, at: Int): Unit =
      if index < text.length then
        val read = text.codePointAt(index)
        val codePoint = if read >= 0xd800 && read <= 0xdfff then 0xfffd else read
        val next = index + Character.charCount(read)
        if codePoint < 0x80 then
          bytes(at) = codePoint.toByte
          fill(next, at + 1)
        else if codePoint < 0x800 then
          bytes(at) = (0xc0 | (codePoint >> 6)).toByte
          bytes(at + 1) = (0x80 | (codePoint & 0x3f)).toByte
          fill(next, at + 2)
        else if codePoint < 0x10000 then
          bytes(at) = (0xe0 | (codePoint >> 12)).toByte
          bytes(at + 1) = (0x80 | ((codePoint >> 6) & 0x3f)).toByte
          bytes(at + 2) = (0x80 | (codePoint & 0x3f)).toByte
          fill(next, at + 3)
        else
          bytes(at) = (0xf0 | (codePoint >> 18)).toByte
          bytes(at + 1) = (0x80 | ((codePoint >> 12) & 0x3f)).toByte
          bytes(at + 2) = (0x80 | ((codePoint >> 6) & 0x3f)).toByte
          bytes(at + 3) = (0x80 | (codePoint & 0x3f)).toByte
          fill(next, at + 4)
        end if
    fill(0, 0)
    bytes
  end encode
end Utf8
