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
