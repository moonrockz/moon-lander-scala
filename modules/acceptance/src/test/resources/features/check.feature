Feature: Check typed server settings
  @j1.declare @R12 @j1.bind @R11
  Scenario: Check the default server and override just its port
    When I check server settings with and without a port override
    Then both checks succeed with the expected port sources

  @j1.encode @R18
  Scenario: Read back an aliased record without losing precision
    When I encode settings with a compound deadline and a large counter
    Then decoding preserves the deadline and the exact counter
