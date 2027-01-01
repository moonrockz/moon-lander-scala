Feature: Actor responders, serialized services, typed destinations, scoped topics, and structured ownership

  @j214.respond @R603
  Scenario: Ask a responder without explicit reply plumbing and handle domain rejections
    When a doubling responder answers 21 and a validator responder handles -1 then 5
    Then the doubling responder returns 42 and the validator returns a domain rejection then 5 while staying running

  @j214.service @R604 @R605
  Scenario: Invoke heterogeneous service calls, recover ask errors, and close with queued calls
    When a serialized account service serves heterogeneous asks, an ask fails after mutating state, and close runs with one active and one queued call
    Then both heterogeneous results match, the mutated state remains after the ask error, and close wakes the queued call while finishing the running call

  @j214.destination @R606
  Scenario: Adapt an actor reference with contramap and ask a custom destination
    When an event destination adapts a bounded actor with contramap and a caller asks answering and refusing custom destinations
    Then the mapped destination enforces the actor mailbox capacity directly, the answering destination replies, and the refusing destination fails with DestinationClosed

  @j214.topic @R607
  Scenario: Fan out over a scoped topic and detach subscriptions when an inner scope exits
    When two actors subscribe in outer and inner scopes, a topic publishes before and after inner scope exit, and then the topic closes
    Then both actors receive the first event, only the outer actor receives the second event, and closing the topic drops subscribers and rejects later publishes

  @j214.ownership @j214.cleanup @j214.parity @R608 @R609 @R610 @R611 @R612
  Scenario: Enforce structured sibling supervision, nested failure boundaries, cleanup bounds, bounded admission, shutdown, and mailbox-closed status
    When an outer scope isolates a failing inner scope, a parent receive actor finishes with a child, a failing handler preserves cleanup failure, bounded admission and close-drain-cancel run, and a bare receive closes
    Then the outer sibling stays running, child cleanup completes before parent join, CleanupFailed retains the primary cause, admission and shutdown snapshots hold, and the bare receive ends with MailboxClosed
