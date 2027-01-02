# Design

## Context

`moon-lander-actors` provides supervised fixed/elastic `ManagedPool[Q, A]`, pure `WorkerSupervisor` and `ManagedPoolState`, single-authority `Clock.Deadline` enforcement via `ActorClock` / `ActorTestClock`, `ManagedSession[Q, A]` (with atomic `Fiber.Unsafe.init` in-memory release), and `ServiceDirectory[Q, A]` (`R613`–`R619`). This design completes the four remaining `actor-workers` requirements (`R620`–`R623`) and preserves the eight condensed scenario names on `R100`–`R103` and `R618` so `actor-workers` achieves full 15-requirement / 43-scenario parity with `moonrockz/moon-lander@1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

See `proposal.md` for user-journey motivation and Rule 4 owner decisions, and `specs/actor-workers/spec.md` for normative requirements.

## Goals / Non-Goals

**Goals:**
- Preserve 100% source compatibility for existing external implementations of `ManagedWorkerPlatform`, `ManagedPool`, and existing `ManagedSession` constructors (`J216-A2`).
- Keep pure domain types and state machines (`RetryCount`, `RetryBudget`, `RetryPolicy`, `MissedProbeLimit`, `HeartbeatSpec`, `WorkerSupervisor`, `CoalescedWorkState`, `PartialGate`, `HeartbeatLifecycle`) free of I/O and cross-compiled on JVM, Scala.js, and Scala Native.
- Make every lifecycle impossible to contradict under the State Modelling Gate (phase-indexed work/recipient states, single authoritative settlement/revocation order, owned per-`Ready` heartbeat lifecycle, zero mutable boolean flags).
- Enforce the Plain Type Gate on every public and internal signature (checked successor operations, zero unchecked `Int` helpers, private diagnostic constructors).
- Prove every behavior and hostile edge case with pure laws (first), white-box gated race tests, black-box cross-target TCK contracts, and JVM Cucumber scenarios.

**Non-Goals:**
- Automatic coalescing without explicit opt-in or coalescing across already-running invocations.
- Automatic retries under default `call` (`RetryPolicy.NoRetry`).
- Retrying worker panics/defects (`Abort.panic`).
- Heartbeat probing while a slot is `Busy`.

## Decisions

### API-1. Additive Source-Compatible Trait & Session Extensions (Owner — `J216-A2`)

Existing external classes implementing `ManagedWorkerPlatform` or `ManagedPool` fail to compile (`E231`) if defaulted parameters are added directly to abstract trait methods. We keep all J2.15 abstract signatures and `ManagedSession` constructors untouched and add new capabilities strictly additively:

```scala
trait ManagedPool[Q, A]:
  // Existing abstract signature unchanged:
  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError])

  // Additive retry entry point with concrete default for external implementations:
  def callWithRetry(
      request: Q,
      retry: RetryPolicy,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError]) =
    RetryRunner.runFallback(retry, deadline)(call(request, priority, admission, deadline))

  def metrics: PoolMetrics < Sync
  def shutdown: Unit < Async

trait ManagedWorkerPlatform:
  // Existing abstract signature unchanged:
  def managedPool[Q, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      spec: WorkerSpec = WorkerSpec.default,
      measure: Option[PoolMetrics => Unit] = None,
      observe: Option[WorkerEvent => Unit < Sync] = None
  )(
      driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
  ): ManagedPool[Q, A] < (Scope & Sync)

  // Additive coalescing entry point (overridden by Actors; fallback delegates to managedPool):
  def managedPoolWithCoalescing[Q, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      coalesce: (Q, Q) => Boolean,
      spec: WorkerSpec = WorkerSpec.default,
      measure: Option[PoolMetrics => Unit] = None,
      observe: Option[WorkerEvent => Unit < Sync] = None
  )(
      driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
  ): ManagedPool[Q, A] < (Scope & Sync) =
    managedPool(sizing, dispatch, limits, spec, measure, observe)(driver)

  // Additive concrete default progressive pool delegating to managedPool:
  def progressivePool[Q, P, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      spec: WorkerSpec = WorkerSpec.default,
      measure: Option[PoolMetrics => Unit] = None,
      observe: Option[WorkerEvent => Unit < Sync] = None
  )(
      driver: SlotId => ProgressiveSession[Q, P, A] < (Async & Abort[Throwable])
  ): ProgressivePool[Q, P, A] < (Scope & Sync) =
    ProgressiveWorkers.scoped(this, sizing, dispatch, limits, spec, measure, observe)(driver)
