package moonrockz.lander.logging

import kyo.Instant

/** Pure integer UTC ISO-8601 millisecond formatter avoiding `DateTimeFormatter` and `Locale`. */
private[logging] object UtcFormat:
  def format(instant: Instant): String =
    val ji = instant.toJava
    formatEpochSecond(ji.getEpochSecond, ji.getNano / 1_000_000)

  def formatEpochSecond(epochSec: Long, milliOfSec: Int): String =
    val epochDay = Math.floorDiv(epochSec, 86400L)
    val secOfDay = Math.floorMod(epochSec, 86400L).toInt
    // Howard Hinnant's civil-from-days algorithm (proleptic Gregorian calendar).
    val z = epochDay + 719468L
    val era = Math.floorDiv(z, 146097L)
    val doe = (z - era * 146097L).toInt
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe.toLong + era * 400L
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val day = doy - (153 * mp + 2) / 5 + 1
    val month = if mp < 10 then mp + 3 else mp - 9
    val year = if month <= 2 then y + 1L else y

    val hour = secOfDay / 3600
    val rem = secOfDay % 3600
    val minute = rem / 60
    val second = rem % 60

    val sb = new java.lang.StringBuilder(24)
    appendYear(sb, year)
    val _ = sb.append('-')
    append2(sb, month)
    val _ = sb.append('-')
    append2(sb, day)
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
