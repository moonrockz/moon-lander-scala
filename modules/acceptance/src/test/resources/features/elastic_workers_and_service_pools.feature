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

  @j216.coalesce @R620
  Scenario: Coalesce equivalent waiting reads while preserving independent permits, deadlines, and cancellation
    When equivalent reads wait behind an active call on a coalescing pool alongside distinct contexts and independent expirations
    Then equivalent waiting reads share one invocation, distinct contexts stay separate, and cancelling the last shared reader skips invocation

  @j216.progress @R621
  Scenario: Stream ordered progressive partial replies and suppress late post-terminal updates
    When a progressive worker emits ordered partial updates before replying and another timed-out session emits a late buffered update
    Then the caller receives ordered partial updates before the final reply and late post-terminal updates are dropped

  @j216.retry @R622
  Scenario: Keep NoRetry by default and honor opt-in idempotent retry budgets and absolute deadlines
    When a call fails under default NoRetry and idempotent calls encounter transient, non-retryable, and panic failures under a deadline
    Then NoRetry never replays, transient failures recover within budget and deadline, and non-retryable or panic failures stop immediately

  @j216.heartbeat @R623
  Scenario: Keep heartbeat probes disabled by default and recover unresponsive idle sessions after missed probes
    When a default local pool runs alongside an opt-in probed remote pool whose idle session misses consecutive heartbeats
    Then the default pool sends zero probes and the probed pool kills the unresponsive session before emitting UnexpectedExit and starts a replacement on demand
