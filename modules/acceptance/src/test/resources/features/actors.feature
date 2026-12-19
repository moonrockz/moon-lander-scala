Feature: Run a typed counter
  @j22.start @j22.ask @R76 @R78
  Scenario: Ask for a private total
    When I increment a scoped counter by 7 and ask for its total
    Then the counter replies with 7

  @j22.send @j22.stop @R77 @R79
  Scenario: Drain a full backlog
    When I hold a counter busy and fill its one remaining mailbox slot
    Then the next increment is refused and draining processes both admitted increments

  @j22.stop @R80
  Scenario: Observe a failed read
    When the counter fails while handling a read
    Then the read and the owner observe the same failure
