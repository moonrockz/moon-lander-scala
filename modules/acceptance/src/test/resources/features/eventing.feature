Feature: J2.4 Place an order and schedule its shipment
  @J2.4.place @R105
  Scenario: The notification fails after the order commits
    When the order subscriber fails after the order is placed
    Then the buyer sees a notification failure and one persisted order

  @J2.4.configure @J2.4.place @J2.4.route @J2.4.ship @J2.4.project @J2.4.drain @R104 @R105 @R106 @R107 @R108 @R109
  Scenario: A hosted reactor schedules a shipment
    When a buyer places a correlated order for seven items and wakes fulfillment
    Then the shipment contains seven items and the order event identifies its cause
    And the host drains the projection with its checkpoint saved

  @j217.decide @R669 @R675
  Scenario: An order actor starts again from a snapshot
    Given an order actor that saved a snapshot after orders for three and four items
    When another actor starts for the same stream and takes an order for five items
    Then it reads only the events after the snapshot
    And its total is twelve items in three stored events

  @j217.host @R678 @R679 @R680
  Scenario: A host stops with its checkpoint saved
    Given a stored order and a host that counts orders
    When the host is told to stop while it counts that order
    Then the host finishes the order and saves its checkpoint before it stops
    And the next host counts only the order that came after it
