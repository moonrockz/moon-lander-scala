Feature: Collect a workspace board

  @j29.reduce @R557
  Scenario: Display four exports in workspace order
    When four board partitions run on first-available sessions
    Then the board rows are "100,101,102,103" in partition order

  @j29.plan @R554
  Scenario: Reject a repeated workspace before starting
    When the board requests alpha, beta and alpha again
    Then alpha is flagged before any worker is called

  @j29.settle @R555 @R558
  Scenario: Keep the first usable response
    When the second board replica wins and the first replies late
    Then the board keeps the second reply and cancels the other replicas

  @j29.stop @R556
  Scenario: Preserve the remaining budget
    When the board has already spent its deadline
    Then no workspace read starts and every row is expired
