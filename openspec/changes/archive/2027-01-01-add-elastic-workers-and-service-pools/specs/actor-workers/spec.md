## ADDED Requirements

### Requirement: R613 Supervised session lifetimes and restart windows

WHEN a managed pool runs a slot, a pure supervisor SHALL initialize sessions within `callTimeout`, enforce `callTimeout`, `idleTimeout`, and `stopGrace` (closing, killing, and awaiting exit), and apply `RestartPolicy` and sliding-window `RestartBudget`. `Temporary` SHALL return to `Idle` on every failure; `Permanent` and `Transient` SHALL enter `Backoff` while budget remains and `Escalated` until the oldest failure ages out.

#### Scenario: @j215.supervise @R613 An exit arrives before the final reply
- **WHEN** a managed session exits during an active call and its adapter still returns a valid buffered reply
- **THEN** the active caller receives that reply, the slot records the unexpected exit against its restart budget, and the next call starts a fresh session after backoff (or immediately returns to `Idle` under `Temporary`)

#### Scenario: @j215.supervise @R613 Restart window
- **WHEN** a `Transient` or `Permanent` slot exhausts its restart budget within the sliding window and the oldest failure subsequently leaves the window
- **THEN** the slot enters `Backoff` while budget remains, refuses calls with `RestartBudgetExhausted` once the window is full, and starts a fresh session on demand once the oldest failure ages out

#### Scenario: @j215.supervise @R613 Unexpected idle exit consumes restart budget
- **WHEN** a ready session exits unexpectedly without an active call
- **THEN** the slot supervisor records the unexpected exit, returns to `Idle` under `Temporary` or applies backoff under `Transient`/`Permanent`, and escalates to `RestartBudgetExhausted` once the sliding window limit is reached

#### Scenario: @j215.supervise @R613 Temporary startup failure does not retry
- **WHEN** a `Temporary` slot fails session initialization
- **THEN** the slot returns to `Idle` and the pool fails only the waiting call attributed to that startup without retrying or consuming another slot's work

#### Scenario: @j215.supervise @R613 Handshake timeout bounds initialization
- **WHEN** a session initialization does not finish within `WorkerSpec.callTimeout`
- **THEN** the slot tears down the incomplete session, records one startup failure against its restart policy and budget, and fails the attributed waiting call

#### Scenario: @j215.supervise @R613 Graceful stop falls back to kill after stop grace
- **WHEN** a retiring or stopping session does not exit after graceful close within `stopGrace`
- **THEN** the pool invokes `kill` and awaits final exit before releasing capacity or completing shutdown

### Requirement: R614 Elastic pool supervision

WHEN a consumer selects `PoolSizing.Elastic`, one serialized supervisor SHALL own membership within 1 through 64 slots and positive `threshold`, `cooldown`, and `idle` limits. The pool SHALL start at `minimum`, allow one resize at a time, publish candidates only after initialization while demand holds, clean up failed candidates under their restart budgets, and retire idle slots above `minimum` after full exit while preserving logical-slot inactivity across session retirement.

#### Scenario: @j215.policy @R614 Invalid limits
- **WHEN** the minimum is zero, the maximum exceeds 64, the minimum exceeds the maximum, or a policy duration is nonpositive
- **THEN** construction fails with a typed error before any actor or session starts

#### Scenario: @j215.elastic @R614 Sustained independent demand
- **WHEN** two keys contend at the wait threshold, a candidate slot can separate them, the cooldown has elapsed, and capacity is available below the maximum
- **THEN** the supervisor reserves one slot and publishes it in the next membership revision only after initialization succeeds

#### Scenario: @j215.elastic @R614 No useful growth
- **WHEN** only one key is busy in a keyed pool, pressure clears before the threshold, the cooldown is active, or the pool is at its maximum
- **THEN** the supervisor starts no additional slot

#### Scenario: @j215.elastic @R614 Failed growth
- **WHEN** a candidate slot fails initialization and a stale readiness event arrives
- **THEN** the previous membership continues serving unchanged, the failed candidate is cleaned up, and its restart budget and backoff still apply

#### Scenario: @j215.supervise @R614 Idle capacity
- **WHEN** a logical slot has no pending or active work for the elastic idle interval after the cooldown (including after its underlying session retired earlier via `WorkerSpec.idleTimeout`)
- **THEN** the supervisor removes it only while membership count exceeds the minimum and awaits full session exit before reusing that slot

