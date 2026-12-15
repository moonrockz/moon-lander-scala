@j0 @core
Feature: Application identity and time limits
  As a Scala developer building a Moon-Lander application
  I want validated application names and positive time limits
  So that invalid inputs fail fast with typed errors before reaching my Kyo effects

  @j0.app-name @R1
  Scenario: Parse a valid application name and derive its environment prefix
    When I parse the application name "moon-lander_cli"
    Then the parsed application name succeeds with value "moon-lander_cli"
    And its derived environment prefix is "MOON_LANDER_CLI"

  @j0.app-name @R2
  Scenario: Reject an application name that does not start with an ASCII letter
    When I parse the application name "9lives"
    Then parsing the application name fails with rule "FirstNotAsciiLetter"

  @j0.time-limit @scala
  Scenario: Round-trip a time limit through Kyo Duration
    When I parse the time limit "1m 30.5s"
    Then converting to Kyo Duration and back preserves the time limit
