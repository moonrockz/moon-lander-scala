Feature: Deliver logs safely when a bounded sink overloads

  @j1.overload @R76
  Scenario: Stalled bounded sink recovers and delivers the ordered prefix to both sinks
    When a stalled sink and a healthy sibling share a 3-event bounded queue and receive 5 events plus an oversized event before recovery
    Then both sinks receive the exact 3 accepted events in sequence order
    And close acknowledges 2 full-queue drops and 1 oversized drop with zero unsettled records

  @j1.overload @R76
  Scenario: Second sink stalls under overload until the close deadline
    When a healthy first sink and a stalled second sink share a 3-event bounded queue and receive 5 events until the 50ms close deadline
    Then close times out with 1 confirmed and 2 unsettled on the healthy sink
    And the stalled sink reports 0 confirmed and 3 unsettled with 2 full-queue drops

  @j1.overload @R76
  Scenario: Failed sink frees queue byte budget for its healthy sibling
    When a failing sink and a healthy sibling share a 10-byte record limit and the failing sink breaks on the first 5-byte event
    Then a subsequent 8-byte event is accepted and delivered to the healthy sibling with zero oversized drops

  @j1.reentrant @R77
  Scenario: Failure observer and error formatter reentrant logging is rejected safely
    When a failing sink notifies an observer that logs back into the same session and an error formatter logs recursively
    Then both recursive attempts are counted in reentrant drops without blocking healthy delivery

  @j1.drain @R78
  Scenario: Concurrent and subsequent drains return immediately after a timed-out close
    When a stalled sink blocks an in-flight event while a drain waits and close times out at 50ms
    Then both the waiting drain and a subsequent drain return timedOut immediately
