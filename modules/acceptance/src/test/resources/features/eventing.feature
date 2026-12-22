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
