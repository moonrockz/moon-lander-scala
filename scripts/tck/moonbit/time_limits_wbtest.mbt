///|
struct LimitWorld {
  mut result : Result[@lander.TimeLimit, @lander.TimeLimitError]?
}

///|
fn LimitWorld::error_rule(
  self : LimitWorld,
  input : String,
) -> @lander.TimeLimitRule raise {
  guard self.result is Some(Err(InvalidTimeLimit(input=actual, rule=reason))) else {
    fail("expected a time limit error")
  }
  assert_eq(actual, input)
  reason
}

///|
impl @moonspec.World for LimitWorld with fn configure(self, setup) {
  setup.when1("I parse the time limit {string}", (text : String) => {
    self.result = Some(
      Ok(@lander.TimeLimit::parse(text)) catch {
        err => Err(err)
      },
    )
  })
  setup.then1("the parsed time limit succeeds with {int} milliseconds", (
    ms : Int32,
  ) => {
    guard self.result is Some(Ok(limit)) else { fail("expected a time limit") }
    assert_eq(limit.to_millis(), ms)
  })
  setup.then1("its canonical representation is {string}", (expected : String) => {
    guard self.result is Some(Ok(limit)) else { fail("expected a time limit") }
    assert_eq(limit.to_string(), expected)
  })
  setup.then1("the time limit error reports out-of-order units in {string}", (
    input : String,
  ) => assert_true(self.error_rule(input) is UnitsOutOfOrder))
  setup.then2(
    "the time limit error reports unknown unit {string} in {string}",
    (unit : String, input : String) => {
      guard self.error_rule(input) is UnknownUnit(actual) else {
        fail("expected unknown unit")
      }
      assert_eq(actual, unit)
    },
  )
}

///|
async test "portable time limit cases" {
  let result = @moonspec.run(
    () => LimitWorld::{ result: None, },
    @moonspec.RunOptions::RunOptions([
      @moonspec.FeatureSource::File("time_limits.feature"),
    ]),
  )
  assert_eq(result.parse_errors.length(), 0)
  assert_true(result.summary.total_scenarios > 0)
  for feature in result.features {
    for scenario in feature.scenarios {
      assert_true(scenario.tags.contains("@tck"))
      let ids = scenario.tags.filter(tag => tag.has_prefix("@case."))
      assert_eq(ids.length(), 1)
      guard scenario.status is Passed else {
        fail("\{ids[0]} failed: \{scenario.scenario_name}")
      }
      println(ids[0])
    }
  }
}
