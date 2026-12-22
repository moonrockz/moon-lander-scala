package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.Result
import moonrockz.lander.core.{AppName, AppNameError, TimeLimit, TimeLimitError, TimeLimitRule}

final class CoreSteps extends ScalaDsl with EN:
  private var appNameResult: Option[Result[AppNameError, AppName]] = None
  private var timeLimitResult: Option[Result[TimeLimitError, TimeLimit]] = None

  When("""I parse the application name {string}""") { (raw: String) =>
    appNameResult = Some(AppName.parse(raw))
  }

  Then("""the parsed application name succeeds with value {string}""") { (expected: String) =>
    appNameResult match
      case Some(Result.Success(name)) =>
        assert(name.value == expected, s"Expected '$expected', got '${name.value}'")
      case other =>
        throw new AssertionError(s"Expected successful AppName '$expected', got $other")
  }

  Then("""its derived environment prefix is {string}""") { (expected: String) =>
    appNameResult match
      case Some(Result.Success(name)) =>
        assert(name.envPrefix == expected, s"Expected '$expected', got '${name.envPrefix}'")
      case other =>
        throw new AssertionError(s"Expected successful AppName, got $other")
  }

  Then("""parsing the application name fails with rule {string}""") { (expectedRule: String) =>
    appNameResult match
      case Some(Result.Failure(err)) =>
        val actual = err.rule.productPrefix
        assert(actual == expectedRule, s"Expected rule '$expectedRule', got '$actual'")
      case other =>
        throw new AssertionError(s"Expected failed AppName with rule '$expectedRule', got $other")
  }

  When("""I parse the time limit {string}""") { (raw: String) =>
    timeLimitResult = Some(TimeLimit.parse(raw))
  }

  Then("""the parsed time limit succeeds with {int} milliseconds""") { (expectedMillis: Int) =>
    timeLimitResult match
      case Some(Result.Success(limit)) =>
        assert(limit.millis == expectedMillis, s"Expected $expectedMillis ms, got ${limit.millis}")
      case other =>
        throw new AssertionError(s"Expected successful TimeLimit, got $other")
  }

  Then("""its canonical representation is {string}""") { (expected: String) =>
    timeLimitResult match
      case Some(Result.Success(limit)) =>
        assert(limit.canonical == expected, s"Expected '$expected', got '${limit.canonical}'")
      case other =>
        throw new AssertionError(s"Expected successful TimeLimit, got $other")
  }

  Then("""converting to Kyo Duration and back preserves the time limit""") { () =>
    timeLimitResult match
      case Some(Result.Success(limit)) =>
        val roundTripped = TimeLimit.fromKyo(limit.toKyoDuration)
        assert(
          roundTripped == Result.succeed(limit),
          s"Expected round-trip $limit, got $roundTripped"
        )
      case other =>
        throw new AssertionError(s"Expected successful TimeLimit, got $other")
  }

  private def expectError(input: String, rule: TimeLimitRule): Unit =
    val expected = TimeLimitError(input, rule)
    assert(
      timeLimitResult.contains(Result.fail(expected)),
      s"Expected $expected, got $timeLimitResult"
    )

  Then("""the time limit error reports out-of-order units in {string}""") { (input: String) =>
    expectError(input, TimeLimitRule.UnitsOutOfOrder)
  }

  Then("""the time limit error reports unknown unit {string} in {string}""") {
    (unit: String, input: String) =>
      expectError(input, TimeLimitRule.UnknownUnit(unit))
  }

  When("""I parse the time limit {string} then a non-breaking space then {string}""") {
    (number: String, unit: String) =>
      timeLimitResult = Some(TimeLimit.parse(s"$number\u00A0$unit"))
  }

  private def timeLimitError: TimeLimitError =
    timeLimitResult match
      case Some(Result.Failure(error)) => error
      case other => throw new AssertionError(s"Expected a time limit error, got $other")

  Then("""the time limit error reports rule {string}""") { (expectedRule: String) =>
    val actual = timeLimitError.rule.productPrefix
    assert(actual == expectedRule, s"Expected rule '$expectedRule', got '$actual'")
  }

  Then("""the time limit error message ends with {string}""") { (expected: String) =>
    val actual = timeLimitError.message
    assert(actual.endsWith(s": $expected"), s"Expected a message ending '$expected', got '$actual'")
  }

  Then("""the time limit error message is:""") { (expected: String) =>
    val actual = timeLimitError.message
    assert(actual == expected.trim, s"Expected '${expected.trim}', got '$actual'")
  }
end CoreSteps
