Feature: Route a greeting through the mediator
  @j2.send @j2.wrap @j2.publish @R69 @R70 @R71 @R72
  Scenario: A subscriber failure leaves the greeting available to later subscribers
    When I greet "Ada" and notify three subscribers with a failing second subscriber
    Then the greeting is "Hello Ada!" and all three received it in order
    And the failure identifies subscriber two of three without revealing the greeting
    And the dispatch log records entry and success without the name

  @j2.publish @R73
  Scenario: Overlapping subscribers both finish
    When I send the greeting to two subscribers waiting for each other
    Then both subscribers have acknowledged the greeting

  @j2.stop @R74 @R75
  Scenario: The greeting service stops responding
    When the greeting service waits past a 50 millisecond limit
    Then the sender reports that limit and releases the service once

  @j27.bind @j27.wrap @j27.publish @R527 @R532
  Scenario: Add audit without losing the original shipment failure
    When I extend the shipment notifications for "a" with a failing audit subscriber
    Then the original notification still reports subscriber two of three
    And the extended report groups that failure before the audit failure
