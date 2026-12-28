@j1 @core
Feature: Time limit text and its rejection messages
  As a Scala developer who reads a time limit from text
  I want the same value, the same broken rule and the same message as Moon-Lander gives
  So that a limit written for one implementation works in the other

  @j1.limit-text @R302
  Scenario: Parse a compound limit with every unit
    When I parse the time limit "1h 2m 3s 4ms"
    Then the parsed time limit succeeds with 3723004 milliseconds
    And its canonical representation is "1h2m3s4ms"

  @j1.limit-text @R303
  Scenario: Reject a non-breaking space between the number and the unit
    When I parse the time limit "10" then a non-breaking space then "s"
    Then the time limit error reports rule "UnexpectedSpace"
    And the time limit error message ends with "use at most one space, and only between a number and its unit or between parts"

  @j1.limit-text @R303
  Scenario: Name an unknown unit and the units to use
    When I parse the time limit "30d"
    Then the time limit error reports unknown unit "d" in "30d"
    And the time limit error message is:
      """
      Invalid time limit "30d": the unit "d" is not known; use ms, s, m or h, or millisecond(s), second(s), minute(s) or hour(s)
      """

  @j1.limit-text @R303
  Scenario: Say how large a limit can be
    When I parse the time limit "597h"
    Then the time limit error reports rule "AboveLargest"
    And the time limit error message is:
      """
      Invalid time limit "597h": the value must not be more than 2147483647 milliseconds (596h31m23s647ms)
      """
