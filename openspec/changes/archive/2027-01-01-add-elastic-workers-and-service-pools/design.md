# Design

## Context

`moon-lander-scala` already provides fixed `Router`, fixed `WorkerPool` (`R100`–`R103`), and fixed `AvailablePool` (`R550`–`R553`) in `moon-lander-actors`, verified across JVM, Scala.js, and Scala Native in `moon-lander-actors-tck`. See [proposal.md](proposal.md) for motivation and [specs/actor-workers/spec.md](specs/actor-workers/spec.md) (`R613`–`R619`) for the behavioral contract.

This design introduces the additive **`ManagedWorkerPlatform`**, **`ManagedPool`**, and **`ServiceDirectory`** layer alongside existing pools without altering any existing `ActorPlatform`, `WorkerPool`, `AvailablePool`, `Router`, or `WorkerError` signature. It implements the pure supervision, elastic sizing, portable unsigned 64-bit rendezvous placement, safe membership transfer, and named service directory contracts of `moonrockz/moon-lander` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`), leaving the four J2.16 extensions (coalescing, progressive partial replies, opt-in idempotent retry, and heartbeat probes) cleanly extensible via builder methods without breaking source compatibility.

## Goals / Non-Goals

**Goals:**
- Pure, zero-I/O domain types and deterministic state machines (`WorkerSupervisor`, `Membership`/`Rendezvous`, `ElasticPolicy`, `ManagedPoolState`, `ServiceName`) verified by `kyo-test-prop` laws before effect wiring.
- Exact bit-for-bit portable unsigned 64-bit SplitMix64 rendezvous scoring across JVM, Scala.js, and Scala Native, matching upstream FNV-1a test vectors (`luna`, `atlas`, `0L`, `0x8000000000000000L`) and tie-breaking by lowest `SlotId`.
- Single authoritative lifecycle enums with non-contradictory types (State Modelling Gate) and checked domain types with private error constructors (Plain Type Gate).
- Single-owner `Scope.acquireRelease` async session lifecycle (no competing release owners, no hanging defaults).
- Single-authority `Clock.Deadline` evaluation (no two-read deadline skew) with deterministic virtual-time verification across JVM, Scala.js, and Scala Native.
- Reusable black-box TCK suites (`ElasticWorkerContract`, `ServiceDirectoryContract`) clearly separated from white-box event-injection laws and gated race tests.

**Non-Goals:**
- Coalescing of waiting reads, progressive partial replies, opt-in idempotent retries, and heartbeat probes (deferred to J2.16).
- OS subprocess transport or stdio protocols (adapters supply `ManagedSession` factories; in-memory sessions prove all contracts cross-platform).
- Modifying existing `ActorPlatform`, `WorkerPool`, `AvailablePool`, `Router`, or `WorkerError`.

## Worked Example

Consider a keyed elastic pool (`minimum = 1`, `maximum = 2`, `threshold = 10 ms`, `cooldown = 20 ms`, `idle = 30 ms`) serving two keys with pinned FNV-1a hashes:
- `Atlas` (`KeyHash.of(0x890c8c80c57b984cL)`) — scores `0xdc8f499e6c01e756` on slot 0, `0xf9538e9f24e986e1` on slot 1 (moves to slot 1 on growth).
- `Luna` (`KeyHash.of(0xb1ba25adf2988067L)`) — scores `0x311ec1a0209eba1f` on slot 0, `0x2f480aca9b514020` on slot 1 (stays on slot 0 on growth).

1. `Hold(Atlas)` runs on slot 0 (membership `[0]`, revision `0`).
2. `Read(Atlas, Batch)`, `Read(Luna, Batch)`, and `Read(Atlas, Interactive)` enqueue behind it.
3. Because `Atlas` and `Luna` are distinct keys (`!sameKey`) and candidate slot 1 separates them (`candidateWins(Atlas) != candidateWins(Luna)`), once 10 ms elapse the controller moves `ResizePhase.Steady -> Growing(SlotId(1), ...)` and prepares slot 1 outside `lanes`'s active `Member` set.
4. When slot 1 completes initialization and demand still holds, the controller moves slot 1 into `Lane.Member`, derives published membership `[0, 1]` at revision `1` (`PoolEvent.Grew(SlotId(1))`), and reassigns queued unstarted `Atlas` items to slot 1 (`PoolEvent.Handoff`).
5. While `Hold(Atlas)` is still `Running` on slot 0, `Atlas` remains **fenced**: slot 1 does not dispatch queued `Atlas` work yet.
6. When `Hold(Atlas)` completes on slot 0, slot 0 dispatches `Read(Luna, Batch)` and slot 1 immediately dispatches `Read(Atlas, Interactive)` ahead of `Read(Atlas, Batch)`.
7. After both elastic `idle` and `cooldown` elapse with slot 1 quiet (even if slot 1's underlying session retired earlier via `WorkerSpec.idleTimeout`), the controller moves slot 1 out of `Member` into `ResizePhase.Retiring(SlotId(1), ...)`, publishes `[0]` at revision `2` (`PoolEvent.Removed(SlotId(1))`), completes teardown (`close` -> `stopGrace` -> `kill` -> `waitExit`), and returns slot 1 to `Lane.Outside` + `ResizePhase.Steady` only after exit completes.

## Decisions

### API-1. Additive `ManagedWorkerPlatform`, `ManagedPool`, and forward-compatible builders (Owner)

**Constraint:** Existing `ActorPlatform`, `WorkerPool`, `AvailablePool`, `Router`, and `WorkerError` are covered by `R100`–`R103` and `R550`–`R553`. Adding an abstract method to `ActorPlatform` breaks external `ActorPlatform` implementations (`E231`), adding cases to `WorkerError` breaks exhaustive matches, and adding fields to public case classes later in J2.16 breaks positional `unapply` extractors (`E107`).

**Decision:**
1. Introduce an additive capability trait **`ManagedWorkerPlatform`** mixed into `object Actors` (leaving `ActorPlatform` completely unchanged):
```scala
trait ManagedWorkerPlatform:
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

