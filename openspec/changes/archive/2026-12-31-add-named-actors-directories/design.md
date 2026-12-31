# Design

## Context

The [named discovery journey](proposal.md) needs checked actor names,
per-scope atomic name reservation, process-unique lifetime addresses carrying
an optional name, and immutable typed directories. Today `moon-lander-actors`
starts anonymous actors directly against Kyo's ambient `Scope` with a
publicly constructible `final class ActorAddress`, and has no `ActorName`,
`ActorScope`, or `Directory[M]`. Because Kyo's `Scope` is a finalizer queue
rather than a key-value namespace, per-scope name reservations require an
explicit scope-owned handle (`ActorScope`) bound to a Kyo `Scope` just like
`RuntimeEvents` in J2.10. See [specs/actors/spec.md](specs/actors/spec.md)
for requirements `R590`–`R602`.

## Goals / Non-Goals

**Goals:**
- Provide zero-allocation checked `ActorName` and `CodePoint` value types with
  exact upstream validation order and non-fabricable typed diagnostics.
- Make `ActorAddress` genuinely private-constructor, monotonic, process-unique,
  and name-aware across JVM, Scala.js, and Scala Native without breaking
  existing anonymous `ActorRuntime` or `ReceiveRuntime` call sites.
- Deliver explicit `ActorScope` (via `ScopeRuntime.openScope` / `scope`,
  available on `Actors` and `RuntimeEvents.runtime`) with atomic
  reservation-and-launch, `ActorSetup` atomic acquire/release cleanup,
  explicit `PendingStart.cancel` for deterministic cancel-and-reuse under Kyo
  RC7, strict lifecycle event ordering, and typed `StartError`.
- Provide immutable `Directory[M]`, invariant `Lookup[M]`, and genuinely
  private-constructor `NameConflict[M]` with compile-time protocol safety,
  exact-address set laws, cross-compiled guide examples, and zero lifetime
  side effects.

**Non-Goals:**
- Changing anonymous `ActorRuntime.start` / `ReceiveRuntime.startReceive`
  signatures or requiring a scope/directory for anonymous actors.
- Changing Scala's existing actor-local sibling failure isolation policy.
- Implementing automatic responders, serialized service actors, message
  destinations, scoped topics (J2.14), or `actor-workers` named service pools
  (J2.15).
- Modifying `conformance/lock.json` or the 50-case shared MoonSpec kit.

## Decisions

### NAM-1. Checked `ActorName`, `CodePoint`, and non-fabricable diagnostics (Call)

Follow the plain-type gate (`J213-9`) and upstream `name.mbt` (where only
`ActorName::parse` can create `InvalidName`).

```scala
final class InvalidCodePoint private (val input: Int) derives CanEqual:
  override def equals(other: Any): Boolean
  override def hashCode(): Int
  override def toString: String
object InvalidCodePoint:
  def unapply(error: InvalidCodePoint): Some[Int] = Some(error.input)
  private[actors] def reject(input: Int): Option[InvalidCodePoint] =
    if Character.isValidCodePoint(input) then None else Some(new InvalidCodePoint(input))

opaque type CodePoint = Int
object CodePoint:
  given CanEqual[CodePoint, CodePoint] = CanEqual.derived
  def of(input: Int): Result[InvalidCodePoint, CodePoint] =
    InvalidCodePoint.reject(input) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(input)
  def fromChar(c: Char): CodePoint = c.toInt
  extension (cp: CodePoint) def value: Int = cp

enum NameRule derives CanEqual:
  case Empty
  case TooLong
  case FirstNotLetter(codePoint: CodePoint)
  case InvalidCharacter(codePoint: CodePoint)

final class InvalidActorName private (val input: String, val rule: NameRule) derives CanEqual:
  def reason: String
  def message: String
  override def equals(other: Any): Boolean
  override def hashCode(): Int
  override def toString: String
object InvalidActorName:
  def unapply(error: InvalidActorName): Some[(String, NameRule)] = Some((error.input, error.rule))

opaque type ActorName = String
object ActorName:
  val MaxLength: Int = 128
  given CanEqual[ActorName, ActorName] = CanEqual.derived
  given Ordering[ActorName] = Ordering.String
  def parse(text: String): Result[InvalidActorName, ActorName]
  extension (name: ActorName) def value: String = name
```

