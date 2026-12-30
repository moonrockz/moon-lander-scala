Feature: Watch work without interfering with scripts
  @JT.watch @R3
  Scenario: Capture a simulated resolution
    When I capture the toolchain fixture with default output
    Then the fixture reports the resolved tools and failure once on stderr

  @JT.watch @R3
  Scenario: Leave machine output to the caller
    When I capture the toolchain fixture with machine output
    Then the fixture emits no UI output

  @JA.focus @R7 @R8
  Scenario: Inspect an action in a headless task screen
    When I focus the second task button and resize the screen
    Then Enter runs only the second task action

  @JA.grid @R9 @R10 @R11
  Scenario: Reorder a task without losing marked rows
    When I mark two tasks and sort their priorities
    And I edit the selected priority in a narrow dashboard
    Then the selected task moves first and both marks remain
