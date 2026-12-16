Feature: Retry CI for an unchanged pull request
  @j01.live-label
  Scenario: Add a label after Linux passes
    Given Linux has a pass for this code
    When I add the macOS label and rerun the original event
    Then only macOS runs and Linux reuses its pass

  @j01.retry
  Scenario: Retry a cancelled macOS job
    Given Linux passed and macOS was cancelled
    Then the gate failed and saved only Linux
    When I rerun the unchanged pull request
    Then only macOS runs and Linux reuses its pass
    And a successful macOS job completes the gate

  @j01.reuse
  Scenario: Reuse every selected pass
    Given Linux and macOS have passes for this code
    When I rerun the unchanged pull request
    Then no code job runs and no new passes are saved
    And every validation is still required
