@tck
Feature: Resolve a greeting from a configuration snapshot

  @case.config.defaults @j1.start @R1
  Scenario: No primary
    When I resolve the default greeting
    Then the chosen name is "world" from "defaults"

  @case.config.file @j1.file @R2
  Scenario: A file supplies only the name
    When I resolve the project greeting
    Then the chosen name is "Grace" from "hello.toml"
    And the chosen title is "Dr" from "defaults"

  @case.config.environment @j1.override @R2
  Scenario: Environment overrides an explicit file
    When I override the selected greeting with "Ada"
    Then the chosen name is "Ada" from "HELLO_GREETING__NAME"

  @case.config.missing @j1.recover @R1
  Scenario: An explicit file is required
    When I select a missing greeting file
    Then configuration fails with missing file "other.toml"

  @case.config.parent-first @j1.override @R8
  Scenario: Parent object inserted first
    When I merge greeting variables in "parent-first" order
    Then the chosen name is "Grace" from "HELLO_GREETING"
    And the chosen title is "Dr" from "HELLO_GREETING__TITLE"

  @case.config.parent-last @j1.override @R8
  Scenario: Parent object inserted last
    When I merge greeting variables in "parent-last" order
    Then the chosen name is "Grace" from "HELLO_GREETING"
    And the chosen title is "Dr" from "HELLO_GREETING__TITLE"

  @case.config.space @j1.override @R9
  Scenario: Initial space keeps an array literal as text
    When I override the selected greeting with " []"
    Then the chosen name is " []" from "HELLO_GREETING__NAME"

  @case.config.array @j1.override @R9
  Scenario: A JSON array has a distinct type
    When I override the selected greeting with "[]"
    Then the chosen name is an array

  @case.config.scalar @j1.override @R8
  Scenario: A parent scalar replaces a record
    When I replace the greeting with a scalar
    Then the configured name is absent