#### Scenario: @j215.elastic @R614 Cold slot contention separates keys
- **WHEN** a keyed elastic pool has a slot still initializing for one key and a second separable key waits through the growth threshold
- **THEN** the supervisor grows a candidate slot and whichever key is won by that initialized candidate under rendezvous placement executes without waiting for the original slot's initialization

### Requirement: R615 Rendezvous placement

A keyed elastic pool and public `Membership` snapshot SHALL select the logical `SlotId` (`0..63`) with the greatest unsigned 64-bit SplitMix64 rendezvous score of a typed `KeyHash` and stable `SlotId`, using the lowest `SlotId` on a tie. Placement SHALL be independent of slot supply order and session restarts, and `Membership` construction SHALL reject empty or duplicate slot sets. Fixed keyed pools SHALL select `PoolSize.slot(hash.bits)`.

#### Scenario: @j215.rendezvous @R615 Addition and removal
- **WHEN** a member joins and then leaves a stable membership set
- **THEN** only keys won by the joining member change owner on addition and all keys return to their original owner after removal

#### Scenario: @j215.rendezvous @R615 Portable selection
- **WHEN** the same `KeyHash` values and slot IDs are supplied in different orders on JVM, Scala.js, and Scala Native
- **THEN** every target selects the exact same slot, including on an equal-score tie and when the winning score has bit 63 set

#### Scenario: @j215.policy @R615 Invalid slot and membership snapshot rejected
- **WHEN** a caller constructs a `SlotId` outside `0..63` or a `Membership` that is empty or contains duplicate slot IDs
- **THEN** construction fails with `ElasticPolicyError.InvalidSlot`, `EmptyMembership`, or `DuplicateSlot`

### Requirement: R616 Safe membership changes

During a resize, a keyed managed pool SHALL keep at most one active dispatch owner per key, preserve priority, FIFO order per tier, and cancellation of waiting calls, and never replay an active call. Stale submissions targeting a superseded revision SHALL re-lookup only when unadmitted, and shutdown overlapping resize SHALL close admission, atomically settle all waiting and active callers once with `Stopping`, reap all sessions, and stay closed.

#### Scenario: @j215.handoff @R616 Work in flight
- **WHEN** a key moves to a joining slot while one call for that key is active on the original slot, interactive and batch calls wait, and one waiting call is cancelled
- **THEN** the active call settles on its original slot before the new slot dispatches the remaining calls in priority and FIFO order exactly once and never dispatches the cancelled call

#### Scenario: @j215.handoff @R616 Stale submission
- **WHEN** a caller submits or a reservation targets a superseded membership revision during a handoff
- **THEN** the pool permits a fresh owner lookup only if the previous slot did not admit the call

#### Scenario: @j215.stop @R616 Stop during resize
- **WHEN** shutdown overlaps candidate startup, membership handoff, an active invocation, or idle retirement
- **THEN** admission closes immediately, all waiting and active callers settle once with `Stopping` (never overwritten by a late reply), every live, joining, and retiring session is reaped, and no late event can reopen the pool

### Requirement: R617 Managed first-available credits and independent growth

WHEN a `ManagedPool` uses `DispatchPolicy.FirstAvailable`, it SHALL hold independent calls in one shared priority queue and reserve the oldest valid single-use ready credit per idle period. Duplicate, already-consumed, or stale-generation offers SHALL be ignored without triggering reassignment, active cancellation or retirement SHALL withhold credit, a fresh reservation definitely refused before invocation SHALL retain its place and deadline, and all-busy demand SHALL trigger elastic growth.

#### Scenario: @j215.supervise @R617 No credit during cancellation or retirement
- **WHEN** an active caller cancels while the worker keeps running or an idle slot begins retiring
- **THEN** neither slot offers a ready credit or receives a new call in that state

#### Scenario: @j215.supervise @R617 Duplicate and late offers
- **WHEN** an already-consumed credit, a duplicate reservation command, or an offer from a superseded session generation arrives
- **THEN** the pool ignores it, dispatches no extra call, and never emits a false refusal or replay

#### Scenario: @j215.handoff @R617 Lost reservation
- **WHEN** a slot definitely refuses a fresh unconsumed reservation before invocation begins
- **THEN** the call retains its original queue position and deadline and only that definite refusal allows another slot assignment

#### Scenario: @j215.elastic @R617 Independent growth
- **WHEN** independent work waits through the growth threshold with all member slots busy, cooldown complete, and capacity below the maximum
- **THEN** the supervisor reserves one additional slot without requiring distinct keys

### Requirement: R618 Managed bounded admission and deadlines across handoff

