package moonrockz.lander.logging

import kyo.Instant

/** Pure integer UTC ISO-8601 millisecond formatter avoiding `DateTimeFormatter` and `Locale`. */
private[logging] object UtcFormat:
  private val Hex = "0123456789abcdef"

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

  private[logging] def appendHex4(sb: java.lang.StringBuilder, codeUnit: Int): Unit =
    val _ = sb
      .append("\\u")
      .append(Hex.charAt((codeUnit >>> 12) & 0xf))
      .append(Hex.charAt((codeUnit >>> 8) & 0xf))
      .append(Hex.charAt((codeUnit >>> 4) & 0xf))
      .append(Hex.charAt(codeUnit & 0xf))
end UtcFormat

/** Pure RFC 8259 JSON string escaping and finite number formatting for primitive log values. */
private[logging] object JsonString:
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
        case ch if ch < 0x20 => UtcFormat.appendHex4(sb, ch.toInt)
        case ch if Character.isHighSurrogate(ch) =>
          if i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1)) then
            val _ = sb.append(ch).append(text.charAt(i + 1))
            i += 1
          else UtcFormat.appendHex4(sb, ch.toInt)
        case ch if Character.isLowSurrogate(ch) => UtcFormat.appendHex4(sb, ch.toInt)
        case ch => val _ = sb.append(ch)
      end match
      i += 1
    end while
    val _ = sb.append('"')
    sb.toString
  end quote

  def formatDouble(value: Double): String =
    // Avoid `value == -0.0` so JS bundlers never emit `equals-negative-zero` warnings.
    if value == 0.0 then if (1.0 / value) < 0.0 then "-0.0" else "0.0"
    else value.toString
end JsonString
