Feature: Trace missing orders

  @j210.count @j210.attach @R563 @R564 @R565 @R566
  Scenario: Count rejected orders without feedback
    When an operator subscribes a counter to a saturated order worker and cancels it
    Then the counter sees one full, two closed and one discarded order

  @j210.follow @R560 @R561 @R562 @R571
  Scenario: Follow a child to shutdown
    When a supervised order worker stops with a live child
    Then its observer sees the child end before the parent

  @j210.inspect @R567 @R568
  Scenario: Route diagnostic payloads to a logger
    When a logging actor receives a closed order and a symbol without JSON text
    Then its warnings preserve the tea order, address, closed reason and symbol ID
