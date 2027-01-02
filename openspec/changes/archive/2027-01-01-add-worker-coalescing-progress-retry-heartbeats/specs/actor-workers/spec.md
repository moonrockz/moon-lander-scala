## MODIFIED Requirements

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

## ADDED Requirements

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

By default, `ManagedPool`, `ProgressivePool`, and `ServiceDirectory` calls SHALL use `RetryPolicy.NoRetry` and SHALL never replay active work. WHEN a caller supplies `RetryPolicy.Idempotent(budget, retryable)` via `callWithRetry` with a checked `RetryBudget` (`RetryCount >= 1`, non-empty backoff), the pool SHALL retry only typed retryable failures (never worker panics) within the budget and remaining `Clock.Deadline`, stopping on shutdown or cancellation.

#### Scenario: @j216.retry @R622 Default policy never replays
- **WHEN** an active call fails under the default `RetryPolicy.NoRetry`
- **THEN** the pool fails the caller immediately without re-invoking the request

#### Scenario: @j216.retry @R622 Opt-in retry respects deadline and budget
- **WHEN** an idempotent call with a two-retry budget hits one transient failure and succeeds on the second attempt before the absolute request deadline, or fails persistently across every retry
- **THEN** the recovering call receives the second attempt's result with no third attempt, and a persistently failing call executes exactly `maxRetries + 1` attempts before returning the final error

#### Scenario: @j216.retry @R622 Non-retryable failure stops immediately
- **WHEN** an idempotent call fails with an error classified non-retryable
- **THEN** the pool returns that failure immediately without sleeping or spending the remaining retry budget

#### Scenario: @j216.retry @R622 Worker panics never enter the retry classifier
- **WHEN** a session acquisition, initialization, or invocation raises a defect via `Abort.panic` under `RetryPolicy.Idempotent`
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
