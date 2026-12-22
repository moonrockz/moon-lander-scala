@tck
Feature: Compare in-process messaging across bindings

  @case.j2.reply @j2.route @R250
  Scenario: Middleware transforms a contextual reply once
    When the greeting sender greets "Ada" with prefix "Hello"
    Then the transformed response is "Hello Ada!" after 1 handler call

  @case.j2.reject @j2.route @R250
  Scenario: Rejection bypasses the handler
    When middleware rejects the greeting
    Then the rejection reason is "closed" after 0 handler calls

  @case.j2.publish @j2.route @R250
  Scenario: Ordered delivery continues past the first failure
    When subscribers one and three fail during ordered publication
    Then deliveries in order are "1,2,3" and failure positions are "1,3"

  @case.j2.concurrent @j2.route @R250
  Scenario: Concurrent failures retain registration order
    When subscriber one waits for failing subscriber three before failing
    Then sorted deliveries are "1,2,3" and failure positions are "1,3"

  @case.j2.counter @j2.observe @R251
  Scenario: An ask observes the preceding update
    When a counter starts at 4 and receives an addition of 3
    Then the counter replies with 7

  @case.j2.events @j2.observe @R251
  Scenario: A normal stop retains actor identity
    When an observed actor stops on its first message
    Then its start precedes a completed end at the same address

  @case.j2.gather @j2.observe @R251
  Scenario: A later branch releases the first branch
    When two branches return ten and twenty with the first waiting for the second
    Then gathered values in submission order are "10,20"

  @case.j2.schedule @j2.observe @R251
  Scenario: A finite exponential schedule respects the cap
    When five messages are scheduled with doubling delays from 3 to 10 milliseconds
    Then the scheduled delays in milliseconds are "3,6,10,10,10"

  @case.j2.workers @j2.observe @R251
  Scenario: Round robin wraps to the first member
    When three reads are routed in rotation across counters starting at 2 and 8
    Then the routed replies are "2,8,2"

  @case.j2.retry @j2.ship @R252
  Scenario: Eventing retry attempts start at one and saturate
    When four retry delays grow by a factor of 3 from 2 to 15 milliseconds
    Then the retry delays in milliseconds are "2,6,15,15"

  @case.j2.shipment @j2.ship @R252
  Scenario: A hosted reactor fulfills a correlated order
    When a buyer places a correlated order for seven items and wakes fulfillment
    Then the shipment contains seven items and the order event identifies its cause
    And the host drains the projection with its checkpoint saved