```

- **`ManagedSession` (`J216-A2`):** Keep `ManagedSession.of(initialize, invoke, close, kill, waitExit)` and `ManagedSession.inMemory(invoke, initialize, release)` unchanged. Add an additive immutable method `def withProbe(probe: () => Unit < (Async & Abort[Throwable])): ManagedSession[Q, A]` on `ManagedSession[Q, A]` (and `val probe: Option[() => Unit < (Async & Abort[Throwable])]` defaulting to `None`).
- **`ServiceDirectory`:** Keep `ServiceDirectory.call(name, request, priority, admission, deadline)` unchanged and add `ServiceDirectory.callWithRetry(name, request, retry, priority, admission, deadline)` forwarding to `pool.callWithRetry`.
- **Consumer verification:** Add a compile test in `modules/actors-tck` containing external classes implementing the old 6-param `ManagedWorkerPlatform.managedPool`, old 4-param `ManagedPool.call`, and old `ManagedSession.of` / `inMemory` method values, proving all compile cleanly alongside J2.16.

### COA-1. Phase-Indexed Recipient Ownership & Logical-vs-Physical Routing (`J216-A3`, `J216-A4`, `J216-A5`, `J216-A13`, `J216-A17`) (Call)

Every caller receives one stable opaque `RecipientId` (`RecipientId.first = 1L`, `next` saturating) at submission time. The caller's `Sync.ensure` cancellation hook ALWAYS calls `cancelRecipient(recipientId)` — never `cancelCaller(workId)` — so a caller's identity survives `Waiting -> Promoted (new or coalesced WorkEntry) -> Reserved -> Dispatched -> Settled` without ever losing its handle or cancelling sibling recipients.

```scala
private[actors] opaque type RecipientId = Long // >= 1, monotonic

// Each work phase carries ONLY the recipient data permitted in that phase:
private enum WorkPhase[R]:
  case Queued(logicalOwner: Option[SlotId], submittedAt: WorkerTime, pending: Vector[R])
  case Reserved(
      reservationId: ReservationId,
      logicalOwner: Option[SlotId],
      submittedAt: WorkerTime,
      pending: Vector[R]
  )
  case Running(
      slot: SlotId,
      startedAt: WorkerTime,
      dispatched: Vector[R],
      hadExplicitExpiry: Boolean // true once any dispatched recipient expired during execution
  )
  case Settled
```

```mermaid
stateDiagram-v2
  [*] --> Queued : admit new work [non-empty pending]
  Queued --> Queued : attach coalesced recipient / cancel or expire one recipient [pending stays non-empty]
  Queued --> Reserved : reserve slot [pending non-empty, logicalOwner preserved]
  Reserved --> Reserved : attach eligible recipient / cancel or expire one recipient [pending stays non-empty]
  Reserved --> Queued : definite refusal / membership revision invalidated
  Queued --> Settled : last pending recipient leaves / shutdown / exhaustion
  Reserved --> Settled : last pending recipient leaves (returns credit) / shutdown / exhaustion
  Reserved --> Running : acceptReservation [prune expired, move remaining pending -> dispatched]
  Running --> Running : one dispatched recipient cancels or expires [dispatched stays non-empty]
  Running --> Settled : reply / failure / timeout / last dispatched expires / shutdown
