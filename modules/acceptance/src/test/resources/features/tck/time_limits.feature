@tck @j0.time-limit
Feature: Time limit text in application configuration

  @R3 @case.time-limits.compound
  Scenario: Preserve fractional seconds in canonical text
    When I parse the time limit "1m 30.5s"
    Then the parsed time limit succeeds with 90500 milliseconds
    And its canonical representation is "1m30s500ms"

  @R4 @case.time-limits.order
  Scenario: Reject a larger unit after a smaller unit
    When I parse the time limit "30s 1m"
    Then the time limit error reports out-of-order units in "30s 1m"

  @R5 @case.time-limits.seconds
  Scenario: Accept the full lowercase unit
    When I parse the time limit "10 seconds"
    Then the parsed time limit succeeds with 10000 milliseconds

  @R5 @case.time-limits.abbreviation
  Scenario: Reject an unofficial abbreviation
    When I parse the time limit "10 secs"
    Then the time limit error reports unknown unit "secs" in "10 secs"

  @R5 @case.time-limits.case
  Scenario: Preserve the case of an unknown unit
    When I parse the time limit "10 Seconds"
    Then the time limit error reports unknown unit "Seconds" in "10 Seconds"
