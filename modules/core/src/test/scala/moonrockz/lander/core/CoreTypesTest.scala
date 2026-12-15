package moonrockz.lander.core

import kyo.Result
import kyo.test.*

class CoreTypesTest extends Test[Any]:
  "AppName" - {
    "parses valid names and derives env prefixes" in {
      val parsed = AppName.parse("moon-lander_1")
      assert(parsed.isSuccess)
      parsed match
        case Result.Success(name) =>
          assert(name.value == "moon-lander_1")
          assert(name.envPrefix == "MOON_LANDER_1")
        case _ => fail("expected success")
    }

    "rejects empty, non-letter start, and invalid characters" in {
      assert(AppName.parse("") == Result.fail(AppNameError("", AppNameRule.Empty)))
      assert(
        AppName.parse("1app") == Result.fail(AppNameError("1app", AppNameRule.FirstNotAsciiLetter))
      )
      assert(
        AppName.parse("my app") == Result.fail(
          AppNameError("my app", AppNameRule.CharNotAllowed(' '))
        )
      )
    }
  }

  "TimeLimit" - {
    "parses composite and fractional limits and formats canonically" in {
      assert(TimeLimit.parse("2m30s").map(_.millis) == Result.succeed(150_000))
      assert(TimeLimit.parse("1.5s").map(_.canonical) == Result.succeed("1s500ms"))
      assert(TimeLimit.parse("1 hour 2 minutes").map(_.canonical) == Result.succeed("1h2m"))
    }

    "bridges cleanly to and from kyo.Duration" in {
      TimeLimit.ofSeconds(45) match
        case Result.Success(limit) =>
          val kyoDur = limit.toKyoDuration
          assert(TimeLimit.fromKyo(kyoDur) == Result.succeed(limit))
        case _ => fail("expected valid TimeLimit")
    }

    "rejects invalid syntax, ordering, zero, and overflow" in {
      assert(TimeLimit.parse("") == Result.fail(TimeLimitError("", TimeLimitRule.Empty)))
      assert(
        TimeLimit.parse("10s 2m") == Result.fail(
          TimeLimitError("10s 2m", TimeLimitRule.UnitsOutOfOrder)
        )
      )
      assert(
        TimeLimit.parse("1s 2s") == Result.fail(TimeLimitError("1s 2s", TimeLimitRule.RepeatedUnit))
      )
      assert(
        TimeLimit.parse("0ms") == Result.fail(TimeLimitError("0ms", TimeLimitRule.NotPositive))
      )
      assert(
        TimeLimit.parse("0.5ms") == Result.fail(
          TimeLimitError("0.5ms", TimeLimitRule.NotWholeMilliseconds)
        )
      )
      assert(
        TimeLimit.ofMillis(TimeLimit.MaxMillis.toLong + 1L) == Result.fail(
          TimeLimitError("2147483648ms", TimeLimitRule.AboveLargest)
        )
      )
    }
  }
end CoreTypesTest
