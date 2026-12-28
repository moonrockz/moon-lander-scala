package moonrockz.lander.core

import kyo.Duration
import kyo.Render
import kyo.Result
import kyo.test.*
import moonrockz.lander.core.TimeLimitRule.*

/** Parity evidence for the pinned `time-limits` specification of `moonrockz/moon-lander` at
  * `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.
  *
  * Each group is one local requirement (R300 to R304) and each leaf has the name of the upstream
  * scenario it asserts. A leaf marked "pinned test" asserts rows of `pkgs/core/time_limit_test.mbt`
  * that no upstream scenario names. The values are the upstream fixture values.
  */
class TimeLimitParityTest extends Test[Any]:
  private type Parsed = Result[TimeLimitError, Int]

  private def parsed(text: String): Parsed = TimeLimit.parse(text).map(_.millis)

  private def millisOf(texts: String*): Vector[Parsed] = texts.toVector.map(parsed)

  private def ok(values: Int*): Vector[Parsed] = values.toVector.map(Result.succeed(_))

  /** The inputs that do not fail with `rule` and with their own text as the input of the error. */
  private def notRejected(rule: TimeLimitRule)(texts: String*): Vector[(String, Parsed)] =
    texts.toVector
      .map(text => text -> parsed(text))
      .filter((text, got) => got != Result.fail(TimeLimitError(text, rule)))

  /** The inputs that do not fail with `UnknownUnit` holding the given unit text. */
  private def notUnknown(cases: (String, String)*): Vector[(String, Parsed)] =
    cases.toVector.flatMap { (text, unit) =>
      val got = parsed(text)
      if got == Result.fail(TimeLimitError(text, UnknownUnit(unit))) then None
      else Some(text -> got)
    }

  private def messageOf(text: String): String =
    TimeLimit.parse(text) match
      case Result.Failure(error) => error.message
      case _ => "ok"

  private val unitHelp =
    "use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s)"

  "R300 Time limit range" - {
    "Smallest limit" in
      assert(TimeLimit.ofMillis(1).map(_.millis) == Result.succeed(1))

    "Zero" in {
      assert(TimeLimit.ofMillis(0) == Result.fail(TimeLimitError("0ms", NotPositive)))
      assert(TimeLimit.ofSeconds(0) == Result.fail(TimeLimitError("0s", NotPositive)))
    }

    "Negative" in
      assert(TimeLimit.ofMillis(-1) == Result.fail(TimeLimitError("-1ms", NotPositive)))

    "Largest limit" in
      assert(TimeLimit.ofMillis(2147483647L).map(_.millis) == Result.succeed(2147483647))

    "Above the largest limit" in {
      assert(TimeLimit.ofSeconds(2147483).map(_.millis) == Result.succeed(2147483000))
      assert(TimeLimit.ofSeconds(2147484) == Result.fail(TimeLimitError("2147484s", AboveLargest)))
      assert(TimeLimit.ofSeconds(2147483647L).mapFailure(_.rule) == Result.fail(AboveLargest))
    }

    "a count wider than Int32 is checked before it is narrowed (Scala only)" in {
      assert(
        TimeLimit.ofMillis(2147483648L) == Result.fail(TimeLimitError("2147483648ms", AboveLargest))
      )
      assert(
        TimeLimit.ofSeconds(Long.MaxValue) ==
          Result.fail(TimeLimitError("9223372036854775807s", AboveLargest))
      )
      assert(
        TimeLimit.ofMillis(Long.MinValue) ==
          Result.fail(TimeLimitError("-9223372036854775808ms", NotPositive))
      )
    }
  }

  "R301 Time limit constructors" - {
    "From seconds" in
      assert(TimeLimit.ofSeconds(30).map(_.millis) == Result.succeed(30000))

    "Equal values" in {
      val made = TimeLimit.ofMillis(1500)
      val parsedLimit = TimeLimit.parse("1.5s")
      val two = TimeLimit.ofSeconds(2)
      val one = TimeLimit.ofMillis(1)
      assert(made == parsedLimit)
      assert(made.flatMap(a => two.map(b => a < b)) == Result.succeed(true))
      assert(parsedLimit.flatMap(a => two.map(b => a < b)) == Result.succeed(true))
      assert(one.flatMap(a => parsedLimit.map(b => a < b)) == Result.succeed(true))
    }

    "the four comparisons agree with the millisecond counts (Scala only)" in {
      val pairs =
        for
          a <- Vector(1L, 1500L, 2000L, 2147483647L)
          b <- Vector(1L, 1500L, 2000L, 2147483647L)
        yield (a, b)
      val observed = pairs.map { (a, b) =>
        TimeLimit.ofMillis(a).flatMap { x =>
          TimeLimit.ofMillis(b).map { y =>
            (x < y, x <= y, x > y, x >= y, summon[Ordering[TimeLimit]].compare(x, y).sign)
          }
        }
      }
      val expected =
        pairs.map((a, b) => Result.succeed((a < b, a <= b, a > b, a >= b, a.compare(b).sign)))
      assert(observed == expected)
    }

    "Kyo duration (Scala only)" in {
      val limit = TimeLimit.ofSeconds(45)
      assert(limit.map(_.toKyoDuration) == Result.succeed(Duration.fromNanos(45_000_000_000L)))
      assert(limit.flatMap(l => TimeLimit.fromKyo(l.toKyoDuration)) == limit)
      assert(
        TimeLimit.fromKyo(Duration.fromNanos(1_500_000L)) ==
          Result.fail(TimeLimitError("1500000ns", NotWholeMilliseconds))
      )
      assert(
        TimeLimit.fromKyo(Duration.fromNanos(0L)) == Result.fail(TimeLimitError("0ns", NotPositive))
      )
    }
  }

  "R302 Time limit text form" - {
    "Short units" in
      assert(millisOf("9ms", "9 ms", "10s", "5m", "2h") == ok(9, 9, 10000, 300000, 7200000))

    "Long units" in
      assert(
        millisOf(
          "1 millisecond",
          "2 milliseconds",
          "10 seconds",
          "1 second",
          "2 minutes",
          "1 minute",
          "1 hour",
          "3 hours"
        ) == ok(1, 2, 10000, 1000, 120000, 60000, 3600000, 10800000)
      )

    "Compound value" in
      assert(
        millisOf("2m30s", "1h 15m", "1h 2m 3s 4ms", "1m30s") == ok(150000, 4500000, 3723004, 90000)
      )

    "Decimal number" in
      assert(millisOf("1.5s", "0.25 hours", "1.001s", "010s") == ok(1500, 900000, 1001, 10000))
  }

  "R303 Time limit text errors" - {
    "Number without a unit" in
      assert(notRejected(MissingUnit)("5000", "10 5s", "1m 30") == Vector.empty)

    "Unknown unit" in
      assert(
        notUnknown(
          "30d" -> "d",
          "10 secs" -> "secs",
          "10 Seconds" -> "Seconds",
          "1MS" -> "MS",
          "10µs" -> "µs",
          "10 séconds" -> "séconds",
          "10%" -> "%",
          "1m,30s" -> "m,"
        ) == Vector.empty
      )

    "Less than one millisecond" in {
      assert(parsed("1ms") == Result.succeed(1))
      assert(notRejected(NotWholeMilliseconds)("0.5ms") == Vector.empty)
    }

    "Each part is checked" in
      assert(
        notRejected(NotWholeMilliseconds)("1.0005s 0.5ms", "1" + "0" * 20 + "h 0.5ms") ==
          Vector.empty
      )

    "Long digit runs" in {
      val zeros = "0" * 5000
      assert(
        millisOf(s"1.${zeros}s", s"${zeros}1500ms", s"${zeros}1.5${zeros}s") == ok(1000, 1500, 1500)
      )
    }

    "the parse time is linear in the text (pinned test)" in {
      val zeros = "0" * 200000
      assert(parsed(s"1.${zeros}ms") == Result.succeed(1))
      assert(parsed(s"1${zeros}ms").mapFailure(_.rule) == Result.fail(AboveLargest))
    }

    "Fraction of a millisecond in seconds" in {
      assert(millisOf("1.001s", "1.0010000000000000000000s") == ok(1001, 1001))
      assert(notRejected(NotWholeMilliseconds)("1.0005s") == Vector.empty)
    }

    "fractions next to the 7-digit limit (pinned test)" in {
      assert(millisOf("0.0000125h", "0.00001250h") == ok(45, 45))
      assert(
        notRejected(NotWholeMilliseconds)("0.0000001h", "0.00000001h", "0.00000125h") ==
          Vector.empty
      )
    }

    "Zero total" in
      assert(notRejected(NotPositive)("0s", "0ms", "0.0h", "0h 0m") == Vector.empty)

    "Sign" in
      assert(
        notRejected(NotANumber)("-1s", "+1s", ".5s", "5.s", "s", "1m ,30s", "1.5.5s") ==
          Vector.empty
      )

    "Above the largest limit" in {
      assert(millisOf("596h", "596h31m23s647ms") == ok(2145600000, 2147483647))
      assert(
        notRejected(AboveLargest)("597h", "596h31m23s648ms", "99999999999999999999999h") ==
          Vector.empty
      )
    }

    "whole numbers next to the 10-digit limit (pinned test)" in {
      assert(notRejected(AboveLargest)("9999999999ms", "10000000000ms") == Vector.empty)
      assert(parsed("0000000002147483647ms") == Result.succeed(2147483647))
    }

    "Parts out of order" in
      assert(notRejected(UnitsOutOfOrder)("30s 1m", "1ms 1s", "1m 30s 1m") == Vector.empty)

    "Repeated unit" in
      assert(notRejected(RepeatedUnit)("1m 1m", "1 second 2s") == Vector.empty)

    "Empty or extra space" in {
      assert(notRejected(Empty)("") == Vector.empty)
      assert(
        notRejected(UnexpectedSpace)(" 10s", "10s ", "10  s", "1m  30s", " ", "10s\n", "10\ts") ==
          Vector.empty
      )
    }

    "Whitespace that is not a space (pinned test)" in
      assert(
        notRejected(UnexpectedSpace)("10s\n", "\t10s", "10\ts", "10\u00A0s", "1m\r\n30s") ==
          Vector.empty
      )

    "every White_Space character except the space is unexpected" in {
      val whiteSpace =
        ('\u0009' to '\u000D') ++ Seq('\u0085', '\u00A0', '\u1680') ++ ('\u2000' to '\u200A') ++
          Seq('\u2028', '\u2029', '\u202F', '\u205F', '\u3000')
      val texts = whiteSpace.flatMap(c => Seq(s"10${c}s", s"${c}10s", s"10s$c", s"1m${c}30s"))
      assert(whiteSpace.size == 24)
      assert(notRejected(UnexpectedSpace)(texts*) == Vector.empty)
    }

    "no other character is treated as whitespace" in {
      val whiteSpace: Set[Char] =
        (('\u0009' to '\u000D') ++ Seq(' ', '\u0085', '\u00A0', '\u1680') ++
          ('\u2000' to '\u200A') ++ Seq('\u2028', '\u2029', '\u202F', '\u205F', '\u3000')).toSet
      val unexpected = (Char.MinValue to Char.MaxValue).filter { c =>
        val text = s"10${c}0s"
        TimeLimit.parse(text) == Result.fail(TimeLimitError(text, UnexpectedSpace))
      }
      assert(unexpected.map(_.toInt).toSet == (whiteSpace - ' ').map(_.toInt))
    }

    "a control character that is not White_Space is part of the unit" in {
      assert(
        notUnknown(
          "10\u001Cs" -> "\u001Cs",
          "10\u001Fs" -> "\u001Fs",
          "10\u200Bs" -> "\u200Bs",
          "10\uFEFFs" -> "\uFEFFs"
        ) == Vector.empty
      )
      assert(notRejected(NotANumber)("\u001C10s") == Vector.empty)
    }

    "Shape before order (pinned test)" in
      assert(notUnknown("30s 1x" -> "x") == Vector.empty)

    "Order before value (pinned test)" in
      assert(notRejected(UnitsOutOfOrder)("0.5ms 1s") == Vector.empty)

    "Message names the input and the rule (pinned test)" in
      assert(
        Vector("", "30d", "0s").map(messageOf) == Vector(
          "Invalid time limit \"\": the text is empty",
          s"Invalid time limit \"30d\": the unit \"d\" is not known; $unitHelp",
          "Invalid time limit \"0s\": the value must be greater than zero"
        )
      )

    "Message for each rule (pinned source)" in {
      val reasons = Vector[(TimeLimitRule, String)](
        Empty -> "the text is empty",
        UnexpectedSpace ->
          "use at most one space, and only between a number and its unit or between parts",
        NotANumber -> "each part must start with a number such as 10 or 1.5",
        MissingUnit -> "each number needs a unit, such as ms, s, m or h",
        UnknownUnit("d") -> s"the unit \"d\" is not known; $unitHelp",
        UnitsOutOfOrder -> "the parts must go from the largest unit to the smallest",
        RepeatedUnit -> "each unit can occur only one time",
        NotWholeMilliseconds -> "each part must be a whole number of milliseconds",
        NotPositive -> "the value must be greater than zero",
        AboveLargest ->
          "the value must not be more than 2147483647 milliseconds (596h31m23s647ms)"
      )
      assert(
        reasons.map((rule, _) => TimeLimitError("x", rule).message) ==
          reasons.map((_, reason) => s"Invalid time limit \"x\": $reason")
      )
      assert(reasons.map(_._1.ordinal) == Vector.range(0, 10))
    }

    "Message escapes the input (pinned source)" in {
      assert(
        messageOf("10\u001Bs") ==
          s"Invalid time limit \"10\\u{1b}s\": the unit \"\\u{1b}s\" is not known; $unitHelp"
      )
      assert(
        TimeLimitError("a\"b\\c\n\r\b\t\u0000\u001F\u007F\u00E9", Empty).message ==
          "Invalid time limit \"a\\\"b\\\\c\\n\\r\\b\\t\\u{00}\\u{1f}\u007F\u00E9\": the text is empty"
      )
    }
  }

  "R304 Time limit text round trip" - {
    "Canonical text" in {
      val texts = Vector(150000L, 1500L, 3723004L, 1L, 2147483647L, 3600000L)
        .map(count => TimeLimit.ofMillis(count).map(_.canonical))
      assert(
        texts == Vector("2m30s", "1s500ms", "1h2m3s4ms", "1ms", "596h31m23s647ms", "1h")
          .map(Result.succeed(_))
      )
    }

    "Render gives the canonical text (Scala only)" in
      assert(TimeLimit.ofMillis(150000).map(Render.asString(_)) == Result.succeed("2m30s"))

    "Round trip" in {
      val counts = Vector(1, 999, 1000, 59999, 60000, 3599999, 3600000, 2147483646, 2147483647)
      val limits = counts.map(count => TimeLimit.ofMillis(count.toLong))
      assert(limits.map(_.flatMap(limit => TimeLimit.parse(limit.canonical))) == limits)
      assert(limits.map(_.map(_.millis)) == counts.map(Result.succeed(_)))
    }
  }
end TimeLimitParityTest
