Feature: Run independent exports on available workers

  @j28.claim @R550
  Scenario: A slow export leaves another worker free
    When a slow export holds one of two workers
    Then the other worker completes both later exports

  @j28.admit @R551
  Scenario: Backpressure stops at the producer limit
    When a pending export and a waiting producer fill both limits
    Then extra producers get busy and the waiting producer advances

  @j28.expire @R552
  Scenario: A short queue budget protects an interactive caller
    When admission for a queued export takes the full twenty milliseconds
    Then admission times out before the request deadline without starting the export

  @j28.stop @R553
  Scenario: Close a saturated pool
    When the operator closes the export pool at capacity
    Then active, pending and suspended exports all receive stopping
