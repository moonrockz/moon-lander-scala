Feature: Run a configured worker
  @j1.ready @j1.stop @j1.outcome @R36 @R39 @R42
  Scenario: Release the resource after a requested stop
    When I run a configured worker for one item
    Then the worker announces readiness and exits successfully
    And the worker file shows ordered startup and cleanup exactly once

  @j1.rollback @R37 @R42
  Scenario: Release the inbox when the consumer cannot start
    When I run a single-item worker with an empty inbox
    Then the worker rolls back without announcing readiness
