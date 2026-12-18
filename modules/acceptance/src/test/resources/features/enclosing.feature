Feature: Embed a hosted child in a parent process
  @j1.attach @j1.close @j1.reuse @R43 @R44
  Scenario: Close the first child with code seven and keep the parent alive
    When the parent captures its running child's control and requests exit seven
    Then the stop hook and outcome both identify the embedder
    And a second child succeeds and the parent remains alive
