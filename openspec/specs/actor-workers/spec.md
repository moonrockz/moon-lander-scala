# actor-workers Specification

## Purpose

Distribute independent jobs over fixed typed local destinations with isolated in-memory worker sessions.

## Requirements

### Requirement: R100 Fixed routing

When routing over one through 64 members, a router or fixed pool SHALL select in member order per attempt or by unsigned 64-bit hash modulo size. The router SHALL preserve the selected reference’s admission result without fallback.

#### Scenario: @j23.route @R100 Fixed routing
- **WHEN** a selected worker is full
- **THEN** the rejected attempt advances round robin without redirecting the message

#### Scenario: @j23.route @R100 Independent calls
- **WHEN** three round robin attempts target two actors
- **THEN** the targets are the first, second, and first actors in order

#### Scenario: @j23.route @R100 Backpressure
- **WHEN** a keyed nonblocking send selects a full actor
- **THEN** the caller sees `Admission.Full` and no other member gets the message

### Requirement: R101 Priority and admission

When jobs wait on a slot, the pool SHALL select interactive before batch and FIFO within each tier, enforce a checked pending bound and remove cancelled waiting jobs without disturbing the active job.

#### Scenario: @j23.route @R101 Priority and admission
- **WHEN** two batches and an interactive call wait and the first batch is cancelled
- **THEN** the interactive call runs before the remaining batch

#### Scenario: @j23.route @R101 A short read arrives during a long build
- **WHEN** a build runs, two batch jobs wait, and an interactive read arrives before the first waiting job is cancelled
- **THEN** the build finishes, the read runs next, and only the second batch job follows

### Requirement: R102 Independent sessions

When a slot receives work, it SHALL initialize its own session on demand, run one invocation at a time and retire failed sessions without replay. Other slots SHALL remain usable. Shutdown SHALL reject new work, release pending callers and stop sessions.

#### Scenario: @j23.route @R102 Independent sessions
- **WHEN** one warm worker fails
- **THEN** another warm worker serves a call without restarting

#### Scenario: @j23.route @R102 One session fails
- **WHEN** a call in the first of two warm slots fails at the transport boundary
- **THEN** only that slot loses its session and the second slot serves its next call without another initialization

#### Scenario: @j23.stop @R102 Closed pool
- **WHEN** a caller submits after shutdown
- **THEN** the caller receives a stopping error without waiting for a worker

#### Scenario: @j23.route @R102 In-memory worker
- **WHEN** a consumer supplies an in-memory doubling worker and sends 21
- **THEN** the caller receives 42 without process I/O

### Requirement: R103 Worker deadlines

When a worker has a request deadline, the pool SHALL include queuing and initialization, release queued callers at expiry even on busy slots, give deadline expiry precedence over simultaneous replies, distinguish expiry before invocation from execution timeout and retire an interrupted session.

#### Scenario: @j23.stop @R103 Worker deadlines
- **WHEN** an active job waits past its deadline
- **THEN** its caller sees execution timeout and a later job uses a fresh session

#### Scenario: @j23.stop @R103 A worker times out
- **WHEN** a worker exceeds its call deadline
- **THEN** the caller receives a timeout, the session is killed, and other slots can continue

### Requirement: R550 Dispatch to available sessions

When independent calls reach a fixed first-available pool, the pool SHALL initialize sessions on demand, assign each invocation once to the oldest ready session, and select interactive before batch in FIFO order within each tier. Only initialized idle sessions SHALL be eligible, once per idle period.

#### Scenario: @j28.claim @R550 Cold start and variable job duration
- **WHEN** two independent jobs reach a cold two-slot pool and a third arrives while both workers are busy
- **THEN** both sessions start on demand and the first one to finish takes the third job

#### Scenario: @j28.claim @R550 Shared queue priority
- **WHEN** two batches wait and an interactive job arrives before the next dispatch
- **THEN** the interactive job runs next and both batches retain their order

### Requirement: R551 Bounded admission

When a producer submits work, the first-available pool SHALL enforce separate positive pool-wide limits for pending calls and blocked producers. Each admitted call SHALL consume one place until dispatch or removal, including startup. At capacity the pool SHALL return Busy for Reject or excess producers and promote Suspend and WaitUntil producers in arrival order as places open.

#### Scenario: @j28.admit @R551 Bounded producers
- **WHEN** the queue is full and a suspended producer fills the last waiter place
- **THEN** a rejecting producer and another would-be waiter both receive Busy and the first waiter advances when a place opens

