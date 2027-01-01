# actors Specification Delta

## ADDED Requirements

### Requirement: R603 Automatic request responder

When an `ActorScope` starts a `RequestActor[Req, Res]` with one async handler, the runtime SHALL send each handler return value to its requester automatically without protocol enums or reply plumbing. An uncaught handler failure SHALL end the responder, fail its owner scope, and wake pending callers with the cause. A domain rejection in `Res` MUST NOT end the responder, and `close` MUST NOT expose internal requests.

#### Scenario: @j214.respond @R603 No explicit reply plumbing

- **WHEN** an application starts a doubling responder and asks it for `21`
- **THEN** `ask(21)` returns `42` and `tryAsk(4)` returns `Present(8)` without defining a message enum or sending an explicit reply

#### Scenario: @j214.respond @R603 Expected rejection

- **WHEN** a responder returns `Result.fail("negative")` inside its `Res` type for `-1` and `Result.succeed(5)` for `5`
- **THEN** the first caller receives the error value, the responder remains `Running`, and the next valid request succeeds

#### Scenario: @j214.respond @R603 Responder handler failure wakes pending callers

- **WHEN** a responder's handler raises an uncaught error while another request is queued
- **THEN** the responder ends, its owner scope fails with that cause, and both the in-flight and queued callers observe `ActorError.Failed(cause)`

### Requirement: R604 Serialized service invocation

When an application starts a `ServiceRef[S]` inside an `ActorScope`, the runtime SHALL execute submitted closures sequentially on one actor task. `ask` SHALL support heterogeneous return types per call, return the closure's value or typed error to its caller, keep prior state mutations, and leave the service running after an ask error. `tell` SHALL wait only for admission; an uncaught `tell` error SHALL end the service, run cleanup, and fail the owner scope.

#### Scenario: @j214.service @R604 Heterogeneous return types

- **WHEN** a caller asks one service for an `Int` result and then a `String` result
- **THEN** both calls return statically typed values without a message enum, dynamic cast, or service registry

#### Scenario: @j214.service @R604 Ask error permits later calls

- **WHEN** an `ask` closure mutates service state and fails with a typed error
- **THEN** the caller receives that error, the service remains `Running`, and the next call observes the mutated state

#### Scenario: @j214.service @R604 Tell failure reaches owner

- **WHEN** an admitted `tell` closure fails with an uncaught error
- **THEN** the service ends, its cleanup runs once, and the owner scope fails with that error

### Requirement: R605 Service lifecycle operations

A `ServiceRef[S]` SHALL expose `address`, `status`, `close`, `drain`, `cancel`, and `join` with the same lifetime and admission rules as message actors. `close` SHALL reject new calls, let the in-flight call finish, and wake queued callers with `ActorError.Closed` without returning queued closures or exposing private service state.

#### Scenario: @j214.service @R605 Close a service with queued calls

- **WHEN** a service is closed with one `ask` running and another `ask` queued
- **THEN** the queued caller wakes with `ActorError.Closed`, the running call completes normally, `close` returns `Unit` without exposing closures or state, and `join` finishes with `Completed`

#### Scenario: @j214.service @R605 Service drain and cancel

- **WHEN** one service drains after admitted `tell` calls and another service is cancelled
- **THEN** drain executes admitted calls and rejects later calls with `ActorError.Closed`, while cancel terminates the second service with `ActorEnd.Cancelled`

### Requirement: R606 Typed message destinations

`Destination[-M]` SHALL adapt `ActorRef[M]`, `Reply[M]`, Kyo `Channel[M]`, and custom `send`/`trySend` functions (`SendOutcome`) to one send-only destination. `contramap` SHALL adapt messages before admission without another queue or fiber. `Destination.ask` and `tryAsk` SHALL preserve actor request identity and termination observation across actor references, forwarding references, and `contramap`, and report `ActorError.DestinationClosed` on closed external destinations.

#### Scenario: @j214.destination @R606 Map an event to a protocol

