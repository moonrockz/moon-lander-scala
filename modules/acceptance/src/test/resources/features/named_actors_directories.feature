@actors
Feature: Name actors and compose immutable typed directories

  @j213.name @j213.discover @R590 @R591 @R593
  Scenario: Discover a named counter in a typed directory
    When I start a counter named "counter" in an actor scope and add its reference to a directory
    Then looking up "counter" finds it, incrementing yields 1, and looking up "Counter" is missing

  @j213.discover @j213.compose @j213.conflict @R592 @R597 @R598 @R599 @R600 @R602
  Scenario: Compose directories across scopes and resolve explicit name ambiguity
    When two separate scopes each start an actor named "worker" and I combine their directories
    Then looking up "worker" reports ambiguity with both addresses and removing one clears the conflict

  @j213.reserve @j213.replace @j213.lifetime @R594 @R595 @R596 @R601
  Scenario: Reserve atomically, clean up on failed start, and replace without redirecting stale refs
    When a failed named startup runs cleanup, a live actor is replaced after closing, and its scope exits
    Then the name is reused with a fresh address while old directories still resolve the closed original