### Requirement: R552 Admission and request deadlines

When either cutoff is reached before admission, including both together, the first-available pool SHALL report AdmissionTimedOut. After admission only the original request deadline SHALL govern, with Expired before invocation and TimedOut during execution, including a simultaneous reply. Initialization SHALL remain available to subsequent work when its original caller expires. Expired work SHALL never start and timed-out work SHALL retire its session without replay.

#### Scenario: @j28.expire @R552 Admission expires first
- **WHEN** a producer reaches its WaitUntil limit while capacity remains full and the request deadline is later
- **THEN** the producer receives AdmissionTimedOut without entering the queue

### Requirement: R553 Cancellation and shutdown at capacity

When a caller cancels, the pool SHALL remove waiting work or detach from active work until it finishes. On failure the pool SHALL retire without replay and fail only the invoking caller or, for startup, the first live pending call in priority order if present. On shutdown it SHALL seal admission, settle outstanding calls with Stopping once, recover capacity and await cleanup.

#### Scenario: @j28.stop @R553 Shutdown at capacity
- **WHEN** a pool closes with active, pending and blocked callers
- **THEN** each receives Stopping, both waiting counts reach zero and no session is released twice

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

#### Scenario: @j215.handoff @R618 Deadline during transfer
- **WHEN** a queued job reaches its deadline during a change of owner
- **THEN** neither owner invokes the job and the expiry consumes no worker restart budget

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

### Requirement: R620 Optional coalescing of waiting reads

WHEN a consumer opts into a coalescing predicate, the pool SHALL share one invocation only for unstarted reads with equal priority, equal logical routing ownership and key (for keyed pools), and a true predicate result. The consumer predicate SHALL establish full interchangeability (including permissions, freshness, and payload). Each caller SHALL retain its own pending permit, `Clock.Deadline`, and cancellation. By default, calls SHALL remain separate.

#### Scenario: @j216.coalesce @R620 Independent recipients
- **WHEN** two equivalent reads wait behind an active call on a coalescing pool and one caller expires before dispatch
- **THEN** the expired caller receives `Expired(ExpiryPhase.Queued)`, its permit is released immediately, and only the remaining caller receives the result of one worker invocation

#### Scenario: @j216.coalesce @R620 All callers leave
- **WHEN** the last waiting recipient of a coalesced queued read cancels before dispatch
- **THEN** the pool releases all pending permits for that read, removes the empty work item, and no worker invokes it

#### Scenario: @j216.coalesce @R620 Different context
- **WHEN** two reads have different freshness or authorization keys rejected by the consumer predicate, different priorities, different routing keys (including hash collisions), or one has already started executing
- **THEN** they do not share an invocation and each executes separately (and default pools without coalescing never coalesce)

#### Scenario: @j216.coalesce @R620 Shared execution deadline and orphan teardown
- **WHEN** two coalesced recipients start one shared invocation with different deadlines
- **THEN** a shorter-deadline recipient expiring leaves a surviving recipient and session healthy, and if an expiry leaves zero live recipients (whether cancellation preceded expiry or expiry preceded cancellation) the pool retires the orphaned session with `ForcedKill` and key fencing

### Requirement: R621 Progressive partial replies

`ProgressiveSession[Q, P, A]` and `ProgressivePool[Q, P, A]` SHALL emit zero or more typed partial updates `P` during an active call before returning the final reply `A`, preserving all `ManagedPool` sizing, admission, deadline, and retry guarantees. Existing `ManagedSession` constructors SHALL remain unchanged. Late partial updates after an attempt's terminal transition (reply, timeout, cancellation, natural exit, or teardown) SHALL be dropped.

#### Scenario: @j216.progress @R621 Ordered partial progress before completion
- **WHEN** a long-running progressive call emits two partial updates and then returns a final reply
- **THEN** the caller's progress sink receives both updates in emission order strictly before the final reply settles

#### Scenario: @j216.progress @R621 Late partial update after timeout
- **WHEN** a progressive call times out or cancels and the retiring session emits one more buffered partial update
- **THEN** the late update is dropped without invoking the callback and the caller sees only the timeout or cancellation error

#### Scenario: @j216.progress @R621 Retry attempts suppress post-terminal updates from earlier attempts
- **WHEN** an idempotent progressive call emits a live update on attempt one, fails, and succeeds on attempt two while the retiring attempt-one session emits a late buffered update
- **THEN** the live attempt-one update remains observable, the late post-terminal attempt-one update is dropped, and attempt two's partial updates arrive in emission order before the final reply

