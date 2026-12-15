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
  }
end CoreTypesLaws