`InvalidCodePoint` and `InvalidActorName` have genuinely `private`
constructors — callers can read fields and pattern-match via `unapply`, but
cannot fabricate contradictory diagnostics such as
`InvalidActorName("worker", NameRule.Empty)` or `InvalidCodePoint(65)`.
`ActorName.parse` lives in the same file (`ActorName.scala`) so only its
checked validation paths instantiate `InvalidActorName`. `ActorName.parse`
checks rules in exact upstream order: `Empty`, then `TooLong` using
`text.codePointCount(0, text.length) > 128`, then `FirstNotLetter` on
`text.codePointAt(0)`, then `InvalidCharacter` walking by
`Character.charCount(cp)`, formatting via `moonrockz.lander.core.Quoted`.
Valid names stay zero-allocation `String` wrappers with no trimming or
normalization.

### ADR-1. Monotonic genuinely private-constructor `ActorAddress` (Call)

Replace `final class ActorAddress` with a genuinely `private` constructor
(`J213-7`) backed by a process-wide monotonic
`java.util.concurrent.atomic.AtomicLong` wrapped in
`private[actors] opaque type AddressSequence = Long`.

```scala
final class ActorAddress private (
    private[actors] val id: AddressSequence,
    val name: Option[ActorName]
) derives CanEqual:
  override def equals(other: Any): Boolean
  override def hashCode(): Int
  override def toString: String // "actor#7" or "actor#7(counter)"

object ActorAddress:
  private[actors] given Ordering[ActorAddress] = (a, b) => a.id.compareTo(b.id)
  private[actors] def next(name: Option[ActorName] = None): ActorAddress =
    new ActorAddress(AddressSequence.next(), name)
```

Because the constructor is `private` (not `private[actors]`), no code —
not even in `moonrockz.lander.actors` or `moonrockz.lander.actors.tck` —
can fabricate an address reusing an existing `id` with a different `name`.
Only `ActorAddress.next(name)` creates addresses, always minting a fresh
monotonic sequence ID across JVM, Scala.js, and Scala Native. `equals` and
`hashCode` compare `id.value` alone. No inverse parser exists.
`ReceiveActor[M, A]` gains `final def address: ActorAddress = ref.address`.

### DIR-1. Immutable exact-address `Directory[M]`, invariant `Lookup[M]`, and private `NameConflict[M]` (Call)

```scala
final class NameConflict[M] private (
    val name: ActorName,
    val refs: Vector[ActorRef[M]]
):
  // Guaranteed invariant: refs.size >= 2, distinct addresses, all named `name`.
  // Order-independent equality by (name, refs.map(_.address).toSet).

object NameConflict:
  private[actors] def fromMatches[M](
      name: ActorName,
      candidates: Vector[ActorRef[M]]
  ): Option[NameConflict[M]] =
    val valid = candidates
      .filter(_.address.name.contains(name))
      .distinctBy(_.address)
      .sortBy(_.address)
    if valid.size >= 2 then Some(new NameConflict(name, valid)) else None

enum Lookup[M]:
  case Missing[M]() extends Lookup[M]
  case Found(ref: ActorRef[M])
  case Ambiguous(conflict: NameConflict[M])

final class Directory[M] private (
    private val members: Map[ActorAddress, ActorRef[M]]
):
  def size: ActorCount
  def isEmpty: Boolean
  def nonEmpty: Boolean
  def addresses: Set[ActorAddress]
  def resolve(address: ActorAddress): Option[ActorRef[M]]
  def lookup(name: ActorName): Lookup[M]
  def add(ref: ActorRef[M]): Directory[M]
  def remove(ref: ActorRef[M]): Directory[M]
  def union(other: Directory[M]): Directory[M]
  def difference(other: Directory[M]): Directory[M]
  inline def +(other: Directory[M]): Directory[M] = union(other)
  inline def -(other: Directory[M]): Directory[M] = difference(other)

object Directory:
  def empty[M]: Directory[M]
  def of[M](ref: ActorRef[M]): Directory[M]
  given [M]: CanEqual[Directory[M], Directory[M]] = CanEqual.derived
```