- **WHEN** a `Destination[Int]` is created via `ref.toDestination.contramap(...)` for a bounded actor
- **THEN** messages enter the same mailbox directly, respect its exact capacity without an intermediate queue, and are observed alongside direct actor sends

#### Scenario: @j214.destination @R606 Ask a custom destination

- **WHEN** a caller asks a custom `Destination` that answers the supplied `Reply[A]`, a silent custom destination with a deadline covering admission and response, and a refusing custom destination returning `SendOutcome.Rejected`
- **THEN** the answering destination returns the typed reply, the silent destination returns `Absent` on `tryAsk` (and expires the reply port on `ActorError.TimedOut`), and the refusing destination fails with `ActorError.DestinationClosed`

#### Scenario: @j214.destination @R606 Adapt replies, channels, and actor references

- **WHEN** callers send or ask through `Destination.fromReply`, `Destination.fromChannel`, `ActorRef.toDestination`, a forwarding `ActorRef`, and `contramap`
- **THEN** replies deliver once before `DestinationClosed`, channels follow capacity/closure with `DestinationClosed`, and actor-backed or forwarding destinations reject discarded queued asks on `close` and observe `ActorError.Failed` on actor failure

### Requirement: R607 Scoped publish and subscribe

A typed `Topic[M]` SHALL deliver each event to a snapshot of subscribers in subscription order through their `Destination[M]` values, waiting for admission rather than processing. `ActorScope.subscribe` SHALL bind a `TopicSubscription` to the subscriber's scope so unsubscribe or scope exit removes it without leaving orphan entries. Closed destinations SHALL be pruned while delivery continues. `Topic.close` SHALL release all subscriptions and reject later calls with `TopicError.TopicClosed`.

#### Scenario: @j214.topic @R607 Fan-out to actors

- **WHEN** two actor destinations subscribe to a `Topic[Int]` and one event is published while one actor's handler is blocked
- **THEN** each actor receives one event in its mailbox and `publish` returns once both admissions succeed without waiting for the blocked handler

#### Scenario: @j214.topic @R607 Scope removes subscriptions

- **WHEN** a subscriber registers in an inner `ActorScope` and that inner scope exits before a later publication
- **THEN** `subscriberCount` drops to exclude it and later publications do not deliver to it

#### Scenario: @j214.topic @R607 Subscriber backpressure and partial delivery

- **WHEN** `publish` admits to the first subscriber, suspends waiting on a full bounded second subscriber, and the publication fiber is cancelled
- **THEN** the first admission remains, the blocked second admission leaves no message, and a third subscriber is not called

#### Scenario: @j214.topic @R607 Snapshot stability, closed pruning, and topic close

- **WHEN** a subscriber joins or leaves during an in-flight publish, a closed actor destination is encountered during publish, a custom destination raises an error, or `topic.close` is called
- **THEN** in-flight publish uses its starting snapshot, closed destinations are pruned while live ones still receive the event, a custom destination error stops later deliveries after earlier admissions, and `topic.close` drops `subscriberCount` to zero and rejects subsequent `publish` and `subscribe` with `TopicError.TopicClosed`

### Requirement: R608 Structured actor ownership

On normal `ScopeRuntime.scope` exit, `ActorScope` SHALL stop accepting starts and subscriptions, cancel live actors, and join cleanup before returning. Parent actor exit SHALL cancel and join `ActorContext.scope` children before parent `join` returns. An uncaught actor failure SHALL cancel siblings, interrupt the scope body, run cleanups, and fail `ScopeRuntime.scope`; nested scopes SHALL act as failure boundaries and `Receive.recover` SHALL keep the scope live.

#### Scenario: @j214.ownership @R608 Idle actor on normal scope exit

- **WHEN** a `ScopeRuntime.scope` body returns while a state actor and a receive actor wait forever on empty mailboxes
- **THEN** the scope cancels both actors, runs their cleanup before returning, and both actors report `ActorEnd.Cancelled`

