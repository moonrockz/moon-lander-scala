@j1 @logging
Feature: Read the log of a program on its console
  As an operator who runs a program in a terminal or in a pipe
  I want the log on standard error and in a safe, readable text
  So that I can pipe the output and still see what happened

  @j1.console @R606
  Scenario: Pipe the output of a program that logs
    When a program prints "{}" and logs a warning with the value "optional.toml"
    Then the standard output of the program is "{}"
    And its standard error ends with "WRN] app: Not found: optional.toml"

  @j1.console @R604
  Scenario: Read a value that holds a terminal command
    When a program prints "{}" and logs a warning with a value that clears the screen
    Then its standard error ends with "WRN] app: Not found: \x1b[2J"