Key design choices:
- **Compilable invariant `Lookup[M]` (`J213-8`):** `case Missing[M]() extends Lookup[M]`
  compiles on Scala 3.9.0 while keeping `Lookup[M]`, `Directory[M]`, and
  `NameConflict[M]` strictly invariant in `M` (matching `ActorRef[M]`).
- **Genuinely private `NameConflict` (`J213-7`):** `NameConflict` has a
  `private` constructor and its only factory `fromMatches` enforces
  `>= 2` distinct addresses all matching `name`. Neither external consumers
  nor `moonrockz.lander.actors.tck` can construct an invalid conflict.
- **Plain-type gate:** `Directory.size` returns `ActorCount` (non-negative
  snapshot count); `Directory.addresses` returns `Set[ActorAddress]`.
- **Set-membership equality:** `Directory.equals` and `hashCode` delegate to
  `members.keySet`, so insertion or union order never affects equality and
  duplicate references collapse to one member without ambiguity.
- **Same-type operators only (`R602`):** `+` and `-` accept only
  `Directory[M]`. A single reference participates via `Directory.of(ref)`.
  No heterogeneous `Directory[M] + ActorRef[M]` operator exists.
- **Performance:** `add`, `remove`, and `resolve` are O(1) effective time on
  Scala's immutable `HashMap`; `union` and `difference` short-circuit on
  empty operands; `lookup` iterates `members.valuesIterator` and sorts only
  when `size >= 2`.

### SCP-1. Explicit `ActorScope`, `PendingStart`, `ActorSetup`, and `ScopeRuntime` (Owner)

Upstream `@actors.scope(scope => ...)` passes an explicit owner scope holding
a per-scope name table. Because Scala's `Actors` is a stateless singleton
using Kyo's ambient `Scope`, storing names on `Actors` would create a global
registry violating `R592` and `R593`. We therefore introduce `ScopeRuntime`,
`ActorScope`, `PendingStart`, and `ActorSetup`:

```scala
enum StartError derives CanEqual:
  case ScopeClosed
  case NameInUse(name: ActorName)

enum RegistrationOutcome derives CanEqual:
  case Registered, AlreadyClosed

trait ActorSetup:
  /** Acquire a resource and register its LIFO cleanup atomically under cancellation masking.
    * If setup has already closed/frozen, `release` runs immediately and acquisition fails.
    */
  def acquireRelease[A](acquire: => A < (Async & Abort[Throwable]))(
      release: A => Unit < (Async & Abort[Throwable])
  ): A < (Async & Abort[Throwable])

  /** Register an independent LIFO cleanup callback. Returns AlreadyClosed after init ends. */
  def onStop(
      cleanup: => Unit < (Async & Abort[Throwable])
  ): RegistrationOutcome < Sync

/** In-flight asynchronous initialization owned by an ActorScope. */
trait PendingStart[M]:
  /** Wait for initialization and handoff, returning the ready actor handle. */
  def await: Actor[M] < (Async & Abort[StartError | Throwable])

  /** Cancel initialization, run registered cleanup, commit terminal state, release the name
    * reservation, and return only after cleanup and release have completed.
    */
  def cancel: Unit < Async

trait ActorScope:
  def start[S, M](
      initial: S,
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Abort[StartError])

  def beginWith[S, M](
      init: ActorSetup => S < (Async & Abort[Throwable]),
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanupLimit: TimeLimit = ActorCleanup.defaultLimit,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): PendingStart[M] < (Sync & Abort[StartError])

  final def startWith[S, M](
      init: ActorSetup => S < (Async & Abort[Throwable]),
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanupLimit: TimeLimit = ActorCleanup.defaultLimit,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Async & Abort[StartError | Throwable]) =
    beginWith(init, name, mailbox, cleanupLimit, payload)(handle).map(_.await)

  def startReceive[M, A](
      program: Receive[M, A],
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  ): ReceiveActor[M, A] < (Sync & Abort[StartError])

trait ScopeRuntime:
  def openScope: ActorScope < (Scope & Sync)
  final def scope[A, S](body: ActorScope => A < (Async & S)): A < (Async & S) =
    Scope.run(openScope.map(body))
```