trait ManagedPool[Q, A]:
  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError])

  def metrics: PoolMetrics < Sync
  def shutdown: Unit < Async
```
2. Introduce dedicated `ExpiryPhase`, `ManagedPoolError`, `PoolEvent`, `PoolMetrics`, `WorkerEvent`, and `ServiceCallError`:
```scala
enum ExpiryPhase derives CanEqual:
  case Admission, Queued, Execution

enum ManagedPoolError derives CanEqual:
  case RestartBudgetExhausted
  case Stopping
  case Overloaded
  case Expired(phase: ExpiryPhase)
  case TimedOut(limit: TimeLimit)
  case Cancelled
  case Failed(cause: Throwable)

enum WorkerEvent derives CanEqual:
  case Dispatched(slot: SlotId, queueWait: Duration)
  case UnexpectedExit(slot: SlotId, reason: String)

enum PoolEvent derives CanEqual:
  case Snapshot
  case Submitted
  case Dispatched(slot: SlotId)
  case Completed(slot: SlotId, elapsed: Duration)
  case DeadlineExpired(phase: ExpiryPhase)
  case Rejected
  case Grew(slot: SlotId)
  case Removed(slot: SlotId)
  case StartupFailed(slot: SlotId)
  case Handoff
  case Stop

final class PoolMetrics private[actors] (
    val slots: ActorCount,
    val live: ActorCount,
    val ready: ActorCount,
    val pending: ActorCount,
    val waiting: ActorCount,
    val revision: MembershipRevision,
    val reason: PoolEvent
) derives CanEqual
```
3. Make **`WorkerSpec`** and **`ManagedSession[Q, A]`** `final class`es with private constructors, named factories, and `with*` builder methods (no positional case-class `unapply`, so J2.16 can add `withHeartbeat` and `withProbe` without breaking any caller):
```scala
final class WorkerSpec private (
    val restartPolicy: RestartPolicy,
    val restartBudget: RestartBudget,
    val callTimeout: TimeLimit,
    val idleTimeout: TimeLimit,
    val stopGrace: TimeLimit
) derives CanEqual:
  def withRestartPolicy(policy: RestartPolicy): WorkerSpec
  def withRestartBudget(budget: RestartBudget): WorkerSpec
  def withCallTimeout(limit: TimeLimit): WorkerSpec
  def withIdleTimeout(limit: TimeLimit): WorkerSpec
  def withStopGrace(limit: TimeLimit): WorkerSpec

object WorkerSpec:
  val default: WorkerSpec
  def of(
      restartPolicy: RestartPolicy = RestartPolicy.Transient,
      restartBudget: RestartBudget = RestartBudget.default,
      callTimeout: TimeLimit = default.callTimeout,
      idleTimeout: TimeLimit = default.idleTimeout,
      stopGrace: TimeLimit = default.stopGrace
  ): WorkerSpec

final class ManagedSession[Q, A] private (
    val initialize: () => Unit < (Async & Abort[Throwable]),
    val invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
    val close: () => Unit < Sync,
    val kill: () => Unit < Sync,
    val waitExit: () => Unit < Async
)

object ManagedSession:
  /** General adapter requiring all five lifecycle hooks. `waitExit` must support concurrent
    * waiters and complete after `close` or `kill`.
    */
  def of[Q, A](
      initialize: () => Unit < (Async & Abort[Throwable]),
      invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
      close: () => Unit < Sync,
      kill: () => Unit < Sync,
      waitExit: () => Unit < Async
  ): ManagedSession[Q, A]

  /** Signal-backed in-memory session whose `close`/`kill` run `release` once and wake every
    * `waitExit` observer cleanly (even if another observer is interrupted).
    */
  def inMemory[Q, A](
      invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
      initialize: () => Unit < (Async & Abort[Throwable]) = () => (),
      release: () => Unit < Sync = () => ()
  ): ManagedSession[Q, A] < Sync

  def fromWorkerSession[Q, A](session: WorkerSession[Q, A]): ManagedSession[Q, A] < Sync