```

- **State & Ownership Table (`J216-A3`):**
  - Owner: `ManagedPoolImpl` monitor (`synchronized`) via a pure helper state machine `CoalescedWorkState` (tested with `kyo-test-prop` laws in Task 1 BEFORE effect integration!).
  - Recipient lookup table `open.recipients: Map[RecipientId, RecipientLocation]` maps every live `RecipientId` to either `RecipientLocation.Blocked(waiter)` or `RecipientLocation.Attached(workId)`. Every settlement removes `recipientId` from `open.recipients`, cancels its alarm fiber, and completes its `SharedSignal` once.
  - **Forbidden states made unrepresentable:**
    - A `Running` entry cannot contain `Pending` recipients (`Running` holds only `dispatched`).
    - A `Settled` entry cannot retain live recipients (`Settled` holds no recipient vector).
    - An empty `Queued` or `Reserved` entry cannot persist: removing the last recipient immediately transitions to `Settled` and (if `Reserved`) cancels the reservation and restores the ready credit cleanly.
    - `pending` metric = exact sum of `pending.size` across `Queued` and `Reserved` entries in `open.work` — zero separate mutable `used` counter.
- **Logical Routing Owner vs Physical Reservation (`J216-A4`):**
  - `Queued` and `Reserved` both store `logicalOwner: Option[SlotId]` (`None` for `FirstAvailable`, `Some(slot)` for `Keyed`), strictly separate from the physical slot of any `Reservation`.
  - When `coalesce = Some(equivalent)` admits a new caller (directly OR during FIFO waiter promotion):
    1. Compute `incomingLogicalOwner = ownerLocked(open, request)`.
    2. For `FirstAvailable`, `incomingLogicalOwner == None` matches both `Queued(None, ...)` and `Reserved(_, None, ...)` (so unstarted reserved `FirstAvailable` reads coalesce cleanly!).
    3. For `Keyed(_, sameKey)`, a candidate `Queued` or `Reserved` item is eligible only if:
       - `candidate.priority == priority`,
       - `sameKey(candidate.request, request)` is `true`,
       - `ownerLocked(open, candidate.request) == incomingLogicalOwner` (evaluated against current membership! If a `Reserved` item's physical reservation targeted an old slot from a superseded revision, it is NOT eligible for coalescing against the old owner and will be refused/re-queued on revision check before invocation),
       - `safeCoalesce(equivalent, candidate.request, request)` returns `true` (catching `NonFatal` -> `false` so a throwing user predicate cannot corrupt the pool monitor).
    4. Prune expired `pending` recipients on the candidate first; attach only if `pending` remains non-empty.
- **Consumer Interchangeability Obligation (`J216-A13`):**
  - Normative `R620` and public Scaladoc explicitly state that `coalesce: (Q, Q) => Boolean` MUST return `true` only when two waiting requests are completely interchangeable — including caller authorization/principal, freshness token, and payload — because the pool shares one invocation result across all matched callers.
- **Exhaustive Shared-Invocation Terminal Transition Table (`J216-A5`):**

| Event on `Running(slot, startedAt, dispatched, hadExpiry)` | Behavior & Supervisor / Teardown Action |
| --- | --- |
| One recipient cancels (`cancelRecipient`), other recipients still live | Settle cancelled recipient's `answer` with `Cancelled`; remove from `dispatched`. Worker keeps running (R617). No teardown, no supervisor charge. |
| Last remaining recipient cancels, `hadExpiry == false` | Settle cancelled recipient's `answer` with `Cancelled`; `dispatched` becomes empty. Cancellation alone NEVER aborts the running worker (R617 / upstream `managed_calls.mbt:110`). Worker finishes normally and returns credit when done. |
| Last remaining recipient cancels, `hadExpiry == true` (expiry happened earlier, now last live caller cancelled!) | Settle cancelled recipient with `Cancelled`; `dispatched` is now empty AND `hadExpiry == true` -> **orphan abort!** Trigger `ForcedKill`, set lane to `Draining(work.request)`, step supervisor once (`WorkerCrashedOrTimedOut(..., timedOut = true)`), and mark `work` `Settled`. |
| One recipient expires during execution (`watchRecipient`), other live recipients remain | Settle expired recipient with `Expired(Execution)`, emit `PoolEvent.DeadlineExpired(Execution)`, set `hadExpiry = true`, remove from `dispatched`. Surviving recipients and session remain healthy (`killed == 0`)! Recompute transport execution deadline if needed. |
| Last remaining recipient expires during execution (`dispatched` becomes empty) | Settle expired recipient with `Expired(Execution)`, emit `PoolEvent.DeadlineExpired(Execution)` -> **orphan abort!** Trigger `ForcedKill`, set lane to `Draining(work.request)`, step supervisor once (`WorkerCrashedOrTimedOut(..., timedOut = true)`), and mark `work` `Settled`. |
| `runInvocation` returns `Success(reply)` | Under pool monitor, check each `r` in `dispatched`: if `expiredDeadline(r.deadline)` settle `r` with `Expired(Execution)` + `DeadlineExpired(Execution)`; else settle `r` with `Success(reply)`. If at least one recipient received `Success(reply)` (or `dispatched` was empty due to cancellation only with `hadExpiry == false`), treat invocation as completed normally (return credit / `FinalReply` if `exitedBeforeReply`). If ALL recipients in `dispatched` expired at reply time (`replyDelivered == 0 && expiredHere > 0`), retire the session with `ForcedKill` + `Draining` + one supervisor charge (exact parity with single-caller simultaneous deadline vs reply). |
| `runInvocation` returns `Failure(cause)` or `Panic(cause)` | Under pool monitor, check each `r` in `dispatched`: if `expiredDeadline(r.deadline)` settle `r` with `Expired(Execution)` + `DeadlineExpired(Execution)`; else settle `r` with `Result.fail(ManagedPoolError.Failed(cause))` (for typed `Abort.fail`) or `Result.panic(cause)` (for worker `Abort.panic`, preserving provenance for `J216-A9`!). Charge supervisor once and teardown (`ForcedKill` unless `exitedBeforeReply`). |
| `runInvocation` hits `CallTimedOut` | Settle each `r` in `dispatched` with `Expired(Execution)` (if `r`'s own deadline expired) or `ManagedPoolError.TimedOut(spec.callTimeout)`. Charge supervisor once (`timedOut = true`) and `ForcedKill` (unless `exitedBeforeReply`). |
| `AbortedBeforeStart` | If `work` is already `Settled` (from earlier orphan expiry), only clear `Draining -> Cold` when `exitedBeforeReply` (no double supervisor step). Otherwise settle every `r` in `dispatched` with `Expired(Execution)` (if expired) or `Failed("worker exited before invocation started")`, charge supervisor once, and reconcile. |
| `sealShutdownStep` (`Stopping`) | Immediately settle every `Waiting`, `Queued`, `Reserved`, and `Running` recipient with `Stopping`, cancel all recipient alarms, and fire the immediate admission-seal signal. |

- **Performance (`J216-A17`):** When coalescing is disabled (`managedPool`, `coalesce = None`), admission skips candidate-queue scanning entirely.

### PRG-1. Authoritative Progressive Partial-Update Revocation (`J216-A6`, `J216-A7`) (Call)

To ensure zero post-terminal partial updates can EVER fire between internal pool settlement and wrapper cleanup (including timeout, cancellation, natural exit, or shutdown), AND without holding the pool monitor across user callbacks:

- **Callback contract:** `onPartial: P => Unit` MUST be quick and nonblocking (consistent with `measure: PoolMetrics => Unit`). Exceptions (`NonFatal`) thrown by `onPartial` are isolated inside `PartialGate.emit`.
- **Single authoritative `PartialGate[P]` per attempt:**
  ```scala
  private enum PartialGateState derives CanEqual:
    case Open, Closed

  final private[actors] class PartialGate[P](onPartial: P => Unit):
    private var state: PartialGateState = PartialGateState.Open

    def emit(partial: P): Unit = synchronized {
      state match
        case PartialGateState.Open =>
          try onPartial(partial)
          catch case scala.util.control.NonFatal(_) => ()
        case PartialGateState.Closed => ()
    }

    def close(): Unit = synchronized {
      state = PartialGateState.Closed
    }
  ```
- **Settlement-coupled revocation (`J216-A6`):**
  - `ManagedPoolImpl` supports an optional internal `onRecipientSettled: () => Unit` hook attached to a progressive attempt (or `ProgressiveEnvelope` carries `gate: PartialGate[P]` and `ManagedPoolImpl` calls `gate.close()` BEFORE completing `recipient.answer`, never calling `onPartial` under the pool monitor!).
  - WAIT — check deadlock freedom!
    - `PartialGate.close()` acquires `gate`'s monitor only (sets `state = Closed` and returns immediately — never calls into pool monitor!).
    - `PartialGate.emit(p)` acquires `gate`'s monitor, calls nonblocking `onPartial(p)`, and releases `gate`'s monitor — never calls into pool monitor!
    - Because `gate.close()` runs **inside `Recipient.settle`** (or right before `answer.completeDiscard(result)` on EVERY terminal path: `Success(reply)`, `Failed`, `TimedOut`, `Expired(Execution)`, `Cancelled`, `Stopping`, `ExitedWhileBusy` failure, AND inside `ProgressiveSession` adapter's `invoke` exit / `close()` / `kill()`), once `answer` is visible to the caller, `gate` is **already `Closed`**!
    - Even if a retained emitter fiber calls `emit(p)` concurrently at the exact moment of timeout/shutdown/natural exit, either `emit(p)` finished strictly BEFORE `answer` settled, or `emit(p)` observes `Closed` and drops `p`!
    - And because `ManagedPoolImpl` only runs `gate.close()` (which flips one field after waiting for any in-flight nonblocking `onPartial` call) — OR even better: to guarantee a misbehaving slow callback can NEVER stall the pool monitor (`J216-A6`), `PartialGate` uses a lock-free `AtomicReference[PartialGateState]`? Wait: `AtomicReference` alone can let an already-entered `emit` finish after `close` unless we serialize `emit` and `close` on `gate`'s own lock *outside* the pool monitor!
    - Look how cleanly we guarantee **BOTH** (zero pool-monitor contention AND strict happens-before before settlement):
      1. Under the pool monitor, `Recipient.settle` transitions state to `Settled` and records a `SideEffect.CloseAndComplete(gate, answer, result)` (instead of calling `gate.close()` while holding the pool monitor!).
      2. Outside the pool monitor, `runEffects` executes `gate.close()` FIRST (synchronizing on `gate` only!), and IMMEDIATELY THEN executes `answer.completeDiscard(result)`!
      3. Result:
         - Pool monitor is NEVER held across `gate.close()` or `onPartial`!
         - Caller waiting on `answer.await` can NEVER observe the terminal result until `gate.close()` has completed and drained any in-progress `onPartial`!
         - Every subsequent `emit(p)` sees `PartialGateState.Closed` and drops `p`!
- **Streaming retry semantics (`J216-A7`):**
  - Each retry attempt in `ProgressivePool.call` constructs a fresh `PartialGate(onPartial)` and runs one attempt via `ManagedPoolImpl.callAttempt`.
  - Live partial updates emitted during attempt 1 are delivered immediately as they arrive; once attempt 1 terminates (failure/timeout), attempt 1's `PartialGate` is closed before attempt 1 settles, so any late/buffered updates from attempt 1's retiring session are permanently dropped while attempt 2 delivers its own ordered partial updates through its fresh `PartialGate`.

### RTY-1. Checked `RetryCount`/`RetryBudget`, Immediate Seal Signal, Panic Provenance, & Absolute Backoff Deadlines (`J216-A8`, `J216-A9`, `J216-A10`, `J216-A15`) (Owner)

> **Owner decisions (Rule 4):** `RetryCount` is a checked positive opaque type (`>= 1`, `RetryCount.first = 1`, `next` saturating at `Int.MaxValue`, `RetryCount.of(Int): Result[RetryError, RetryCount]`). Zero unchecked `Int` helpers. `RetryBudget.delayFor(attempt: RetryCount)` takes 1-based `RetryCount`.

```scala
sealed trait RetryError derives CanEqual
object RetryError:
  final class NonPositiveMaxRetries private (val input: Int) extends RetryError // private ctor; reject(n < 1)
  case object EmptyRetryBackoff extends RetryError

