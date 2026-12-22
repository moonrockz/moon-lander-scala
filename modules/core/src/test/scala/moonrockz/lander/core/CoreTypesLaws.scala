package moonrockz.lander.core

import kyo.Result
import kyo.test.*
import kyo.test.prop.*

class CoreTypesLaws extends PropertyTest[Any]:
  private val asciiLetters = (('a' to 'z') ++ ('A' to 'Z')).toVector
  private val nameChars = asciiLetters ++ ('0' to '9') ++ Vector('-', '_')

  private val validAppNameGen: Gen[String] =
    for
      head <- Gen.oneOf(asciiLetters*)
      tail <- Gen.list(Gen.oneOf(nameChars*))
    yield head.toString + tail.mkString

  private val validMillisGen: Gen[Int] =
    Gen.int.map(n => math.max(1, n & Int.MaxValue))

  private def below(bound: Int): Gen[Int] = Gen.int.map(n => math.floorMod(n, bound))

  /** Characters that make time limit texts and near misses: digits, units, spaces and faults. */
  private val limitChars: Vector[Char] =
    Vector('0', '1', '5', '9', '.', ' ', 'h', 'm', 's', 'x', '-', '\u001B', '\u00E9')

  private val limitTextGen: Gen[String] = Gen.list(Gen.oneOf(limitChars*)).map(_.mkString)

  /** Every character with the Unicode `White_Space` property except U+0020. */
  private val nonSpaceWhiteSpace: Vector[Char] =
    (('\u0009' to '\u000D') ++ Seq('\u0085', '\u00A0', '\u1680') ++ ('\u2000' to '\u200A') ++
      Seq('\u2028', '\u2029', '\u202F', '\u205F', '\u3000')).toVector

  private val ruleGen: Gen[TimeLimitRule] =
    Gen.oneOf(
      TimeLimitRule.Empty,
      TimeLimitRule.UnexpectedSpace,
      TimeLimitRule.NotANumber,
      TimeLimitRule.MissingUnit,
      TimeLimitRule.UnknownUnit("\u0001\"\\\n"),
      TimeLimitRule.UnitsOutOfOrder,
      TimeLimitRule.RepeatedUnit,
      TimeLimitRule.NotWholeMilliseconds,
      TimeLimitRule.NotPositive,
      TimeLimitRule.AboveLargest
    )

  /** One part of a compound text: a count, whether a space follows the number, and the unit word.
    */
  final private case class Part(count: Int, space: Boolean, word: String, millis: Long):
    def text: String = s"$count${if space then " " else ""}$word"

  private def partGen(max: Int, millis: Long, words: String*): Gen[Option[Part]] =
    for
      present <- Gen.boolean
      count <- below(max + 1)
      space <- Gen.boolean
      word <- Gen.oneOf(words*)
    yield if present then Some(Part(count, space, word, millis)) else None

  /** A compound text with its parts in descending order and the total it stands for. */
  private val compoundGen: Gen[(String, Long)] =
    for
      hours <- partGen(600, 3_600_000L, "h", "hour", "hours")
      minutes <- partGen(90, 60_000L, "m", "minute", "minutes")
      seconds <- partGen(90, 1_000L, "s", "second", "seconds")
      millis <- partGen(1500, 1L, "ms", "millisecond", "milliseconds")
      gap <- Gen.boolean
    yield
      val parts = Vector(hours, minutes, seconds, millis).flatten
      (parts.map(_.text).mkString(if gap then " " else ""), parts.map(p => p.count * p.millis).sum)

  "AppName laws" - {
    "round-trips valid application names losslessly" -
      forAll(validAppNameGen) { raw =>
        AppName.parse(raw) match
          case Result.Success(name) =>
            assert(name.value == raw)
            assert(AppName.parse(name.value) == Result.succeed(name))
          case other => fail(s"Expected valid AppName for '$raw', got $other")
      }
  }

  "TimeLimit laws" - {
    "round-trips canonical formatting and Kyo Duration losslessly" -
      forAll(validMillisGen) { ms =>
        TimeLimit.ofMillis(ms.toLong) match
          case Result.Success(limit) =>
            assert(limit.millis == ms)
            assert(TimeLimit.parse(limit.canonical) == Result.succeed(limit))
            assert(TimeLimit.fromKyo(limit.toKyoDuration) == Result.succeed(limit))
          case other => fail(s"Expected valid TimeLimit for ${ms}ms, got $other")
      }

    "orders limits as their millisecond counts" -
      forAll(Gen.zip(validMillisGen, validMillisGen)) { (a, b) =>
        (TimeLimit.ofMillis(a.toLong), TimeLimit.ofMillis(b.toLong)) match
          case (Result.Success(x), Result.Success(y)) =>
            assert((x < y) == (a < b) && (x <= y) == (a <= b))
            assert((x > y) == (a > b) && (x >= y) == (a >= b))
            assert(summon[Ordering[TimeLimit]].compare(x, y).sign == a.compare(b).sign)
            assert((x == y) == (a == b))
          case other => fail(s"Expected two valid limits, got $other")
      }

    "parses a descending compound text to the sum of its parts" -
      forAll(compoundGen) { (text, total) =>
        val expected =
          if text.isEmpty then Result.fail(TimeLimitError(text, TimeLimitRule.Empty))
          else if total == 0L then Result.fail(TimeLimitError(text, TimeLimitRule.NotPositive))
          else if total > TimeLimit.MaxMillis.toLong then
            Result.fail(TimeLimitError(text, TimeLimitRule.AboveLargest))
          else Result.succeed(total.toInt)
        assert(TimeLimit.parse(text).map(_.millis) == expected)
      }

    "parses any text to a limit in range or to an error that holds the text" -
      forAll(Gen.frequency(3 -> limitTextGen, 1 -> Gen.string)) { text =>
        TimeLimit.parse(text) match
          case Result.Success(limit) =>
            assert(limit.millis >= 1)
            assert(TimeLimit.parse(limit.canonical) == Result.succeed(limit))
          case Result.Failure(error) => assert(error.input == text)
          case other => fail(s"Expected a value or a typed error, got $other")
      }

    "rejects whitespace that is not a space before any other rule" -
      forAll(Gen.zip3(limitTextGen, limitTextGen, Gen.oneOf(nonSpaceWhiteSpace*))) {
        (before, after, space) =>
          val text = s"$before$space$after"
          assert(
            TimeLimit.parse(text) ==
              Result.fail(TimeLimitError(text, TimeLimitRule.UnexpectedSpace))
          )
      }

    "writes a message with the quoted input and no character below U+0020" -
      forAll(Gen.zip(Gen.frequency(1 -> limitTextGen, 1 -> Gen.string), ruleGen)) { (text, rule) =>
        val message = TimeLimitError(text, rule).message
        assert(message.startsWith("Invalid time limit \""))
        assert(!message.exists(_ < ' '))
        assert(
          text.exists(c => c < ' ' || c == '"' || c == '\\') || message.contains(s"\"$text\": ")
        )
      }
  }
end CoreTypesLaws
