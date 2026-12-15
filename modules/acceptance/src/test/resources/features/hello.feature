Feature: Run a configured greeting
  @j1.start @R1 @j1.observe @R6
  Scenario: Start in a clean directory
    When I run hello with tracing
    Then hello prints "Hello, world!" and exits successfully
    And hello traces "defaults" then the complete lifetime