#### Scenario: @j214.ownership @R608 Parent completes normally

- **WHEN** a parent receive actor started via `scope.startReceiveWith` starts a child actor in `context.scope` and finishes with `Receive.done(42)`
- **THEN** the child and its descendants are cancelled and cleaned up before `parent.join` returns `42`

#### Scenario: @j214.ownership @R608 Failure cancels siblings

- **WHEN** an actor started in `ScopeRuntime.scope` fails with an uncaught error while a sibling actor waits
- **THEN** the sibling is cancelled, its cleanup runs before the scope exits, and `ScopeRuntime.scope` fails with the uncaught error

#### Scenario: @j214.ownership @R608 Recovered receive

- **WHEN** a receive step raises an error caught by `Receive.recover` inside `ScopeRuntime.scope`
- **THEN** the owner scope stays live and the actor processes subsequent messages normally

#### Scenario: @j214.ownership @R608 Escaped scope handle

- **WHEN** a caller saves an `ActorScope` handle past scope exit and attempts to start an actor, responder, service, or topic subscription
- **THEN** the operation fails with a typed closed-scope error (`StartError.ScopeClosed` or `TopicError.ScopeClosed`) without launching work

#### Scenario: @j214.ownership @R608 Nested scope as failure boundary

- **WHEN** an inner `ScopeRuntime.scope` fails due to an uncaught child actor error and the outer scope handles it with `Abort.run[Throwable]`
- **THEN** the outer scope and its own live sibling actors remain running and usable

### Requirement: R609 Initialization and cleanup bounds

When a `startWith`/`beginWith` initializer fails, its cause (wrapped with any cleanup failure or timeout) SHALL go to the creator after cleanup runs once and MUST NOT fail the owner scope. When a running actor's cleanup in `ActorScope` fails or exceeds its cumulative `TimeLimit` (default 5 seconds), the runtime SHALL wrap any primary cause in `CleanupFailed` or `CleanupTimedOut`, record it as the terminal outcome, still release acquired resources, and fail `ScopeRuntime.scope`.

#### Scenario: @j214.cleanup @R609 Initialization failure

- **WHEN** a `startWith` initializer registers cleanup via `ActorSetup` and fails (with succeeding or failing cleanup) while a sibling actor runs in the same `ActorScope`
- **THEN** the creator receives the initializer or combined cleanup failure, cleanup runs once, and the owner scope and sibling actor remain live

#### Scenario: @j214.cleanup @R609 Cleanup exceeds its budget

- **WHEN** an actor's async cleanup suspends past `limit` or two sequential stop hooks exceed the shared cumulative `limit` on virtual time during normal scope exit or after a primary error
- **THEN** cleanup times out at `limit`, any remaining acquired resource releases still run, the actor ends with `CleanupTimedOut(limit, primary)`, and `ScopeRuntime.scope` fails with that `CleanupTimedOut`

#### Scenario: @j214.cleanup @R609 Cleanup failure preserves primary cause

- **WHEN** an actor in `ActorScope` fails with primary error `P` and its cleanup throws `C`
- **THEN** the actor terminates with `CleanupFailed(C, Some(P))` and `ScopeRuntime.scope` fails with `CleanupFailed(C, Some(P))`

### Requirement: R610 Ask termination before cleanup and mailbox-closed status

When actor processing ends, the mailbox SHALL commit `ProcessingEnded` before descendant teardown and actor cleanup start so active, queued, blocked-on-full-mailbox, and subsequent `ask` callers wake immediately with `ActorError.Failed(cause)` or `ActorError.Closed` while plain `send` reports `ActorError.Closed`. When a receive actor ends on an unhandled closed mailbox, `status` SHALL report `ActorStatus.Ended(ActorEnd.MailboxClosed)`.

#### Scenario: @j214.ownership @R610 Ask blocked on full mailbox observes actor failure