opaque type RetryCount = Int
object RetryCount:
  val first: RetryCount = 1
  given CanEqual[RetryCount, RetryCount] = CanEqual.derived
  given Ordering[RetryCount] = Ordering.Int
  def of(value: Int): Result[RetryError, RetryCount] = ...
  extension (c: RetryCount)
    def value: Int = c
    def next: RetryCount = if c == Int.MaxValue then Int.MaxValue else c + 1

final class RetryBudget private (
    val maxRetries: RetryCount,
    val backoff: Vector[TimeLimit]
) derives CanEqual:
  def delayFor(attempt: RetryCount): TimeLimit =
    val idx = math.min(attempt.value - 1, backoff.length - 1)
    backoff(idx)

enum RetryPolicy:
  case NoRetry
  case Idempotent(budget: RetryBudget, retryable: ManagedPoolError => Boolean)
```

- **Checked attempt progression (no raw `Int` counter, `J216-A15`):**
  - Model retry loop progression with an explicit pure `enum RetryProgress`:
    ```scala
    private[actors] enum RetryProgress derives CanEqual:
      case Initial
      case Retrying(attempt: RetryCount) // 1..budget.maxRetries

    private[actors] object RetryProgress:
      def next(current: RetryProgress, budget: RetryBudget): Option[RetryCount] = current match
        case Initial => Some(RetryCount.first)
        case Retrying(attempt) =>
          if attempt.value < budget.maxRetries.value then Some(attempt.next)
          else None
    ```
    Tested with `kyo-test-prop` laws across `1`, `2`, `Int.MaxValue`, and multi-step schedule clamping before effect integration!
- **Immediate Admission-Seal Notification (`J216-A8`):**
  - `ManagedPoolImpl` holds `private val admissionSealed = new SharedSignal[Unit]` which is completed atomically inside `sealShutdownStep` (whether transitioning to `Stopping` OR directly to `Stopped`!).
  - `ManagedPoolImpl.callWithRetry` and `ProgressivePool` (when wrapping `ManagedPoolImpl`) race the retry backoff wait against `admissionSealed.await` — NEVER against `Stopping.done`! So even when a session's `waitExit` is held indefinitely during teardown, all retrying callers exit immediately with `ManagedPoolError.Stopping`!
  - For external custom `ManagedPool` implementations falling back to `RetryRunner.runFallback`, the fallback uses `ActorClock.current` without relying on internal pool signals and respects `deadline`, cancellation, and `ManagedPoolError.Stopping` from `call`.
- **Kyo Interruption vs Typed Cancellation (`J216-A8`):**
  - If a caller fiber is interrupted during retry backoff, `Sync.ensure` immediately cancels the backoff timer alarm (zero leaked alarms, zero further admission) and Kyo propagates `Panic(Interrupted)` to the interrupted fiber.
  - If an internal/explicit cancellation settles an attempt with `ManagedPoolError.Cancelled`, `RetryRunner` treats `Cancelled` as terminal and returns `Abort.fail(ManagedPoolError.Cancelled)` immediately without retrying.
- **Preserving `Abort.fail` vs `Abort.panic` Provenance (`J216-A9`):**
  - Across `driver`, `initialize`, and `invoke`, store `Result[Throwable, A]` / `enum FailureProvenance { case TypedFailure(cause: Throwable); case WorkerPanic(cause: Throwable) }` (never collapsing `Result.Panic` through `failureOrPanic` into `ManagedPoolError.Failed`!).
  - `ManagedPoolError.Failed(cause)` is used ONLY for typed `Abort.fail(cause)`. A worker `Abort.panic(defect)` still tears down the session and charges the slot supervisor, then settles the recipient with `Result.panic(defect)` so `Abort.run[ManagedPoolError](callOnce)` receives `Result.Panic(defect)` and **immediately re-panics without ever invoking `retryable`**!
- **Absolute Backoff Deadlines & Per-Attempt Admission (`J216-A10`):**
  - When scheduling retry backoff for `delay = budget.delayFor(nextAttempt)`:
    1. Under `clock`, construct an absolute backoff deadline `backoffTarget <- clock.deadline(delay.toKyoDuration)` (using `ActorClock` so virtual time is exact!).
    2. Check against the original `deadline`: if `deadline` is `Some(reqDl)` and `reqDl.remaining <= Duration.Zero` OR `backoffTarget >= reqDl` -> emit `PoolEvent.DeadlineExpired(ExpiryPhase.Queued)` and fail immediately with `ManagedPoolError.Expired(ExpiryPhase.Queued)` WITHOUT registering a sleep past `reqDl`!
    3. Otherwise wait via `clock.sleepUntilDeadlines(Some(backoffTarget), deadline)` raced against `admissionSealed.await`! Because `sleepUntilDeadlines` registers both absolute deadlines atomically under `ActorTestClock`, even if virtual time jumps past `deadline` between inspection and registration, expiry triggers immediately at the exact deadline with zero overrun!
    4. Each retry attempt re-enters `callOnce` fresh with the caller's original `admission` (`Reject` / `Suspend` / `WaitUntil(originalCutoff)`) and original absolute `deadline`, preserving FIFO waiter fairness and independent permits. If `WaitUntil` already expired on re-entry, admission immediately fails with `Expired(Admission)`; if the pool is at capacity and `retryable(Overloaded)` is true, `Overloaded` is subject to the remaining budget and deadline.

### HBT-1. Owned Per-`Ready` Heartbeat Lifecycle & Kill-Before-Event Ordering (`J216-A11`, `J216-A12`, `J216-A14`, `J216-A15`) (Owner)

> **Owner decisions (Rule 4):** `MissedProbeLimit` (`>= 1`, `MissedProbeLimit.of(Int): Result[HeartbeatConfigError, MissedProbeLimit]`), `HeartbeatSpec.of(interval: TimeLimit, maxMissed: MissedProbeLimit)`, and `WorkerSupervisor.missedHeartbeats: ActorCount` using checked `ActorCount.increment` (`def increment: ActorCount` saturating at `Int.MaxValue`, added to `ActorCount` in `Scheduling.scala`).

- **Pure `WorkerSupervisor` Heartbeat Transitions (`R623`, `J216-A14`, `J216-A15`):**
  - `WorkerSupervisor` carries `val missedHeartbeats: ActorCount` (default `ActorCount.zero`).
  - `SupervisorEvent.HeartbeatOk` in `Ready(_)` resets `missedHeartbeats = ActorCount.zero`.
  - `SupervisorEvent.HeartbeatMissed(reason, now)` in `Ready(_)`:
    - `spec.heartbeat == None` -> no-op `(this, Vector.empty)`.
    - `spec.heartbeat == Some(hb)`:
      - `nextMissed = missedHeartbeats.increment`.
      - If `nextMissed.value >= hb.maxMissed.value` -> `recordFailure(reason, now, Vector(KillWorker, RecordUnexpectedExit(reason)), failQueuedOnBackoff = false)` with `missedHeartbeats = ActorCount.zero` (respecting `Temporary -> Idle`, `Transient`/`Permanent -> Backoff` while budget remains, `Escalated` when full until window opens!).
      - Else -> stay `Ready` with `missedHeartbeats = nextMissed`, `Vector.empty`.
  - Any transition out of `Ready` (`CallArrived`, `WorkerExitedUnexpectedly`, `IdleExpired`, `StopRequested`) resets `missedHeartbeats = ActorCount.zero`.
- **Owned Per-`Ready` Heartbeat Lifecycle (`J216-A11` — prevents ANY probe/invoke overlap!):**

```scala
private[actors] enum HeartbeatPhase derives CanEqual:
  case Scheduled(order: CreditOrder, timer: Option[Fiber[Unit, Any]])
  case Probing(order: CreditOrder, probeFiber: Fiber[Unit, Any], done: SharedSignal[Unit])
  case Cancelled(done: SharedSignal[Unit])
  case Completed
