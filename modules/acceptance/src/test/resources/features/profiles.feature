Feature: Check a deployment without changing the base settings
  @j1.select @R20 @j1.inspect @R19
  Scenario: Environment and ordinary overrides win independently
    When I select Production with an explicit port override
    Then the variable supplies the port and Production supplies the timeout

  @j1.enable @j1.select @j1.inspect @j1.retry @R22 @R23 @R24 @R26
  Scenario: Override inherited profiles, disable them and recover from bad input
    When I check Production with profile overrides and retry an invalid selection
    Then the metrics timeout applies only on selected runs and invalid input starts no command