```
**Fix for `J215-3`:** `ManagedSession.of` has NO `waitExit = () => Async.never` default; every in-memory session uses `ManagedSession.inMemory` or `fromWorkerSession` backed by a `SharedSignal[Unit]` and single-run `release`, so shutdown and teardown always terminate cleanly.

**Fixed keyed selection (`J215-12`):** Under `PoolSizing.Fixed(size)` with `DispatchPolicy.Keyed(hash, _)`, owner selection uses `SlotId.fromIndexChecked(size.slot(hash(request).bits))` (unsigned 64-bit modulo `size`, matching `R100` and upstream `managed.mbt:130`). Under `PoolSizing.Elastic(_)`, owner selection uses `membership.select(hash(request))`.

---

### ADT-1. Checked zero-allocation domain types and overflow-safe arithmetic (Call)

**Constraint:** Plain Type Gate (`J215-10`, `J215-13`) requires every domain role (`KeyHash`, `RendezvousScore`, `SlotId`, `CallId`, `RestartCount`, `MembershipRevision`, `SessionGeneration`, `CreditOrder`, `TimerGeneration`, `WorkerTime`, `ServiceName`) to have its own zero-allocation `opaque type` with overflow-safe arithmetic and private-constructor error classes, compiling cleanly under Scala 3.9.0 and Kyo RC7.

**Decision:**
```scala
opaque type SlotId = Int // 0 <= value < 64
object SlotId:
  val MaxSlots: Int = 64
  val first: SlotId = 0
  def of(index: Int): Result[ElasticPolicyError, SlotId]
  given CanEqual[SlotId, SlotId] = CanEqual.derived
  given Ordering[SlotId] = Ordering.Int
  extension (id: SlotId) def value: Int = id

opaque type CallId = Long // value >= 1L
object CallId:
  val first: CallId = 1L
  def of(value: Long): Result[WorkerConfigError, CallId]
  given CanEqual[CallId, CallId] = CanEqual.derived
  given Ordering[CallId] = Ordering.Long
  extension (id: CallId)
    def value: Long = id
    def next: CallId = if id == Long.MaxValue then first else id + 1L

opaque type RestartCount = Int // value >= 1
object RestartCount:
  def of(value: Int): Result[WorkerConfigError, RestartCount]
  given CanEqual[RestartCount, RestartCount] = CanEqual.derived
  given Ordering[RestartCount] = Ordering.Int
  extension (count: RestartCount) def value: Int = count

opaque type KeyHash = Long
object KeyHash:
  def of(bits: Long): KeyHash = bits
  given CanEqual[KeyHash, KeyHash] = CanEqual.derived
  extension (h: KeyHash) def bits: Long = h

opaque type RendezvousScore = Long // unsigned 64-bit score
object RendezvousScore:
  private[actors] def fromBits(bits: Long): RendezvousScore = bits
  given CanEqual[RendezvousScore, RendezvousScore] = CanEqual.derived
  given Ordering[RendezvousScore] = (a, b) => java.lang.Long.compareUnsigned(a, b)
  extension (s: RendezvousScore)
    def bits: Long = s
    def outranks(other: RendezvousScore): Boolean =
      java.lang.Long.compareUnsigned(s, other) > 0

opaque type MembershipRevision = Long // >= 0L, saturating at Long.MaxValue
object MembershipRevision:
  val initial: MembershipRevision = 0L
  given CanEqual[MembershipRevision, MembershipRevision] = CanEqual.derived
  given Ordering[MembershipRevision] = Ordering.Long
  extension (rev: MembershipRevision)
    def value: Long = rev
    def next: MembershipRevision = if rev == Long.MaxValue then Long.MaxValue else rev + 1L

opaque type SessionGeneration = Long // >= 0L, saturating at Long.MaxValue
opaque type CreditOrder = Long       // >= 0L, saturating at Long.MaxValue
opaque type TimerGeneration = Long   // >= 0L, saturating at Long.MaxValue
opaque type ReservationId = Long     // >= 1L, monotonic per pool

opaque type WorkerTime = Long // monotonic clock reading in milliseconds
object WorkerTime:
  def ofMillis(millis: Long): WorkerTime = millis
  given CanEqual[WorkerTime, WorkerTime] = CanEqual.derived
  given Ordering[WorkerTime] = Ordering.Long
  extension (t: WorkerTime)
    def toMillis: Long = t
    def plus(limit: TimeLimit): WorkerTime =
      val delta = limit.millis.toLong // TimeLimit.scala:271
      if t > Long.MaxValue - delta then Long.MaxValue else t + delta
    def isAtOrAfter(other: WorkerTime): Boolean = t >= other
    def remainingUntil(target: WorkerTime): Duration =
      if target <= t then Duration.Zero
      else
        val diff = BigInt(target) - BigInt(t)
        val clamped = if diff > BigInt(Long.MaxValue) then Long.MaxValue else diff.toLong
        clamped.millis