```

```mermaid
stateDiagram-v2
  [*] --> Scheduled : Ready(credit) armed [heartbeat & probe present]
  Scheduled --> Probing : interval elapsed [slot still Ready(order) & Live(active=None)]
  Scheduled --> Cancelled : reserved / retired / exited / shutdown [interrupt timer, done completes immediately]
  Probing --> Scheduled : probe ok or missed < maxMissed [still Ready(order), next interval]
  Probing --> Completed : missed >= maxMissed [trigger ForcedKill -> UnexpectedExit]
  Probing --> Cancelled : reserved / retired / exited / shutdown [interrupt probeFiber, await done before session.invoke!]
```

- **Zero Probe/Invoke Overlap Guarantee (`J216-A11`):**
  - `SlotSessionState.Live` holds the single `heartbeat: Option[HeartbeatOwner]` for the current `Ready` period.
  - When a `Scheduled` timer fires, the heartbeat loop acquires the pool monitor FIRST: ONLY if `phase == Open`, `SlotSessionState.Live(gen, active = None)`, and `LiveLane.Member(_, _, LiveSlotActivity.Ready(c))` with `c.order == order` does it transition `Scheduled -> Probing(order, probeFiber, done)`!
  - **CRITICAL FENCE:** When `reserveSlotLocked` / `acceptReservation` claims a `Ready` slot for an incoming call:
    - Under the pool monitor, it transitions `heartbeat` to `Cancelled(done)`, interrupts any timer or in-flight `probeFiber`, and **hands `done: SharedSignal[Unit]` to `runInvocation` to `done.await` BEFORE `session.invoke` starts** (inside `startGate` / pre-invoke fence)!
    - Therefore, even if a probe was mid-execution when a reservation arrived, `probeFiber` is interrupted and completes (`Sync.ensure(done.completeDiscard(()))`) strictly BEFORE `session.invoke` touches the session adapter!
  - Similarly, `finalizeSlot` / `sealShutdownStep` interrupts any active `HeartbeatOwner` and awaits `done` before completing teardown/shutdown — zero leaked timers or fibers!
- **Kill-Before-`UnexpectedExit` Ordering (`J216-A12`):**
  - When `HeartbeatMissed` hits `maxMissed` and `WorkerSupervisor.step` emits `KillWorker` + `RecordUnexpectedExit(reason)`:
    1. Under the pool monitor: atomically revoke `Ready(credit)` (set lane to `Cold` with `nextSup`), mark `heartbeat = Completed`, and store `pendingKillReason = Some(reason)` on the teardown request `TeardownMode.ForcedKill(Some(reason))` (instead of immediately emitting `SideEffect.Observe(UnexpectedExit)` before `session.kill` runs!).
    2. The single session teardown owner executes `Abort.run[Throwable](Sync.defer(session.kill())).unit` FIRST, and **immediately after `session.kill()` executes**, publishes `WorkerEvent.UnexpectedExit(slotId, reason)` (and then awaits `sessionExited.await`)!
    3. If a concurrent natural exit or shutdown already claimed teardown before `ForcedKill(Some(reason))` ran, the single session owner resolves it once without duplicating observations or kills.
    4. Result: any observer awaiting `WorkerEvent.UnexpectedExit` is guaranteed to observe `killedCount >= 1` (matching upstream `workers_extensions.mbt:428-437`)!

### TCK-1. Black-Box Cross-Target TCK, Pure Laws, & Hostile Matrix (`J216-A1`, `J216-A15`, `J216-A16`) (Call)

1. **Pure state & policy laws (`modules/actors`, Task 1 — before effects):**
   - `RetryAndHeartbeatLaws` (`kyo-test-prop`): `RetryCount` (`first`, `next`, `Int.MaxValue` saturation, `of(<=0)`), `RetryProgress` exact `maxRetries` steps, `RetryBudget.delayFor` clamping across multi-step schedules, `MissedProbeLimit`, `HeartbeatSpec`, `ActorCount.increment` saturation, `WorkerSupervisor` heartbeat transition matrix (`Temporary`, `Transient`, `Permanent`, exhaustion, window reopening, `HeartbeatOk` reset, non-`Ready` and `heartbeat = None` no-ops), `CoalescedWorkState` phase/recipient invariants, `PartialGate` suppression laws, and `HeartbeatPhase` cancellation/fence laws.
2. **White-box gated boundary tests (`modules/actors`):**
   - `ManagedPoolCoalescingAndHeartbeatBoundaryTest`:
     - Gated waiter promotion onto coalesced `Queued` AND `Reserved` entries (both `FirstAvailable` and `Keyed` with membership handoff) with independent recipient cancellation (`J216-A3`, `J216-A4`).
     - Both shared execution orphan orders (`cancel-then-expire` AND `expire-then-cancel`), surviving deadline-free recipient leaving session unkilled, simultaneous deadline vs reply and vs failure (`J216-A5`).
     - Retained progressive emitter gated between pool settlement and wrapper cleanup across timeout, cancellation, shutdown, natural exit, and buffered final reply (`J216-A6`, `J216-A7`).
     - Gated session exit during shutdown proving retry backoff exits immediately on admission seal (`J216-A8`); identical throwable via `Abort.fail` vs `Abort.panic` across driver/init/invoke (`J216-A9`); gated virtual-time jump across deadline before backoff timer registration + `WaitUntil` & FIFO re-admission on retry (`J216-A10`).
     - Gated heartbeat before probe invoke, during suspended probe, and before probe commit racing reservation, cancellation, idle retirement, natural exit, and shutdown (`J216-A11`), plus gated `session.kill` proving `UnexpectedExit` never precedes `kill` (`J216-A12`).
3. **Black-box cross-target TCK (`modules/actors-tck` — JVM, Scala.js, Scala Native):**
   - `CoalescingAndRetryContract`: all `R620` & `R622` scenarios + hostile cases (`J216-A16`: retry exhaustion executing exact `maxRetries + 1` attempts, multi-step schedule clamping, surviving shared recipient with `killed == 0`, mixed `NoRetry`/`Idempotent` policies on one shared invocation, distinct auth/freshness contexts under `FirstAvailable` and colliding keyed hashes, `ServiceDirectory.callWithRetry`, and source-compatibility consumer compilation checks for `J216-A2` + private constructor negative checks).
   - `ProgressiveAndHeartbeatContract`: all `R621` & `R623` scenarios + hostile cases (`J216-A16`: probe-disabled combinations `heartbeat=None` + `probe=Some` and `heartbeat=Some` + `probe=None`, stale probe completion ignored after `CallArrived`, `HeartbeatOk` reset, full `Temporary`/`Transient`/`Permanent`/exhausted/window-reopen recovery matrix, streaming retry live-attempt-1 + suppressed-late-attempt-1 + attempt-2 sequence).
   - `WorkersParityContract` / existing TCK suites: ensure all 8 preserved scenario names (`R100`–`R103`, `R618`) have explicit cross-target test coverage matching `PORTING.md` (`J216-A1`).
4. **BDD & Docs (`modules/acceptance`, `website/`):**
   - Scenarios in `elastic_workers_and_service_pools.feature` for `@j216.coalesce`, `@j216.progress`, `@j216.retry`, `@j216.heartbeat`.
   - Compile-checked guide examples in `ElasticWorkerGuideExamples` synced verbatim into `website/docs/journeys/elastic-workers.md` (`ElasticWorkerGuideSyncTest`), plus `roadmap.md`, `PORTING.md` (full 43-scenario & pinned-test-row evidence table), and `openspec/port.yaml` promotion to `ported`.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Multi-recipient `WorkPhase` refactoring could regress J2.15 single-caller admission/handoff/deadline behavior | Keep all 138 existing actor unit/boundary tests and 268 TCK tests passing untouched; test `CoalescedWorkState` pure laws first before wiring into `ManagedPoolImpl`. |
| Waiting for an in-flight `probeFiber` to finish before `session.invoke` could delay a call if a user's probe ignores interruption | Interrupt `probeFiber` immediately on reservation and bound probes by `hb.interval`; document that `probe` must be cooperative/interruptible Kyo `Async`. |
| Running `gate.close()` outside the pool monitor before `answer.completeDiscard` requires strict nonblocking `onPartial` callbacks | Document nonblocking `onPartial` contract explicitly, isolate `NonFatal` exceptions in `PartialGate.emit`, and verify pool monitor is never held across user callbacks. |
| Preserving `Abort.fail` vs `Abort.panic` across driver/init/invoke changes how defects propagate to callers | Aligns with Kyo's typed-error vs defect model (`Abort.fail` -> `ManagedPoolError.Failed`, `Abort.panic` -> `Result.Panic` defect); verify all existing J2.15 tests pass unchanged (existing tests use `Abort.fail`). |