- **WHEN** a capacity-1 actor has one message in flight, one queued, and an `ask` suspended waiting for mailbox space when the handler fails with `Boom` while cleanup is gated
- **THEN** active, queued, and blocked asks wake with `ActorError.Failed(Boom)` before cleanup completes

#### Scenario: @j214.ownership @R610 Ask to already failed actor observes failure

- **WHEN** an actor has terminated due to handler error `Boom` and a caller invokes `ask`
- **THEN** `ask` fails with `ActorError.Failed(Boom)` while `trySend` reports `Admission.Closed`

#### Scenario: @j214.parity @R610 Receive mailbox-closed status

- **WHEN** a receive actor encounters a closed mailbox with no `onClosed` fallback and ends
- **THEN** `join` reports `ReceiveEnd.MailboxClosed` and `status` reports `ActorStatus.Ended(ActorEnd.MailboxClosed)`

### Requirement: R611 Pinned core admission, self-messaging, and request parity

`moon-lander-actors` SHALL provide explicit named public TCK verification for every pinned core state-actor, mailbox-admission, self-reenqueue, and request-reply scenario across JVM, Scala.js, and Scala Native so all pinned behavioral scenarios are directly traceable by source name.

#### Scenario: @j214.parity @R611 Counter with default settings

- **WHEN** a scope starts an anonymous counter with default mailbox policy, sends increments, and asks for the total
- **THEN** the total matches the admitted increments without naming or directory configuration

#### Scenario: @j214.parity @R611 Wrong message type

- **WHEN** consumer code sends an unrelated message type to a typed `ActorRef[CounterMessage]`
- **THEN** the Scala compiler rejects the call

#### Scenario: @j214.parity @R611 Concurrent producers

- **WHEN** multiple concurrent producers send increments to one state actor
- **THEN** the final state reflects every admitted increment in serialized order without lost updates

#### Scenario: @j214.parity @R611 Independent actors

- **WHEN** one actor suspends in its handler while a second actor receives requests
- **THEN** the second actor answers without waiting for the first actor

#### Scenario: @j214.parity @R611 Full mailbox

- **WHEN** a bounded capacity-1 actor has one message in flight and one queued
- **THEN** a waiting `send` suspends until space opens and `trySend` reports `Admission.Full`

#### Scenario: @j214.parity @R611 Non-matches still occupy capacity

- **WHEN** a selective receive skips a queued message in a capacity-1 mailbox
- **THEN** the skipped message stays counted toward capacity and a second `trySend` reports `Admission.Full`

#### Scenario: @j214.parity @R611 Unbounded opt-in

- **WHEN** an actor starts with `MailboxPolicy.Unbounded`
- **THEN** burst `trySend` calls above the default 128 bound succeed with `Admission.Accepted`

#### Scenario: @j214.parity @R611 Cancel a blocked producer

- **WHEN** a producer waiting on a full bounded mailbox is cancelled before space opens
- **THEN** no message is admitted for the cancelled producer and queued count stays unchanged

#### Scenario: @j214.parity @R611 Cancel after admission

- **WHEN** a producer cancels after `send` has already admitted its message
- **THEN** the admitted message remains queued and is processed by the actor

#### Scenario: @j214.parity @R611 Non-waiting send on full and closed

- **WHEN** a caller invokes `trySend` on a full live mailbox and then on a closed mailbox
- **THEN** `trySend` returns `Admission.Full` and `Admission.Closed` respectively without suspending

#### Scenario: @j214.parity @R611 Reenqueue keeps FIFO order

- **WHEN** a handler calls `context.reenqueue` while another message is already queued
- **THEN** the previously queued message runs before the reenqueued message in FIFO order

#### Scenario: @j214.parity @R611 Full self mailbox

- **WHEN** a handler calls `context.reenqueue` while its bounded mailbox is already full
- **THEN** `reenqueue` returns `Admission.Full` immediately without deadlocking

#### Scenario: @j214.parity @R611 Concurrent requests

