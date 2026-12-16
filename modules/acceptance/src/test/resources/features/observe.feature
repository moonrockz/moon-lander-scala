Feature: Observe the configured server check

  @j1.diagnose @j1.correct @R27 @R28 @R29
  Scenario: Fix the worker range without leaking rejected settings
    When I check conflicting worker bounds with machine diagnostics and trace
    Then one diagnostic identifies both worker sources without the rejected numbers
    And correcting the worker bounds gives a clean run

  @j1.configure @j1.drain @R31 @R32 @R33 @R34
  Scenario: Drain configured JSON logs before returning
    When I run the check with a named JSON file destination
    Then the file contains ordered host events through Stopped