### Requirement: R622 Opt-in idempotent retry policy

By default, `ManagedPool`, `ProgressivePool`, and `ServiceDirectory` calls SHALL use `WorkerRetryPolicy.NoRetry` and SHALL never replay active work. WHEN a caller supplies `WorkerRetryPolicy.Idempotent(budget, retryable)` via `callWithRetry` with a checked `RetryBudget` (`RetryCount >= 1`, non-empty backoff), the pool SHALL retry only typed retryable failures (never worker panics) within the budget and remaining `Clock.Deadline`, stopping on shutdown or cancellation.

#### Scenario: @j216.retry @R622 Default policy never replays
- **WHEN** an active call fails under the default `WorkerRetryPolicy.NoRetry`
- **THEN** the pool fails the caller immediately without re-invoking the request

#### Scenario: @j216.retry @R622 Opt-in retry respects deadline and budget
- **WHEN** an idempotent call with a two-retry budget hits one transient failure and succeeds on the second attempt before the absolute request deadline, or fails persistently across every retry
- **THEN** the recovering call receives the second attempt's result with no third attempt, and a persistently failing call executes exactly `maxRetries + 1` attempts before returning the final error

#### Scenario: @j216.retry @R622 Non-retryable failure stops immediately
- **WHEN** an idempotent call fails with an error classified non-retryable
- **THEN** the pool returns that failure immediately without sleeping or spending the remaining retry budget

#### Scenario: @j216.retry @R622 Worker panics never enter the retry classifier
- **WHEN** a session acquisition, initialization, or invocation raises a defect via `Abort.panic` under `WorkerRetryPolicy.Idempotent`
- **THEN** the pool tears down the session, charges the slot supervisor, and propagates the panic immediately without invoking the retry classifier

#### Scenario: @j216.retry @R622 Retry backoff stops on deadline expiry, cancellation, or shutdown seal
- **WHEN** a retry backoff target meets or exceeds the remaining absolute deadline, or the pool seals admission for shutdown (even while a session exit is gated), or the caller interrupts during backoff
- **THEN** no further attempt starts and backoff terminates immediately without leaking alarms

#### Scenario: @j216.retry @R622 Invalid retry budget rejected before dispatch
- **WHEN** a caller constructs a `RetryCount` less than 1 or a `RetryBudget` with an empty backoff schedule
- **THEN** construction fails with `RetryError.NonPositiveMaxRetries` or `RetryError.EmptyRetryBackoff`

### Requirement: R623 Optional session heartbeat probe

`WorkerSpec.default` SHALL keep heartbeat probes disabled (`heartbeat = None`). WHEN a consumer supplies a checked `HeartbeatSpec` (positive `interval` and `MissedProbeLimit`) with a session probe hook, the slot supervisor SHALL probe only idle `Ready` sessions (never overlapping `Busy` invocations), reset the missed count on `HeartbeatOk` or `CallArrived`, kill the session before publishing `UnexpectedExit` after `maxMissed` misses, and apply `RestartPolicy` and `RestartBudget`.

#### Scenario: @j216.heartbeat @R623 Default local sessions send no probes
- **WHEN** a pool uses `WorkerSpec.default` (or a session without a probe hook)
- **THEN** no heartbeat timer is armed, `HeartbeatMissed` is ignored by the supervisor, and active calls are bounded only by `callTimeout` and the request deadline

#### Scenario: @j216.heartbeat @R623 Missed remote heartbeats trigger supervised recovery
- **WHEN** an idle session configured with a `HeartbeatSpec` of `maxMissed = 2` misses two consecutive probes (failure or probe timeout)
- **THEN** the slot supervisor invokes `session.kill` before emitting `WorkerEvent.UnexpectedExit`, records one failure against its `RestartPolicy` and `RestartBudget` (returning to `Idle` under `Temporary`, entering `Backoff` while budget remains, or `Escalated` until the oldest failure ages out), and starts a replacement on subsequent eligible demand

#### Scenario: @j216.heartbeat @R623 Successful probe resets missed counter and invalid config is rejected
- **WHEN** one probe misses and the next probe succeeds (`HeartbeatOk`), or a caller supplies a non-positive `MissedProbeLimit`
- **THEN** the missed counter resets to zero without killing the session, and `MissedProbeLimit.of(n)` with `n <= 0` fails with `HeartbeatConfigError.NonPositiveMaxMissed(n)`
