package moonrockz.lander.logging

import java.time.Instant as JInstant
import kyo.Instant
import kyo.test.*
import kyo.test.prop.*

class TextEncodingTest extends Test[Any]:
  private def javaTruncated(ji: JInstant): String =
    val raw = ji.toString.stripSuffix("Z")
    val dot = raw.indexOf('.')
    if dot < 0 then raw + ".000Z" else raw.take(dot + 4) + "Z"

  "UtcFormat matches java.time.Instant.toString truncation across leap, negative, and extreme years" in {
    val samples = Vector(
      "1970-01-01T00:00:00.000Z",
      "1969-12-31T23:59:59.999Z",
      "1969-12-31T23:59:59.000Z",
      "1900-01-01T00:00:00.000Z",
      "1900-02-28T23:59:59.999Z",
      "2000-02-29T00:00:00.123Z",
      "2024-02-29T00:00:00.045Z",
      "2100-03-01T00:00:00.007Z",
      "9999-12-31T23:59:59.999Z",
      "+10000-01-01T00:00:00.000Z",
      "0000-01-01T00:00:00.000Z",
      "-0001-12-31T23:59:59.999Z",
      "-10000-01-01T00:00:00.000Z"
    )
    samples.foreach { expected =>
      val ji = JInstant.parse(expected)
      val formatted = UtcFormat.formatEpochSecond(ji.getEpochSecond, ji.getNano / 1_000_000)
      assert(formatted == expected)
      assert(formatted == javaTruncated(ji))
    }
  }

  "UtcFormat.format matches kyo.Instant boundaries including pre-1970 sub-millisecond instants" in {
    val instants = Vector(
      Instant.Epoch,
      Instant.fromJava(JInstant.ofEpochSecond(0L, 1L)),
      Instant.fromJava(JInstant.ofEpochSecond(0L, -1L)),
      Instant.fromJava(JInstant.ofEpochSecond(0L, -500_000L)),
      Instant.fromJava(JInstant.ofEpochSecond(0L, -1_000_000L)),
      Instant.fromJava(JInstant.ofEpochSecond(0L, -1_000_001L)),
      Instant.Min,
      Instant.Max
    )
    instants.foreach { inst =>
      assert(UtcFormat.format(inst) == javaTruncated(inst.toJava))
    }
  }

  "R339 UtcFormat gives the UTC day of a time and the date digits of a day (Scala only)" in {
    def at(millis: Long): Instant = Instant.fromJava(JInstant.ofEpochMilli(millis))
    assert(UtcFormat.epochDay(Instant.Epoch) == 0L)
    assert(UtcFormat.epochDay(at(86399999L)) == 0L)
    assert(UtcFormat.epochDay(at(86400000L)) == 1L)
    assert(UtcFormat.epochDay(at(-1L)) == -1L)
    assert(UtcFormat.epochDay(at(-86400000L)) == -1L)
    assert(UtcFormat.epochDay(at(-86400001L)) == -2L)
    assert(UtcFormat.epochDay(at(1793059200000L)) == 20753L)
    assert(UtcFormat.epochDay(at(253402300799999L)) == 2932896L)
    val days = Vector(
      0L -> "19700101",
      58L -> "19700228",
      59L -> "19700301",
      11016L -> "20000229",
      19782L -> "20240229",
      20753L -> "20261027",
      47540L -> "21000228",
      47541L -> "21000301",
      2932896L -> "99991231",
      -1L -> "19691231"
    )
    days.foreach { (day, digits) =>
      assert(UtcFormat.compactDate(day) == digits, digits)
      val (year, month, date) =
        (digits.take(4).toLong, digits.slice(4, 6).toInt, digits.drop(6).toInt)
      assert(UtcFormat.daysFromCivil(year, month, date) == day, digits)
      assert(date <= UtcFormat.daysInMonth(year, month), digits)
    }
    val lengths = Vector(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    assert((1 to 12).map(UtcFormat.daysInMonth(2026L, _)) == lengths)
    assert(UtcFormat.daysInMonth(2024L, 2) == 29 && UtcFormat.daysInMonth(2000L, 2) == 29)
    assert(UtcFormat.daysInMonth(2023L, 2) == 28 && UtcFormat.daysInMonth(2100L, 2) == 28)
  }

  "JsonString escapes controls and unpaired UTF-16 surrogates while preserving valid surrogate pairs" in {
    val pair = "\uD83D\uDE80"
    assert(JsonString.quote(pair) == s"\"$pair\"")
    val loneHigh = "\uD83D"
    val loneLow = "\uDE80"
    assert(JsonString.quote(loneHigh) == "\"\\ud83d\"")
    assert(JsonString.quote(loneLow) == "\"\\ude80\"")
    val controls = "\u0000\u0007\b\f\n\r\t\"\\"
    val quoted = JsonString.quote(controls)
    assert(!quoted.contains('\u0000') && !quoted.contains('\n') && !quoted.contains('\r'))
    assert(ujson.read(quoted).str == controls)
  }

  "direct primitive LogEncoders handle null String, numbers, booleans, finite/non-finite Doubles and redacted" in {
    assert(LogEncoder[String].encode(null) == LogValue.empty)
    assert(LogEncoder[String].encode("a\"b\nc").json == "\"a\\\"b\\nc\"")
    assert(LogEncoder[String].encode("a\"b\nc").text == "a\"b\nc")
    assert(LogEncoder[Int].encode(-42).json == "-42")
    assert(LogEncoder[Long].encode(9007199254740993L).json == "9007199254740993")
    assert(LogEncoder[Boolean].encode(true).json == "true")
    assert(LogEncoder[Boolean].encode(false).json == "false")
    assert(LogEncoder[Double].encode(0.0).json == "0.0")
    assert(LogEncoder[Double].encode(-0.0).json == "-0.0")
    assert(LogEncoder[Double].encode(1.5).json == "1.5")
    assert(LogEncoder[Double].encode(Double.NaN) == LogValue.empty)
    assert(LogEncoder[Double].encode(Double.PositiveInfinity) == LogValue.empty)
    assert(LogEncoder[Double].encode(Double.NegativeInfinity) == LogValue.empty)
    assert(LogEncoder.redacted[String].encode("secret").json == "\"[redacted]\"")
    assert(LogEncoder.redacted[String].encode("secret").text == "[redacted]")
  }

  "R350 R351 the UTF-8 bytes of a text have the byte count of the plan, and half of a surrogate pair is U+FFFD (Scala only)" in {
    def bytes(text: String): Vector[Int] = Utf8.encode(text).toVector.map(_ & 0xff)
    // One, two, three and four bytes for a character.
    assert(
      bytes("a\u00e9\u754c\ud83d\ude00\n") == Vector(0x61, 0xc3, 0xa9, 0xe7, 0x95, 0x8c, 0xf0, 0x9f,
        0x98, 0x80, 0x0a)
    )
    // The first half alone, the second half alone, and the two halves in the wrong order.
    assert(bytes("a\ud800b") == Vector(0x61, 0xef, 0xbf, 0xbd, 0x62))
    assert(bytes("\ude00") == Vector(0xef, 0xbf, 0xbd))
    assert(bytes("\ude00\ud83d") == Vector(0xef, 0xbf, 0xbd, 0xef, 0xbf, 0xbd))
    assert(bytes("").isEmpty)
    Vector(
      "",
      "plain",
      "a\u00e9\u754c\ud83d\ude00\n",
      "a\ud800b",
      "\ude00\ud83d",
      "\u0000\u007f\u0080\u07ff\u0800\uffff"
    )
      .foreach { text =>
        assert(Utf8.encode(text).length.toLong == ByteCount.ofText(text).value, text)
      }
    // A text with no half of a pair has the bytes of the platform encoder.
    val whole = "\u0000\u007f\u0080\u07ff\u0800\uffff\ud83d\ude00"
    assert(Utf8.encode(whole).toVector == whole.getBytes("UTF-8").toVector)
  }
end TextEncodingTest

class TextEncodingLaws extends PropertyTest[Any]:
  private def javaTruncated(ji: JInstant): String =
    val raw = ji.toString.stripSuffix("Z")
    val dot = raw.indexOf('.')
    if dot < 0 then raw + ".000Z" else raw.take(dot + 4) + "Z"

  "UtcFormat.formatEpochSecond matches java.time.Instant across random seconds and milliseconds" -
    forAll(Gen.long, Gen.oneOf((0 to 999)*)) { (rawSec, ms) =>
      // Clamp within java.time.Instant's supported ±1_000_000_000 year range.
      val maxSec = 31556889864403199L
      val minSec = -31557014167219200L
      val sec = Math.floorMod(rawSec, maxSec - minSec) + minSec
      val expected = javaTruncated(JInstant.ofEpochSecond(sec, ms.toLong * 1_000_000L))
      assert(UtcFormat.formatEpochSecond(sec, ms) == expected)
    }

  "R339 the date digits of a day are the date of java.time.Instant, and they give the day back" -
    forAll(Gen.long, Gen.oneOf((0 to 86399)*)) { (raw, second) =>
      // A day from 1970-01-01 to 9999-12-31, the range of a dated file name.
      val day = Math.floorMod(raw, 2932897L)
      val instant = JInstant.ofEpochSecond(day * 86400L + second)
      val digits = instant.toString.take(10).replace("-", "")
      assert(UtcFormat.epochDay(Instant.fromJava(instant)) == day)
      assert(UtcFormat.compactDate(day) == digits)
      val (year, month, date) =
        (digits.take(4).toLong, digits.slice(4, 6).toInt, digits.drop(6).toInt)
      assert(UtcFormat.daysFromCivil(year, month, date) == day)
      assert(date >= 1 && date <= UtcFormat.daysInMonth(year, month))
    }

  "JsonString.quote produces valid single-line NUL-free JSON strings that round-trip" -
    forAll(Gen.string) { s =>
      val q = JsonString.quote(s)
      assert(q.startsWith("\"") && q.endsWith("\""))
      assert(!q.contains('\u0000') && !q.contains('\n') && !q.contains('\r'))
      // For strings without unpaired surrogates, ujson.read round-trips identically.
      val hasLoneSurrogate = (0 until s.length).exists { i =>
        val c = s.charAt(i)
        (Character.isHighSurrogate(c) && (i + 1 >= s.length || !Character.isLowSurrogate(
          s.charAt(i + 1)
        ))) ||
        (Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s.charAt(i - 1))))
      }
      if !hasLoneSurrogate then assert(ujson.read(q).str == s)
    }
end TextEncodingLaws
