@actors
Feature: Run the same receive program in a test and an actor

  @j212.join @R581 @R585
  Scenario: Finite actor
    When I send one, two and three to a finite sum receive
    Then joining gives six and a fourth send is closed

  @j212.select @j212.compose @j212.replay @R582 @R583 @R586
  Scenario: Rehearse the login before starting an actor
    When I replay credentials before the greeting between two noise messages
    Then the login gives ann and pin seven and retains both noise messages in order

  @j212.loop @j212.end @R582 @R584 @R589
  Scenario: Recover a long running total
    When the sum fails after one hundred thousand ones and recovery reads the next input
    Then joining gives the recovery value forty two

  @j212.time @R587 @R588
  Scenario: Advance a shared clock in two steps
    When a receive asks a silent actor and advances two seconds then one
    Then the shared ask has one alarm at two seconds and none after timeout