```

**Private-constructor diagnostics:**
- `sealed trait ElasticPolicyError derives CanEqual`: `InvertedBounds private (val minimum: PoolSize, val maximum: PoolSize)`, `InvalidSlot private (val input: Int)`, `case object EmptyMembership`, `DuplicateSlot private (val slot: SlotId)` (each with `unapply`).
- `sealed trait WorkerConfigError derives CanEqual`: `InvalidRestartCount private (val input: Int)`, `InvalidCallId private (val input: Long)`, `case object EmptyBackoffSchedule`.
- `ElasticPolicy` (`final class ElasticPolicy private (...)`): `ElasticPolicy.of(minimum, maximum, threshold, cooldown, idle): Result[ElasticPolicyError, ElasticPolicy]`.
- `PoolSizing`: `enum PoolSizing derives CanEqual: case Fixed(size: PoolSize); case Elastic(policy: ElasticPolicy)`.
- `RestartPolicy`: `enum RestartPolicy derives CanEqual: case Permanent, Transient, Temporary`.
- `RestartBudget` (`final class RestartBudget private (...)`): `RestartBudget.of(maxRestarts, window, backoff): Result[WorkerConfigError, RestartBudget]` and `RestartBudget.default`.
- `DispatchPolicy[-Q]`:
  ```scala
  enum DispatchPolicy[-Q]:
    case FirstAvailable
    case Keyed(hash: Q => KeyHash, sameKey: (Q, Q) => Boolean)
  ```
  (Contract: callers supplying `Keyed(hash, sameKey)` must ensure `sameKey(a, b) => hash(a) == hash(b)`, while distinct keys may collide on `hash` and are disambiguated by `sameKey`.)
- `ServiceName`: opaque `String` validated with `CodePointCursor` (`ActorName.scala`), private-constructor `InvalidServiceName`, `ServiceNameRule` (`Empty`, `TooLong`, `FirstNotLetter(codePoint: CodePoint)`, `InvalidCharacter(codePoint: CodePoint)`), and `sealed trait ServiceError derives CanEqual` (`InvalidName`, `DuplicateService`, `DuplicatePool`, `UnknownService`).

---

### RND-1. Bit-for-bit portable unsigned 64-bit SplitMix64 rendezvous hashing (Call)

**Decision:** Compute unsigned 64-bit SplitMix64 scores using `KeyHash` and unsigned right shift `>>>`:
```scala
object Rendezvous:
  def score(hash: KeyHash, slot: SlotId): RendezvousScore =
    val mixed = hash.bits ^ ((slot.value.toLong + 1L) * 0x9e3779b97f4a7c15L)
    val x1 = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L
    val x2 = (x1 ^ (x1 >>> 27)) * 0x94d049bb133111ebL
    RendezvousScore.fromBits(x2 ^ (x2 >>> 31))

  def outranks(
      candidateScore: RendezvousScore,
      candidate: SlotId,
      bestScore: RendezvousScore,
      owner: SlotId
  ): Boolean =
    candidateScore.outranks(bestScore) ||
      (candidateScore == bestScore && candidate.value < owner.value)
```
`Membership` validates non-empty, duplicate-free `Vector[SlotId]` using a 64-bit bitmask (`1L << slot.value`) and implements `@tailrec def select(hash: KeyHash): SlotId`. `ElasticPolicy.separates(candidate, owner, waitingHash, otherHash)` holds iff `minimum != maximum` and `candidateWins(waitingHash, candidate, owner) != candidateWins(otherHash, candidate, owner)`.

---

### SUP-1. Pure `WorkerSupervisor` state machine and policy-by-failure matrix (Call)

**Decision:** Port `WorkerSupervisor` as a pure immutable value with total `step(event: SupervisorEvent): (WorkerSupervisor, Vector[SupervisorAction])`, `availableAt: Option[WorkerTime]`, and `prepare(now: WorkerTime): Option[WorkerSupervisor]`.

#### WorkerSupervisor Lifecycle Diagram

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Starting: CallArrived / Prepare [SpawnWorker]
    Idle --> Stopped: StopRequested
    Starting --> Busy: HandshakeOk (queued) [DispatchCall]
    Starting --> Ready: HandshakeOk (empty)
    Starting --> Idle: SpawnOrHandshakeFailed (Temporary)
    Starting --> Backoff: SpawnOrHandshakeFailed (Transient/Permanent, budget left)
    Starting --> Escalated: SpawnOrHandshakeFailed (Transient/Permanent, budget full)
    Starting --> ShuttingDown: StopRequested [CloseWorkerInput]
    Ready --> Busy: CallArrived [DispatchCall]
    Ready --> IdleRetiring: IdleExpired / Retire [CloseWorkerInput]
    Ready --> Idle: WorkerExitedUnexpectedly (Temporary)
    Ready --> Backoff: WorkerExitedUnexpectedly (Transient/Permanent, budget left)
    Ready --> Escalated: WorkerExitedUnexpectedly (Transient/Permanent, budget full)
    Ready --> ShuttingDown: StopRequested [CloseWorkerInput]
    Busy --> Ready: CallFinished (queue empty)
    Busy --> Busy: CallFinished (queue non-empty) [DispatchCall]
    Busy --> Idle: FinalReply / WorkerCrashedOrTimedOut (Temporary)
    Busy --> Backoff: FinalReply / WorkerCrashedOrTimedOut (Transient/Permanent, budget left)
    Busy --> Escalated: FinalReply / WorkerCrashedOrTimedOut (Transient/Permanent, budget full)
    Busy --> ShuttingDown: StopRequested [CloseWorkerInput]
    Backoff --> Starting: BackoffElapsed / CallArrived (now >= until) [SpawnWorker]
    Backoff --> Idle: BackoffElapsed (queue empty, now >= until)
    Backoff --> Stopped: StopRequested
    Escalated --> Starting: CallArrived (oldest aged out) [SpawnWorker]
    Escalated --> Stopped: StopRequested
    IdleRetiring --> Idle: ChildExitedOrKilled (queue empty)
    IdleRetiring --> Starting: ChildExitedOrKilled (queued) [SpawnWorker]
    IdleRetiring --> ShuttingDown: StopRequested
    ShuttingDown --> Stopped: ChildExitedOrKilled
```

