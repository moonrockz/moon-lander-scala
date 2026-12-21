# Design

## Context

A board refresh starts with a scheduled message. The handler obtains independent
workspace results from a pool and presents them in stable order. Runtime observations
stay separate from application messages. The pin supplies behavior and case examples.

## Goals / Non-Goals

Keep the J2.2 ActorRuntime source compatible. Use Scala 3 typed composition without
runtime discovery, proxies or reflection. Limit the worker binding to local fixed
slots and cooperative Kyo sessions. No network, process adapter, elastic resizing,
remote heartbeat, progressive replies, retry, coalescing, service directory or
GraalVM Native Image qualification. Keep the shared qualification files unchanged.

## Decisions

### API-1. Typed public boundaries (Owner)

A separate ActorPlatform extends ActorRuntime. Applications select Actors or a
compatible implementation. New factories expose only typed interfaces and immutable
reports. The Foundatio lineage motivates compile-time binding. A protocol enum and
ordinary typed functions suffice here, without scanning for handlers.

```scala
opaque type FanOutLimit = Int
opaque type BranchId = String
enum CompletionPolicy:
  case All, FirstSuccessful, BestEffort
  case Quorum(count: QuorumCount)
final case class Branch[Q](id: BranchId, payload: Q)
def gather[Q,E,A](branches: Vector[Branch[Q]], limit: FanOutLimit,
    policy: CompletionPolicy, deadline: Option[Clock.Deadline])(
    invoke: (Branch[Q], Option[Clock.Deadline]) => Result[E,A] < Async
): GatherReport[E,A] < (Async & Abort[CoordinationError])
def call(request: Q, priority: CallPriority, deadline: Option[Clock.Deadline]):
    A < (Async & Abort[WorkerError])
```

### COORD-1. Single decision maker (Call)

Validate before launch. Bound active fibers and use a Kyo completion channel with
one consumer. Replenish one slot per completion until the policy settles. Check
monotonic time left at invocation and outcome publication. Zero time left wins
against a simultaneous success. Arm a deadline signal for work that never returns.
Use Scope to interrupt remaining work. On external interruption the Kyo scope can
continue draining after the caller joins. Observe each release separately in tests. Preserve typed failures and isolate thrown
defects. Record outcomes by input index and fold in order. Avoid a barrier that
would force a quorum to wait for all branches. O(n) storage and one pass to reduce.

### EVENT-1. Explicit observation (Call)

Bind a runtime to a selected channel. Offer to bounded, read-only subscriber queues
during serialized mailbox transitions. Count losses per subscriber. Do not invoke
subscriber code under locks. Closure is idempotent and scoped. O(subscribers)
per event, no payload encoding and no global bus. The Scala slice omits Ion/JSON
payloads and implicit child-scope inheritance. Share an explicit runtime instead.

### TIME-1. Scoped and keyed clocks (Call)

Use core TimeLimit, lazy checked delay sequences and Kyo Clock for every wait.
Scope owns ordinary timers. Actor-owned timers use a typed table, fresh generation
identity and mailbox checks on admission and invalidation. Replacement removes
queued stale entries in O(queue size). Retain a fired generation while its tick
is queued, invalidate blocked admissions and preserve unrelated FIFO order. No wall sleeps, custom clock driver or claim
of a global order for simultaneous independent Kyo fibers.

### POOL-1. Fixed sessions (Owner)

Use one serialized consumer per slot, lazy session creation and bounded FIFO tiers.
Each job has a private reply and cancellation state. Retire on failure or execution
timeout. Use the same absolute deadline through waiting, initialization and execution.
A caller can pass the coordinator deadline directly. Check zero time left at dispatch
and publication. A separate alarm releases a queued caller even when a slot is busy. Keep resource acquisition local
and release synchronous. No hard kill, idle retirement, restart windows or backoff
in this binding. Rejection is the bounded admission policy. Routing uses a checked
fixed size and unsigned remainder, without moving work between slots.

### TCK-1. Evidence (Call)

Extend a public ActorPlatform contract on JVM, Scala.js and Scala Native. Exercise
the four policies, order, limits, cancellation, clock boundaries, stale timer removal,
event isolation, routing, session failure and shutdown. Pin interleavings with Kyo
signals. Generate policy laws, run the board through JVM Cucumber and publish the
same journey in Docusaurus. Report local evidence separately from shared cases.

## Risks / Trade-offs

A blocking user function can delay cooperative cancellation. Keep callbacks short.
Bound pending work per slot. Active operations can have external effects before
interruption. No automatic retries or exactly-once external effects are promised.