**Why `PendingStart.cancel` (`J213-1`):** In Kyo 1.0.0-RC7, `Scope.run` runs
asynchronous finalizers on a detached fiber when the enclosing fiber is
interrupted, so `Fiber.interruptAwait` on `startWith` returns before detached
async cleanup completes. `beginWith` returns `PendingStart[M]` synchronously
after atomic reservation and launch:
- Calling `pending.cancel` transitions startup to aborted, interrupts `init`,
  and **explicitly awaits `ended`** (cleanup + terminal commit + name release)
  before returning, so immediate reuse of `name` is 100% deterministic across
  JVM, Scala.js, and Scala Native even when cleanup is gated behind a promise.
- Interrupting `pending.await` / `startWith` via `Fiber.interruptAwait` still
  triggers cancellation via `Sync.ensure` so cleanup runs once and the name is
  released, and `ActorScope.close` awaits every live or initializing entry's
  `ended` before exiting.

`LocalRuntime` mixes in `ScopeRuntime`, and `RuntimeEvents.runtime` widens to
`ActorRuntime & ReceiveRuntime & ScopeRuntime`. `ActorCleanup.defaultLimit`
exposes the shared five-second default cleanup limit.

#### Scope ownership lifecycle (`J213-5`)

`ActorScope` has one leaf lock and one encapsulated state machine
`ScopeState[Entry]` backed by `LiveRegistry[Entry]` whose constructor is
genuinely `private`:

```scala
final private[actors] class LiveRegistry[+Entry] private (
    private val members: Map[ActorAddress, Entry],
    private val byName: Map[ActorName, ActorAddress]
):
  def reserve[E >: Entry](
      address: ActorAddress,
      entry: E
  ): Either[StartError, LiveRegistry[E]]
  def release(address: ActorAddress): LiveRegistry[Entry]
  def entries: Vector[Entry]
  def contains(address: ActorAddress): Boolean
  def ownerOf(name: ActorName): Option[ActorAddress]

private[actors] enum ScopeState[+Entry]:
  case Open(registry: LiveRegistry[Entry])
  case Closed
```

```mermaid
stateDiagram-v2
    [*] --> Open
    Open --> Open: reserve(addr, entry) [addr.name absent in registry]
    Open --> Open: release(addr) [remove addr; drop addr.name only if owner == addr]
    Open --> Closed: close() [capture all entries]
    Closed --> Closed: reserve(...) -> StartError.ScopeClosed
    Closed --> Closed: release(addr) -> no-op
    Closed --> Closed: close() -> empty snapshot
```

**Forbidden combinations made unrepresentable:**
- `LiveRegistry`'s constructor is `private`, so `Open` can never hold a name
  without its member entry or a mismatched `(name -> address)`. `reserve`
  derives the name strictly from `address.name`.
- A `Closed` scope carries no registry at all.
- `release(address)` drops `name` only when `byName.get(name).contains(address)`,
  so stale cleanup can never release a replacement actor's reservation.

### SCP-2. Atomic reservation-and-launch, event ordering, and release ordering (`J213-2`, `J213-3`, `J213-4`, `J213-6`)

1. **Atomic reservation-and-launch with rollback (`J213-2`):**
   `start`, `startReceive`, and `beginWith` allocate `Mailbox`, pre-launch
   `cancelSignal: Fiber.Promise[Unit, Any]`, and `ScopeEntry` (`stop: () => Unit`,
   `awaitEnded: Unit < Async`) inside a single synchronous `Sync.Unsafe.defer`
   with NO async suspension between reserving in `ScopeState` and starting the
   unscoped supervisor fiber (`ActorTask.supervisedWithCancel(cancelSignal, ...)`):
   - Reserve `(address, entry)` under `ActorScope` leaf lock. If `Closed` or
     `NameInUse`, abort immediately without launching or emitting events.
   - For `start` and `startReceive`, call `inbox.announceStarted()` under
     `EventHub -> Mailbox` BEFORE spawning the worker fiber so `Started` is
     strictly committed before any message or `Ended` event.
   - Spawn the unscoped supervisor fiber inside `try { ... } catch { case NonFatal(e) => ... }`.
     If fiber creation throws, synchronously run `inbox.abortUnlaunched()`
     (sets `Suppressed`, releases `scope.release(address)`, completes `ended`)
     and rethrow so no reservation or `scope.close` waiter can ever hang.
   - If `scope.close` or `pending.cancel` fires between reservation and fiber
     execution, `cancelSignal` is already completed and `inbox` is marked
     `Cancelling`; when the fiber begins it immediately skips user work,
     runs cleanup (if any), and finishes through the normal terminal path so
     `ended` always completes.