**Failure-policy & startup attribution rules (`J215-11`):**
- `Temporary`: on EVERY failure class (`SpawnOrHandshakeFailed`, `WorkerExitedUnexpectedly`, `FinalReply`, `WorkerCrashedOrTimedOut`), transitions to `Idle`, drains queued slot calls with `FailCall`, never enters `Backoff` or `Escalated`.
- `Transient` / `Permanent`: records `now` into pruned sliding-window `restartTimestamps`; if `count < maxRestarts`, enters `Backoff(now.plus(backoffFor(count)))`; if `count >= maxRestarts`, enters `Escalated` and rejects calls with `RestartBudgetExhausted` until the oldest timestamp ages out of `window`.
- Session initialization (`driver(slot)` + `initialize()`) is bounded by `WorkerSpec.callTimeout`; timeout triggers teardown and `SpawnOrHandshakeFailed`.
- Startup failure attribution in `ManagedPool`:
  - `Keyed`: fails waiting unadmitted calls owned by that slot (`RestartBudgetExhausted` if `Escalated`, else `Failed(cause)`).
  - `FirstAvailable` + `Temporary` (`Idle`): fails ONLY the single head live waiting call in priority order (never another slot's work).
  - `FirstAvailable` + `Escalated`: fails all waiting unadmitted calls ONLY when every current member slot is `Escalated`; otherwise healthy slots continue serving.

---

### MEM-1. Non-contradictory pool state, single-owner session teardown, and safe handoff (Owner)

**Constraint:** Resolving `J215-1`, `J215-2`, `J215-4`, `J215-5`, and `J215-8` requires eliminating redundant state fields, guaranteeing single-owner async teardown via `Scope.acquireRelease`, settling active callers on shutdown, distinguishing duplicate vs refused reservations, and retaining logical-slot inactivity across `Cold`.

**Decision:**

#### 1. Pool Controller State (`PoolPhase` — single serialized monitor/actor owner)

```scala
private enum JoinPhase derives CanEqual:
  case Preparing
  case ReadyForPublish(generation: SessionGeneration)

private enum RetirePhase derives CanEqual:
  case DrainingSession
  case SlotOnly

private enum ResizePhase derives CanEqual:
  case Steady(lastResizedAt: Option[WorkerTime])
  case Growing(candidate: SlotId, phase: JoinPhase, lastResizedAt: Option[WorkerTime])
  case Retiring(leaving: SlotId, phase: RetirePhase, lastResizedAt: Option[WorkerTime])

private enum SlotActivity derives CanEqual:
  case Cold
  case Warming
  case Ready(credit: ReadyCredit)
  case Reserved(reservationId: ReservationId)
  case Running(workId: WorkId, startedAt: WorkerTime)

/** Authoritative per-slot state in the controller. Joining/Leaving live exclusively in ResizePhase;
  * `idleSince` on Member survives Cold after WorkerSpec.idleTimeout (J215-8).
  */
private enum Lane derives CanEqual:
  case Outside(supervisor: WorkerSupervisor)
  case Member(supervisor: WorkerSupervisor, idleSince: WorkerTime, activity: SlotActivity)

private enum WorkState derives CanEqual:
  case Queued(owner: Option[SlotId], submittedAt: WorkerTime)
  case Reserved(reservationId: ReservationId, submittedAt: WorkerTime)
  case Running(slot: SlotId, startedAt: WorkerTime)
  case Settled

/** Single authoritative reservation record referenced by ReservationId from both SlotActivity and WorkState. */
private final case class Reservation(
    id: ReservationId,
    workId: WorkId,
    slot: SlotId,
    credit: ReadyCredit,
    revision: MembershipRevision
)

private enum PoolPhase[+Q, +A]:
  case Open[Q, A](
      revision: MembershipRevision,
      resize: ResizePhase,
      lanes: Vector[Lane], // indexed 0..maximum-1; active Membership derived from Member lanes!
      work: Map[WorkId, WorkRecord[Q, A]],
      reservations: Map[ReservationId, Reservation],
      interactive: Queue[WorkId],
      batch: Queue[WorkId],
      blocked: Queue[WaiterRecord[Q, A]],
      nextCreditOrder: CreditOrder,
      nextReservationId: ReservationId,
      timerGen: TimerGeneration
  ) extends PoolPhase[Q, A]
  case Stopping[A](
      pendingReap: Set[SlotId],
      done: SharedSignal[Unit]
  ) extends PoolPhase[Nothing, A]
  case Stopped extends PoolPhase[Nothing, Nothing]
```

**Why contradictory states are unrepresentable (`J215-1`, `J215-4`, `J215-5`, `J215-8`):**
1. **Derived membership (`J215-1`):** Published `Membership` is derived strictly from `lanes.zipWithIndex.collect { case (Lane.Member(_, _, _), i) => SlotId(i) }` — it is impossible for a `Leaving` or `Outside` lane to appear in `Membership`.
2. **Exclusive resize ownership (`J215-1`):** `Joining` and `Leaving` states exist ONLY inside `ResizePhase.Growing` / `ResizePhase.Retiring` (whose lane entry stays `Lane.Outside(supervisor)` until published or reaped). At most one resize can exist, and `Ready(credit)` exists ONLY inside `Lane.Member` (and is installed only by the controller transition when `supervisor.state` is `SupervisorState.Ready`).
3. **Single reservation record & duplicate-delivery immunity (`J215-1`, `J215-5`):** `reservations: Map[ReservationId, Reservation]` is the sole record of in-flight reservations. When a slot receives `Reserve(reservationId, credit, ...)`:
   - If `credit.order <= consumed` or `reservationId` was already handled -> **ignore** (no `ReservationRefused`, zero chance of false reassignment or replay!).
   - Otherwise advance `consumed = credit.order`; if `credit.generation != currentGeneration` or the slot is not `Ready` with a `Live` session -> emit definite `ReservationRefused(reservationId)`.
   - Controller handles `ReservationRefused(reservationId)` ONLY if `reservations.contains(reservationId)` and the entry is still `WorkState.Reserved(reservationId)` — removing the reservation and returning `WorkState` to `Queued(currentOwner(request), submittedAt)` at its exact original queue position and deadline.
4. **Logical-slot inactivity across session retirement (`J215-8`):** `idleSince: WorkerTime` lives on `Lane.Member`, NOT inside `SlotActivity.Ready`. When `WorkerSpec.idleTimeout` retires an idle session (`Ready -> Cold`), `idleSince` is preserved untouched; it resets to `now` only when work actually targets or runs on that slot. Elastic retirement fires at `max(idleSince.plus(policy.idle), lastResizedAt.plus(policy.cooldown))` even after earlier session retirement.
5. **Shutdown settles EVERY outstanding caller including `Running` (`J215-4`):** On `seal()`, `PoolPhase.Open -> Stopping(pendingReap, done)` atomically completes the one-shot `SharedSignal[Result[ManagedPoolError, A]]` of EVERY `blocked` waiter, EVERY `Queued`/`Reserved` item, AND EVERY `Running` active item with `Result.fail(ManagedPoolError.Stopping)` (so a racing late `CallReply` cannot overwrite `Stopping`), computes `pendingReap` as every slot with a live/spawning/retiring session (including `Growing` candidate and `Retiring` leaving slot), dispatches `Shutdown` to all of them, and completes `done` only when `pendingReap` becomes empty (`Stopping -> Stopped`).

#### 2. Single-Owner Per-Slot Session Lifecycle (`J215-2`)

Each logical slot runs a dedicated scoped fiber (`SlotDriver`) owning one `SlotSessionState`:
```scala
private enum SlotSessionState[+Q, +A]:
  case Empty(generation: SessionGeneration, consumed: CreditOrder)
  case Spawning(generation: SessionGeneration, consumed: CreditOrder, task: Fiber[Unit, Any])
  case Live[Q, A](
      generation: SessionGeneration,
      consumed: CreditOrder,
      session: ManagedSession[Q, A],
      releaseHandle: SharedSignal[Unit], // triggers single-owner Scope teardown
      exitComplete: SharedSignal[Unit],
      active: Option[ActiveCall]
  ) extends SlotSessionState[Q, A]
  case ExitedWhileBusy(
      generation: SessionGeneration,
      consumed: CreditOrder,
      active: ActiveCall
  )
  case TearingDown(generation: SessionGeneration, consumed: CreditOrder, exitComplete: SharedSignal[Unit])
  case Closed
```

**Single-owner `Scope.acquireRelease` guarantee (`J215-2`):**
- Each spawned session runs inside its own child `Scope.run` fiber:
  ```scala
  Scope.run {
    Scope.acquireRelease(driver(slot))(session =>
      teardownSession(session, spec.stopGrace) // uninterruptible close -> stopGrace -> kill -> waitExit
    ).map { session =>
      // 1. Run initialize() bounded by spec.callTimeout (aborting exits Scope -> runs teardownSession ONCE).
      // 2. Atomically publish Live(session, releaseHandle, exitComplete) to slot state;
      //    if slot is no longer Starting (cancelled/stopped/stale gen), return immediately so Scope runs teardownSession ONCE.
      // 3. Park on `releaseHandle.await` (or `session.waitExit()`) until shutdown/retire/kill/exit completes.
    }
  }
  ```
- **Why double-release and leaked sessions are impossible:** There is NO separate `AtomicRef` cleanup competing with `Live`. The child `Scope.acquireRelease` is the **sole** executor of `teardownSession(session, stopGrace)`. Every termination path (`CloseWorkerInput`, `KillWorker`, `Shutdown`, `HandshakeOk` in wrong state, or interruption during `initialize()`) signals `releaseHandle` (or exits the scope) and awaits `exitComplete`. Calling `close`/`kill` cannot run twice, and `shutdown` returns only after every slot's `exitComplete` settles.
- **Partial driver acquisition note:** If `driver(slot)` is interrupted before returning a `ManagedSession`, the caller-provided `driver` is responsible for releasing any partial internal handle it created; once `driver(slot)` returns `ManagedSession`, `Scope.acquireRelease` owns teardown unconditionally.

---

### CLK-1. Single-authority `Clock.Deadline` without two-read skew (Call)

**Constraint:** `J215-6` demonstrated that computing `clock.readTime + deadline.timeLeft` across two reads shortens a deadline if virtual time advances between the reads, and millisecond truncation mis-fires at fractional boundaries.

**Decision:**
- Keep the caller's `Clock.Deadline` as the **single authority** for `WaitUntil(limit)` and request `deadline: Option[Clock.Deadline]` (matching `AvailableWorkers.scala`).
- Never project `deadline` into a separate `WorkerTime`. Instead, each deadline watcher sleeps for `remaining = min(admissionLeft, requestLeft)` via `ActorClock`, wakes, and **re-reads `deadline.timeLeft == Duration.Zero`** under the pool monitor before committing `Expired(Admission | Queued | Execution)`.
- **Clock-domain contract:** Callers must construct `Clock.Deadline` values from the same active Kyo `Clock` (`Clock.live`, `Clock.withTimeControl`, or `ActorTestClock.run`) under which the `ManagedPool` runs. Inside `ActorTestClock.run`, `ActorTestClock` updates Kyo's `Clock.TimeControl` monotonically on every `advance`, so `Clock.deadline(...)`, `deadline.timeLeft`, and `ActorClock` share one coherent timeline without millisecond truncation.
- Controller wakeup timers (`threshold`, `cooldown`, `idle`, `backoff`) use a single active sleeper tagged by `TimerGeneration`, cancelled and replaced on every reconcile.

---

### DIR-1. Immutable, alias-free `ServiceDirectory[Q, A]` and `ServiceName` (Owner)

**Constraint:** `R619` and `J215-9` require unconditional admission and queue isolation between registered services; allowing two distinct `ServiceName`s to point to the same `ManagedPool` instance would silently violate isolation.

**Decision (Owner — intentional strengthening over upstream under Rule 4):**
- `ServiceDirectory.of[Q, A](entries: Seq[(ServiceName, ManagedPool[Q, A])]): Result[ServiceError, ServiceDirectory[Q, A]]` rejects:
  1. Duplicate `ServiceName` -> `ServiceError.DuplicateService(name)`
  2. Duplicate `ManagedPool` instance identity (`eq`) under a different name -> `ServiceError.DuplicatePool(existing = firstName, duplicate = secondName)`
- Public API:
```scala
final class ServiceDirectory[Q, A] private (
    private val order: Vector[ServiceName],
    private val pools: Map[ServiceName, ManagedPool[Q, A]]
):
  def services: Vector[ServiceName]
  def lookup(name: ServiceName): Result[ServiceError, ManagedPool[Q, A]]
  def call(
      name: ServiceName,
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ServiceCallError])
  def shutdown: Unit < Async
```

---

### PERF-1. Performance & ergonomics discipline (Call)

- Zero-allocation `opaque type` wrappers for `SlotId`, `CallId`, `RestartCount`, `KeyHash`, `RendezvousScore`, `MembershipRevision`, `SessionGeneration`, `CreditOrder`, `TimerGeneration`, `ReservationId`, `WorkerTime`, `ServiceName`, and `ActorCount`.
- Zero-allocation `@tailrec` loop in `Membership.select`; zero metrics/event allocation when `measure = None` / `observe = None`.
- Single active controller timer (`TimerGeneration`) and single active slot timer per logical slot.
- Ergonomic `ManagedSession.inMemory` / `fromWorkerSession` and `WorkerSpec.default.with*` builders.

---

### TCK-1. Clear proof boundary: public TCK vs internal laws & white-box races (Call)

Addressing `J215-15`, verification is partitioned cleanly by observability:

| Proof Layer | Module & Targets | What It Proves |
| --- | --- | --- |
| **Pure laws & compile-negative tests** | `moon-lander-actors` (`src/test/scala`, JVM/JS/Native) | `RendezvousAndPolicyLaws` (exact MoonBit vectors, 1,008-key law, `SlotId`/`KeyHash`/`TimerGeneration`/`WorkerTime`/`MembershipRevision` overflow & substitution compile-negative checks, `ServiceName` rules); `WorkerSupervisorLaws` (full policy-by-failure matrix across `Temporary`/`Transient`/`Permanent`, backoff & window boundaries, `FinalReply`, `PriorityCallQueue`); `ManagedPoolStateLaws` (derived membership, single resize, `ReservationId` uniqueness, duplicate reservation ignored, logical-slot `idleSince` across `Cold`, permit conservation, irreversible shutdown). |
| **White-box deterministic gated races** | `moon-lander-actors` (`ManagedPoolBoundaryTest`, JVM/JS/Native) | Gated interruption after `driver`, during `initialize`, at publication, and during `teardownSession` (single acquire/release/exit); duplicate/stale reservation command delivery with delayed acceptance (no replay); definite `ReservationRefused` preserving queue order & deadline; stale `HandshakeOk` after failed growth or shutdown; `ProcessExited` strictly before buffered `CallReply`; two-read deadline interleaving & fractional boundaries; shutdown racing late `CallReply` on `Running` call. |
| **Black-box public TCK** | `moon-lander-actors-tck` (`ElasticWorkerContract`, `ServiceDirectoryContract`, `ElasticWorkerGuideExamples`, JVM/JS/Native) | Every publicly observable scenario of `R613`–`R619` via `ManagedWorkerPlatform`, `ManagedPool`, `ManagedSession`, `Membership`, `ElasticPolicy`, `WorkerSpec`, `ServiceName`, and `ServiceDirectory` (including full managed admission parity: `Overloaded` on excess waiters, FIFO promotion, cancellation after wake, both `WaitUntil`/deadline orders, reusable initialization after caller expiry, expiry at exact dispatch, both Atlas/Luna cold-contention orders, session `idleTimeout < elastic.idle` retirement, `stopGrace` kill fallback, `DuplicatePool` rejection, and `ManagedSession.inMemory` concurrent `waitExit` observers). Also includes a source-compatibility compile check keeping an unchanged legacy `ActorPlatform` implementation compiling. |
| **User-journey BDD & guide sync** | `modules/acceptance` (JVM `cucumber-scala`) | `elastic_workers_and_service_pools.feature` covering all `@j215.*` steps and `ElasticWorkerGuideSyncTest` requiring every Scala code fence in `website/docs/journeys/elastic-workers.md` to have a unique verified fixture ID. |

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| `ManagedSession.waitExit` completing concurrently with `invoke` returning a buffered final reply (`R613`). | `SlotSessionState.ExitedWhileBusy` clears session ownership without failing `active`; `CallReply` delivers the buffered reply and feeds `FinalReply` to `WorkerSupervisor`. Verified in gated race test and TCK. |
| Candidate `Joining` slot finishing initialization right as demand clears or shutdown begins (`R614`, `R616`). | Controller re-checks `pressure` before publishing `Growing -> Member`; if demand cleared, transitions `Growing -> Retiring` and signals `releaseHandle`. If pool is `Stopping`/`Stopped`, scope teardown runs once without touching membership. |
| Keyed call starting on slot 1 while an earlier call for the same key is still running on slot 0 (`R616`). | Controller checks all `Member` lanes (`Reserved` or `Running` with `sameKey`) whenever `revision > MembershipRevision.initial` before issuing a reservation. |
| Clock-domain mismatch if a caller passes a `Clock.Deadline` created outside the pool's active `Clock` (`J215-6`). | Documented clock-domain contract; single-authority `deadline.timeLeft` checks prevent two-read skew under `Clock.live`, `Clock.withTimeControl`, and `ActorTestClock.run`. |
| J2.16 will add `coalesce`, `ProgressivePool`, `RetryPolicy`, and `HeartbeatSpec`. | `WorkerSpec` and `ManagedSession` use private constructors + `with*` builders (no case-class extractor break), and `ManagedPool.call` / `ServiceDirectory.call` accept additive defaulted parameters cleanly. |