- **WHEN** several callers concurrently `ask` one actor with distinct inputs
- **THEN** each caller receives its own matching reply

#### Scenario: @j214.parity @R611 Duplicate or late reply

- **WHEN** a handler sends a second reply on the same `Reply[A]` or replies after the ask expired
- **THEN** the first delivered reply returns `ReplyOutcome.Delivered` and duplicate or late sends return `ReplyOutcome.Expired`

#### Scenario: @j214.parity @R611 Different replies in one protocol

- **WHEN** one protocol enum carries request cases with different `Reply[A]` types (`Int` and `String`)
- **THEN** each `ask` returns its statically typed reply without casts

#### Scenario: @j214.parity @R611 Admission consumes the deadline

- **WHEN** an `ask` waits on a full bounded mailbox under a finite `WaitPolicy.Within(limit)`
- **THEN** time spent waiting for admission counts toward `limit` and expires with `ActorError.TimedOut(limit)`

#### Scenario: @j214.parity @R611 Actor fails before replying

- **WHEN** an actor fails before answering an in-flight or queued `ask`
- **THEN** every affected caller fails with `ActorError.Failed(cause)`

#### Scenario: @j214.parity @R611 Cancel a caller

- **WHEN** a caller's `ask` fiber is cancelled after admission while the handler is running
- **THEN** the admitted handler finishes its state change, its late reply returns `ReplyOutcome.Expired`, and the actor keeps running

#### Scenario: @j214.parity @R611 Explicit indefinite wait

- **WHEN** an `ask` uses `WaitPolicy.UntilStopped` against an actor that closes or stops without replying
- **THEN** the ask does not time out and wakes with `ActorError.Closed` when processing ends

### Requirement: R612 Pinned shutdown, policy, and target matrix parity

`moon-lander-actors` SHALL provide explicit named public TCK verification for every pinned shutdown, drain, cancel, join, checked-policy, and cross-target matrix scenario on JVM, Scala.js, and Scala Native so `actors` satisfies all parity rules.

#### Scenario: @j214.parity @R612 Close with work in flight

- **WHEN** message A is in flight, B and C are queued, and the owner calls `close`
- **THEN** `close` returns `Present(Vector(B, C))` immediately without waiting for A, rejects new sends, allows A to reply, and `join` waits for A and cleanup

#### Scenario: @j214.parity @R612 Repeated close

- **WHEN** two callers invoke `close` on the same actor
- **THEN** only the first receives the pending-message snapshot, the second receives `Absent`, and cleanup runs once

#### Scenario: @j214.parity @R612 Drain processes admitted work

- **WHEN** an actor has A in flight and B queued and the owner calls `drain`
- **THEN** both A and B execute, later sends report `Admission.Closed`, and `drain` returns after cleanup

#### Scenario: @j214.parity @R612 Cancel during a wait

- **WHEN** an actor is cancelled while its handler suspends on an async wait with another `ask` queued
- **THEN** the handler is cancelled, queued work does not run, the queued `ask` wakes with `ActorError.Closed`, and `status` ends `Cancelled`

#### Scenario: @j214.parity @R612 Independent joiners

- **WHEN** two callers join one actor and one joiner is cancelled before the actor finishes
- **THEN** the actor keeps running and the remaining joiner receives the terminal result

#### Scenario: @j214.parity @R612 Capacity and count boundaries

- **WHEN** callers construct `MailboxCapacity` and `MessageCount` with `0`, `-1`, `1`, and `Int.MaxValue`
- **THEN** `0` and `-1` fail with typed input diagnostics while `1` and `Int.MaxValue` succeed

#### Scenario: @j214.parity @R612 Runtime acceptance matrix

- **WHEN** the actor verification gate runs across JVM, Scala.js, and Scala Native
- **THEN** all three targets pass nonzero `actors` and `actorsTck` `testFull` counts, and MoonBit-only `wasm-gc` scenarios are documented as excluded in `PORTING.md` and `openspec/port.yaml`