2. **Single-owner lifecycle event ordering (`J213-3`):**
   `Mailbox` owns an explicit `Announcement` enum protected strictly under
   `EventHub -> Mailbox` lock order:
   ```scala
   private enum Announcement:
     case Pending    // beginWith/startWith initializing; neither Started nor Ended emitted
     case Announced  // Started published; Ended MUST publish once at terminal commit
     case Suppressed // startup aborted/failed before handoff; neither event ever emitted
   ```
   - `start` / `startReceive` call `announceStarted()` (`Pending -> Announced`,
     publishing `ActorEvent.Started(address)`) before the worker starts.
   - `beginWith` / `startWith` start in `Pending`. The worker runs `init(setup)`
     and then parks behind a handoff barrier until `tryAnnounceStarted()`
     acquires `EventHub -> Mailbox`:
     - If `phase == Phase.Open && announcement == Pending && !aborted`:
       transitions `Pending -> Announced`, publishes `Started(address)`
       **inside the `EventHub` lock**, opens the handoff barrier so the
       actor loop runs, and completes `ready` with `Success(())`.
     - Otherwise (cancelled by `pending.cancel` or `scope.close`): transitions
       `Pending -> Suppressed` and aborts into cleanup without starting the
       message loop.
   - In `Mailbox.finish`, `ActorEvent.Ended(address, end.lifecycle)` is
     published **only when `announcement == Announced`** (if `Pending`, it
     transitions to `Suppressed` and emits nothing). Thus every address
     observes either 0 lifecycle events or exactly `[Started, Ended]` in
     strict order, even under arbitrary races with `scope.close`,
     `pending.cancel`, or immediate receive completion.

3. **Three-step terminal commit & release order (`J213-4`):**
   After all processing and registered cleanup complete, `Mailbox.finish`
   executes strictly in this order with zero nested locks:
   1. **Commit terminal state & event (under `EventHub -> Mailbox`):** set
      `phase = Phase.Ended(end)` and, if `announcement == Announced`, publish
      `ActorEvent.Ended(address, end.lifecycle)`. Release both locks.
   2. **Release scope membership & name (under `ActorScope` leaf lock):**
      `scope.release(address)` removes `address` from `LiveRegistry` (dropping
      `address.name` only if owned by `address`). Release leaf lock.
   3. **Wake waiters (lock-free):** complete `ended` promise (and `ready`
      promise if startup failed/aborted).

   **Invariants guaranteed:**
   - `scope.close` can never return while an actor is still `Closing` or
     before `Ended` is published (while step 1 runs, `address` is still in
     `LiveRegistry`, so `scope.close` captures it and awaits step 3 `ended`).
   - Any waiter waking from `actor.join`, `pending.cancel`, or failed
     `startWith` sees `name` already released (step 2 finished before step 3)
     and `Ended` already published (step 1 finished before step 2).
   - A replacement actor's `Started` cannot precede the old actor's `Ended`.

4. **Cancellation-safe `ActorSetup` (`J213-6`):**
   `ActorSetup` owns `SetupState`:
   ```scala
   private[actors] enum SetupState:
     case Open(steps: Vector[() => Unit < (Async & Abort[Throwable])])
     case Frozen
   ```
   - `acquireRelease(acquire)(release)` checks `SetupState`: if already
     `Frozen`, fails immediately without acquiring; otherwise runs `acquire`
     under Kyo cancellation masking (`Async.mask`), atomically registers
     `() => release(a)` under `SetupState` lock if still `Open`, or if
     `SetupState` transitioned to `Frozen` concurrently, immediately runs
     `release(a)` uninterruptibly and fails.
   - `onStop(cleanup)` appends under `SetupState` lock returning
     `RegistrationOutcome.Registered` when `Open` or
     `RegistrationOutcome.AlreadyClosed` when `Frozen`.
   - `freeze()` atomically transitions `Open(steps) -> Frozen` and returns
     `steps` once; cleanup executes `steps.reverse` under cancellation
     protection bounded by `cleanupLimit`, catching each step's `Throwable`
     so an earlier cleanup error never skips remaining registered releases,
     retaining the primary failure (or the first cleanup failure /
     `CleanupTimedOut` when primary succeeded, matching R80/R589).

