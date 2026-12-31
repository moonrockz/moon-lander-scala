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

  @JT.read @JT.adjust @R13 @R14
  Scenario: Customize the standalone report
    When I capture the table with a custom TOML theme
    Then the indexed report uses the requested frame without terminal escapes

  @JT.choose @JT.adjust @R12 @R14
  Scenario: Reject unsafe theme settings before terminal startup
    When I supply a hostile theme key and an unknown preset
    Then the demo fails safely and machine mode stays silent

  @JR.plan @JR.read @JR.output @R15 @R16 @R17
  Scenario: Read a nested package plan without starting an interactive session
    When I print the example tree in plain mode
    Then stderr shows the package plan with target details and aligned branches

  @JR.output @R17
  Scenario: Print the plan to a stream that has no box characters
    When I print the example tree in plain mode to a stream without box characters
    Then stderr shows the same plan with ASCII in place of each box character

  @JR.output @R17
  Scenario: Request ASCII connectors
    When I print the example tree with ASCII connectors
    Then the plan uses only printable ASCII cells and line breaks

  @JR.output @R17
  Scenario: Omit the plan in machine mode
    When I capture the example tree in machine mode
    Then the fixture emits no UI output
