package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

class ActorNameLaws extends PropertyTest[Any]:
  private val firstChars = (('a' to 'z') ++ ('A' to 'Z')).toVector
  private val bodyChars =
    (('a' to 'z') ++ ('A' to 'Z') ++ ('0' to '9') ++ Seq('_', '-', '.')).toVector

  private val validNameGen: Gen[String] =
    for
      first <- Gen.oneOf(firstChars*)
      tail <- Gen.list(Gen.oneOf(bodyChars*))
    yield (first +: tail.take(ActorName.MaxLength - 1)).mkString

  "R591 valid generated names preserve spelling and round-trip" - forAll(validNameGen) { text =>
    val parsed = ActorName.parse(text)
    assert(parsed.exists(_.value == text))
  }

  "R591 pinned valid boundaries and case sensitivity" in {
    val longest = "a" * 128
    for text <- Vector("a", "worker-17", "counter.total", "Snake_case", longest) do
      assert(ActorName.parse(text).exists(_.value == text))
    val upper = must(ActorName.parse("Counter"))
    val lower = must(ActorName.parse("counter"))
    assert(upper != lower && upper.value == "Counter" && lower.value == "counter")
  }

  "R591 pinned invalid names preserve input, rule order, and code points" in {
    def ruleOf(text: String): Option[(String, NameRule)] =
      ActorName.parse(text) match
        case Result.Failure(InvalidActorName(input, rule)) => Some((input, rule))
        case _ => None

    val tooLong = "a" * 129
    val tooLongDigit = "9" + ("a" * 128)
    val emojiName = "a\uD83D\uDE00b"
    val emojiFirst = "\uD83D\uDE00a"
    val emoji128 = "\uD83D\uDE00" * 128
    val emoji129 = "\uD83D\uDE00" * 129

    assert(ruleOf("").contains(("", NameRule.Empty)))
    assert(
      ruleOf("9counter").contains(("9counter", NameRule.FirstNotLetter(CodePoint.fromChar('9'))))
    )
    assert(
      ruleOf("counter/total")
        .contains(("counter/total", NameRule.InvalidCharacter(CodePoint.fromChar('/'))))
    )
    assert(
      ruleOf("zähler").contains(("zähler", NameRule.InvalidCharacter(CodePoint.fromChar('ä'))))
    )
    assert(
      ruleOf("two words").contains(
        ("two words", NameRule.InvalidCharacter(CodePoint.fromChar(' ')))
      )
    )
    assert(ruleOf(tooLong).contains((tooLong, NameRule.TooLong)))
    assert(ruleOf(tooLongDigit).contains((tooLongDigit, NameRule.TooLong)))
    assert(
      ruleOf(emojiName).contains(
        (emojiName, NameRule.InvalidCharacter(must(CodePoint.of(0x1f600))))
      )
    )
    assert(
      ruleOf(emojiFirst)
        .contains((emojiFirst, NameRule.FirstNotLetter(must(CodePoint.of(0x1f600)))))
    )
    // 128 supplementary code points is NOT too long (counted in code points, fails FirstNotLetter).
    assert(
      ruleOf(emoji128).contains((emoji128, NameRule.FirstNotLetter(must(CodePoint.of(0x1f600)))))
    )
    // 129 supplementary code points fails TooLong first.
    assert(ruleOf(emoji129).contains((emoji129, NameRule.TooLong)))

    val err = ActorName.parse("9counter").failure.get
    assert(err.message.contains("\"9counter\"") && err.reason.contains("'9'"))
  }

  "R591 CodePoint smart constructor rejects out-of-range integers" in {
    assert(CodePoint.of(0).exists(_.value == 0))
    assert(CodePoint.of(0x10ffff).exists(_.value == 0x10ffff))
    assert(CodePoint.of(-1).failure.exists { case InvalidCodePoint(n) => n == -1 })
    assert(CodePoint.of(0x110000).failure.exists { case InvalidCodePoint(n) => n == 0x110000 })
  }

  "R591 R593 J213-7 J213-9 implementation package cannot fabricate diagnostics or forge addresses" in {
    import scala.compiletime.testing.typeChecks
    val a = ActorAddress.next(Some(must(ActorName.parse("counter"))))
    val b = ActorAddress.next(Some(must(ActorName.parse("counter"))))
    val anon = ActorAddress.next()
    assert(a != b && a == a && a.name.contains(must(ActorName.parse("counter"))))
    assert(anon.name.isEmpty && anon.toString.startsWith("actor#") && !anon.toString.contains("("))
    assert(a.toString.endsWith("(counter)"))

    assert(!typeChecks("""new InvalidActorName("worker", NameRule.Empty)"""))
    assert(!typeChecks("""InvalidActorName("worker", NameRule.Empty)"""))
    assert(!typeChecks("""new InvalidCodePoint(65)"""))
    assert(!typeChecks("""InvalidCodePoint(65)"""))
    assert(!typeChecks("""CodePoint.trusted(-1)"""))
    assert(!typeChecks("""new InvalidActorName.CodePointCursor("counter", -1)"""))
    assert(!typeChecks("""(x: ActorAddress) => new ActorAddress(x.id, None)"""))

    assert(InvalidActorName.CodePointCursor.start("").isEmpty)
    val start = InvalidActorName.CodePointCursor.start("a\ud83d\ude00b")
    assert(start.exists(_.current == CodePoint.fromChar('a')))
    val mid = start.flatMap(_.next)
    assert(mid.exists(_.current == must(CodePoint.of(0x1f600))))
    val last = mid.flatMap(_.next)
    assert(last.exists(_.current == CodePoint.fromChar('b')))
    assert(last.flatMap(_.next).isEmpty)
  }
end ActorNameLaws