### TCK-1. Black-box conformance, property laws, guide compilation, and acceptance (`J213-10`)

- **Public TCK (`DirectoryContract` in `moon-lander-actors-tck`):**
  parameterized by `def runtime: ScopeRuntime & ActorPlatform`, wired into
  `ActorsTest` across JVM, Scala.js, and Scala Native. Covers every scenario
  of `R590`–`R602` plus all 6 policy tests, 18 runtime directory tests, and 7
  acceptance functions from upstream.
- **Compile-negative boundaries (`J213-7`, `J213-8`, `J213-9`):**
  `scala.compiletime.testing.typeChecks` with positive controls from BOTH an
  unrelated consumer package (`package consumer` test file) and inside
  `moonrockz.lander.actors.tck` / `moonrockz.lander.actors`, rejecting wrong
  discovery protocol, cross-protocol `union`/`+`/`-`, heterogeneous `dir + ref`,
  bypassing `ActorName.parse`, fabricating `InvalidActorName` or
  `InvalidCodePoint`, direct `new ActorAddress(...)`, direct
  `new NameConflict(...)`, and constructing inconsistent `ScopeState`.
- **Property laws (`kyo-test-prop` in `modules/actors/src/test/scala`):**
  `ActorNameLaws`, `DirectoryLaws`, and `ActorScopeStateLaws` (generated
  transition sequences over `ScopeState`, `SetupState`, `InitPhase`, and
  `Announcement`).
- **Deterministic race & boundary tests (`ActorScopeBoundaryTest`):**
  gated probes closing `J213-1` through `J213-6` (held cleanup gate under
  `PendingStart.cancel`, reservation-vs-launch gate, handoff-vs-publish gate,
  post-release/pre-ended gate, `acquireRelease` interruption at delivery
  boundary, late `onStop` returning `AlreadyClosed`, and cleanup error not
  skipping earlier releases). Zero fixed sleeps.
- **Cross-compiled guide examples (`J213-10` / `R602`):**
  place the published J2.13 guide examples in a cross-compiled shared fixture
  (`DirectoryGuideExamples` in `modules/actors-tck`, running on JVM,
  Scala.js, and Scala Native) and verify in a JVM test that the Scala code
  blocks in `website/docs/journeys/named-actors.md` match the compiled
  fixture verbatim so introducing an unsupported heterogeneous operator in
  the guide fails the test.
- **JVM Cucumber-Scala journey (`modules/acceptance`):**
  `named_actors_directories.feature` tagged with `@j213.*` and `@R590`–`@R602`.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Widening `RuntimeEvents.runtime` to include `ScopeRuntime` breaks custom `RuntimeEvents` providers | Document the additive trait requirement in `PORTING.md`; in-repo `EventHub` inherits `ScopeRuntime` via `LocalRuntime`. |
| Kyo RC7 `Fiber.interruptAwait` returns before detached async `Scope` finalizers finish (`J213-1`) | Provide explicit `PendingStart.cancel` (awaiting `ended` after cleanup and release) alongside `startWith`, and prove the gated cleanup contract on JVM, Scala.js, and Scala Native. |
| Lock inversion between `ActorScope`, `EventHub`, `Mailbox`, and `ActorSetup` | Keep `ActorScope` and `ActorSetup` strictly leaf locks; enforce the 3-step terminal commit (`EventHub->Mailbox` commit, then `ActorScope` release, then lock-free promise wake). |
| Guide examples drifting from compiling Scala (`J213-10`) | Cross-compile `DirectoryGuideExamples` on all 3 targets and verify exact code-block match against the Markdown guide in tests. |

## Migration Plan

Additive API in `moon-lander-actors` and `moon-lander-actors-tck`. Existing
anonymous `ActorRuntime`, `ReceiveRuntime`, coordination, events, scheduling,
workers, and eventing code compiles unchanged. Rollback removes the new files
and reverts the `ActorAddress`, `Mailbox`, `LocalRuntime`, and `RuntimeEvents`
additions cleanly with no persisted state or lock changes.