Every `ManagedPool` SHALL enforce positive pool-wide `QueueLimits` for pending calls and blocked producers, counting each waiting caller once through handoff, rejecting excess waiters with `Overloaded`, and promoting waiters in FIFO order. WHEN a caller supplies `WaitUntil` or a `Clock.Deadline`, the pool SHALL treat it as the single authority across admission, startup, handoff, and execution, distinguishing `Admission`, `Queued`, and `Execution` expiry without starting expired work.

#### Scenario: @j215.policy @R618 Work limit reached
- **WHEN** the pending limit is full and a producer selects `AdmissionPolicy.Reject`
- **THEN** the producer receives `ManagedPoolError.Overloaded` immediately without adding work or blocking control transitions

#### Scenario: @j215.policy @R618 Bounded producers and FIFO promotion
- **WHEN** suspended producers fill the waiter limit, another producer attempts to wait, one waiter cancels, and capacity opens
- **THEN** the excess producer receives `ManagedPoolError.Overloaded`, the cancelled waiter frees its place once, and remaining waiters promote in arrival order without barging

#### Scenario: @j215.policy @R618 Admission cutoff and post-promotion deadline
- **WHEN** either `WaitUntil` or the request deadline expires before admission, or a waiter promotes before `WaitUntil` expires
- **THEN** pre-admission expiry reports `Expired(ExpiryPhase.Admission)` without entering the queue, and after promotion only the original request deadline governs (`Expired(ExpiryPhase.Queued)` before invocation)

#### Scenario: @j215.supervise @R618 Expiry during startup leaves initialization reusable
- **WHEN** a caller expires while a cold slot is still initializing and the handshake subsequently succeeds
- **THEN** the expired call receives `Expired(ExpiryPhase.Queued)` without starting, spends no restart budget, and a subsequent call reuses the initialized session

#### Scenario: @j215.handoff @R618 Deadline at dispatch and during transfer
- **WHEN** a queued job reaches its exact deadline at dispatch or during a change of owner
- **THEN** neither the old nor the new slot invokes the job, the caller receives `Expired(ExpiryPhase.Queued)`, the next waiting producer advances, and no worker restart budget is consumed

#### Scenario: @j215.supervise @R618 Deadline during execution
- **WHEN** an active job starts with less remaining deadline than `WorkerSpec.callTimeout` and exceeds its remaining deadline (including simultaneous reply)
- **THEN** the pool reports `Expired(ExpiryPhase.Execution)`, retires the session without replay, and keeps other slots usable

#### Scenario: @j215.stop @R618 Shutdown at capacity
- **WHEN** the pool shuts down with producers blocked at the waiter limit and work queued or in handoff
- **THEN** every waiting caller receives `ManagedPoolError.Stopping` once and both pending and waiting counts return to zero

### Requirement: R619 Named service pools

`moon-lander-actors` SHALL provide a checked, case-sensitive `ServiceName` smart constructor (1..128 ASCII chars: letter first, then letters, digits, `_`, `-`, or `.`) and an immutable `ServiceDirectory[Q, A]` mapping unique names to distinct `ManagedPool[Q, A]` instances. Invalid names, duplicate names, aliased pools, or unknown services SHALL fail immediately with typed errors before touching any pool, and saturating one service SHALL never affect another.

#### Scenario: @j215.directory @R619 Independent service isolation
- **WHEN** `analysis` and `indexing` services are registered with distinct pools in a `ServiceDirectory` and `analysis` is saturated to its pending limit
- **THEN** calls targeting `indexing` continue dispatching immediately without sharing admission limits, queues, or slots with `analysis`

#### Scenario: @j215.directory @R619 Unknown service rejected
- **WHEN** a caller parses an invalid service name string or dispatches to an unregistered `ServiceName`
- **THEN** parsing fails with `InvalidServiceName` or dispatch fails immediately with `ServiceCallError.UnknownService` before any pool mailbox receives work

#### Scenario: @j215.directory @R619 Duplicate service name or aliased pool rejected
- **WHEN** a caller constructs a `ServiceDirectory` with two entries sharing the same `ServiceName` or two distinct `ServiceName`s pointing to the same `ManagedPool` instance
- **THEN** construction fails with `ServiceError.DuplicateService` or `ServiceError.DuplicatePool`

#### Scenario: @j215.stop @R619 Directory shutdown closes every registered pool
- **WHEN** `ServiceDirectory.shutdown` runs
- **THEN** every registered `ManagedPool` shuts down cleanly and subsequent calls fail with `ServiceCallError.Pool(ManagedPoolError.Stopping)`
