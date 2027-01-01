Feature: Elastic supervised worker pools, rendezvous placement, and isolated named service directories

  @j215.policy @j215.rendezvous @R614 @R615
  Scenario: Validate elastic bounds and place keyed work deterministically via rendezvous hashing
    When I validate checked elastic policy bounds and select owners for 1008 keys across slot addition and removal
    Then invalid bounds are rejected cleanly and only keys mapped to the added or removed slot move

  @j215.elastic @j215.handoff @R614 @R616 @R617 @R618
  Scenario: Grow an elastic pool under sustained contention and preserve key fencing and deadlines across handoff
    When two distinct project keys contend on one elastic slot with a fenced follow-up and a first-available deadline runs
    Then the pool grows to separate the second key, fences the same key until the in-flight call settles, and reports exact deadline expiry phases

  @j215.supervise @j215.stop @R613 @R616
  Scenario: Enforce per-slot restart budgets, buffered final replies, and clean shutdown during active resize
    When a supervised worker exhausts and ages out its restart budget, delivers a buffered reply after exit, and shuts down during active resize
    Then restart exhaustion recovers after the window, the buffered reply succeeds before a fresh session starts, and shutdown settles callers cleanly with zero leaked sessions

  @j215.directory @R619
  Scenario: Route isolated named services through a checked ServiceDirectory
    When I register independent search and render pools in a ServiceDirectory, test duplicate and aliased rejections, and shut down the directory
    Then overload in search does not block render, duplicate names and aliased pools are rejected, unknown services fail cleanly, and shutdown closes every registered pool
