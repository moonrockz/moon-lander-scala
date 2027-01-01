# Design

## Context

`moon-lander-actors` already implements bounded FIFO mailboxes, one-shot `Reply[A]`, `ActorClock`/`ActorTestClock`, composable stack-safe `Receive[M, A]`, `ActorName`, monotonic private-constructor `ActorAddress`, `Directory[M]`, and `ActorScope` (`R76`–`R80`, `R581`–`R602`). See [proposal.md](proposal.md) for motivation, the J2.14 user journey, and the owner's Rule 4 parity decisions.

This design resolves all 10 findings from adversarial review `j214-design` (`J214-1`–`J214-10`) before implementation:
- Compiler-proven `ScopeRuntime.scope[E, A]` without Kyo RC7's missing `Isolate[Abort[E], Async, Abort[E]]` (`J214-1`).
- `ScopeState.Closing` with shared settlement, interruption-protected `scopeFailed` waits, and unconditional post-race close across normal return, body abort, sibling failure, concurrent close, and outer interruption (`J214-2`).
- Two-phase `Mailbox` termination (`Phase.ProcessingEnded(outcome)` before child teardown and cleanup, then `Phase.Ended(finalOutcome)` with `ActorEnd.MailboxClosed`) (`J214-3`, `J214-7`).
- Cumulative cleanup budget with guaranteed acquired-resource release and explicit ambient vs structured cleanup precedence (`J214-4`).
- Atomic `SubLink` CAS + insertion under `Topic`'s lock with zero nested locks (`J214-5`).
- Delegated `Destination.ask` preserving `Origin.Asked` identity through `ActorRef`, forwarding references, and `contramap`, plus single-deadline external asks (`J214-6`).
- Full 90-scenario parity mapping (`R603`–`R612`), compiler-clean Scala 3.9.0 snippets (`J214-8`), compatible `CleanupTimedOut` extractor (`J214-9`), and explicit source-aware `port check` verification (`J214-10`).

## Goals / Non-Goals

**Goals:**
- Provide zero-boilerplate `RequestActor[Req, Res]` and heterogeneous serialized `ServiceRef[S]` built on `ActorScope` / `Mailbox` with zero closure/state leakage on `close`.
- Provide zero-queue contravariant `Destination[-M]` unifying `ActorRef`, `Reply`, Kyo `Channel`, and custom functions with delegated `ask`/`tryAsk` semantics.
- Provide single-state-machine `Topic[M]` with ordered snapshot delivery, admission backpressure, closed-destination pruning, and race-free scope-bound `TopicSubscription` cleanup.
- Model `ActorScope` structured failure and shutdown in one authoritative state machine (`Open`, `Failing`, `Closing`, `Closed`) so sibling cancellation, body interruption, parent-child teardown before parent `join`, concurrent close, and cleanup timeout/failure precedence are deterministic across JVM, Scala.js, and Scala Native.
- Close all remaining pinned `actors` behavioral gaps so `actors` reaches `ported` on JVM, Scala.js, and Scala Native under `PORTING.md` rules 1–4.

**Non-Goals:**
- Changing ambient `ActorRuntime.start` / `ReceiveRuntime.startReceive` actor-local failure isolation (`R76`–`R80` and `R581`–`R589` stay intact under Rule 4 owner decision).
- Adding `ActorAddress` fields to `ActorError` / `ActorEnd` (omitted under Rule 4 owner decision to preserve API compatibility across `moon-lander-actors` and `moon-lander-eventing`).
- Adding elastic worker pools, named service pools, or retries (`actor-workers`, J2.15).
- Adding any new external or Kyo dependencies beyond `kyo("kyo-core")` and `moon-lander-core`.

## Decisions

Worked example carried through the journey: a `ScopeRuntime.scope` starts a `RequestActor[Int, Result[String, Int]]` validator, a `ServiceRef[Account]` ledger, a `Topic[AuditEvent]` channel subscribed by an actor destination adapted via `Destination.contramap`, and a parent receive actor spawning a child actor in `context.scope`.

### RES-1. Automatic `RequestActor[Req, Res]` (Call)

`ActorRuntime.respond` stays intact for existing ambient callers (such as `EventPayloadCases`). On `ActorScope`, `respond` returns an opaque handle `RequestActor[Req, Res]` whose internal `RequestEnvelope[Req, Res]` is `private` to `moonrockz.lander.actors`, so callers never see reply plumbing or queued requests:

```scala
trait RequestActor[Req, Res]:
  def address: ActorAddress
  def status: ActorStatus < Sync
  def ask(request: Req, wait: WaitPolicy = WaitPolicy.default): Res < (Async & Abort[ActorError])
  final def tryAsk(
      request: Req,
      wait: WaitPolicy = WaitPolicy.default
  ): Maybe[Res] < (Async & Abort[ActorError]) =
    Abort.run[ActorError](ask(request, wait)).map {
      case Result.Failure(ActorError.TimedOut(_)) => Absent
      case result => Abort.get(result).map(Present(_))
    }
  def close: Unit < Sync
  def drain: ActorEnd < Async
  def cancel: ActorEnd < Async
  def join: ActorEnd < Async
```

`ActorScope.respond`:
```scala
def respond[Req, Res](
    name: Option[ActorName] = None,
    mailbox: MailboxPolicy = MailboxPolicy.default,
    cleanup: ActorCleanup = ActorCleanup.None,
    payload: PayloadPolicy[Req] = PayloadPolicy.default
)(
    handler: Req => Res < (Async & Abort[Throwable])
): RequestActor[Req, Res] < (Sync & Abort[StartError])
```

- **State & lifecycle:** Delegates 100% of lifecycle state to its single owned `Actor[RequestEnvelope[Req, Res]]` inside the `ActorScope` — zero duplicate state fields.
- **Payload privacy:** `payload.contramap(_.request)` ensures only `Req` is ever disclosed on undelivered events, never `Reply[Res]`.
- **Error semantics:** Returning a failure inside `Res` (e.g. `Result.fail(reason)`) sends that value via `reply.send` and continues `Next.Continue(())`. Aborting in `handler` commits `ProcessingEnded(Failed(cause))` before cleanup (`MBX-1`), waking in-flight, queued, and blocked callers with `ActorError.Failed(cause)`, and fails the owner `ActorScope` (`OWN-1`).
- **Close:** Calls `actor.close.unit` (discarding the internal envelope vector so no `Reply[Res]` or `RequestEnvelope` leaks).

### SVC-1. Serialized `ServiceRef[S]` without closure or state leakage (Call)

On `ActorScope`, `create` owns a private service value `S` on one actor mailbox and returns `ServiceRef[S]`:

```scala
trait ServiceRef[S]:
  def address: ActorAddress
  def status: ActorStatus < Sync
  def ask[R](
      operation: S => R < (Async & Abort[Throwable]),
      wait: WaitPolicy = WaitPolicy.default
  ): R < (Async & Abort[ActorError | Throwable])
  def tell(
      operation: S => Unit < (Async & Abort[Throwable])
  ): Unit < (Async & Abort[ActorError])
  def close: Unit < Sync
  def drain: ActorEnd < Async
  def cancel: ActorEnd < Async
  def join: ActorEnd < Async
```

`ActorScope.create`:
```scala
def create[S](
    service: S,
    name: Option[ActorName] = None,
    mailbox: MailboxPolicy = MailboxPolicy.default,
    cleanup: ActorCleanup = ActorCleanup.None
): ServiceRef[S] < (Sync & Abort[StartError])
```

- **Heterogeneous returns without casts:** Internal message type is `private final case class ServiceCall[S](run: S => Unit < (Async & Abort[Throwable]))`.
  - `ask[R]` creates `Reply[Result[Throwable, R]]` via `actor.ref.ask`, runs `Abort.run[Throwable](operation(service))` inside the actor task, sends the `Result` to the reply port, and **always returns `Next.Continue(())`** so an `ask` error is delivered to that caller without ending the service and preserving mutations made before the error.
  - `tell` enqueues `ServiceCall(operation)` directly via `actor.ref.send`. An uncaught error from `operation` propagates out of the actor handler, ending the service with `ActorEnd.Failed(cause)`, running cleanup once, and failing the owner `ActorScope` (`OWN-1`).
- **Zero leakage:** `ServiceRef` does not expose `ActorRef[ServiceCall[S]]`, uses `PayloadPolicy.omit` (`J214-8`) so closures are never disclosed to runtime events, and `close` calls `actor.close.unit` so queued closures and `S` are never returned.
- **State & lifecycle:** Delegates 100% of lifecycle state to its single underlying `Actor[ServiceCall[S]]` — no second state machine.

### DST-1. Typed `Destination[-M]`, `SendOutcome`, and Delegated `ask` (Owner)

Add `ActorError.DestinationClosed` to `ActorError`, add `SendOutcome` (`Admitted`, `Rejected` — replacing plain `Boolean` on custom send functions per the plain-type gate), and define `Destination[-M]` backed by a private polymorphic operations trait `DestinationOps[-M]` (`J214-6`):

```scala
enum SendOutcome derives CanEqual:
  case Admitted, Rejected

private[actors] trait DestinationOps[-M]:
  def send(message: M): Unit < (Async & Abort[ActorError | Throwable])
  def trySend(message: M): Admission < Sync
  def ask[A](
      build: Reply[A] => M,
      wait: WaitPolicy
  ): A < (Async & Abort[ActorError | Throwable])

final class Destination[-M] private (private val ops: DestinationOps[M]):
  def send(message: M): Unit < (Async & Abort[ActorError | Throwable]) = ops.send(message)
  def trySend(message: M): Admission < Sync = ops.trySend(message)
  def contramap[N](f: N => M): Destination[N] =
    new Destination(new DestinationOps[N]:
      def send(message: N) = ops.send(f(message))
      def trySend(message: N) = ops.trySend(f(message))
      def ask[A](build: Reply[A] => N, wait: WaitPolicy) =
        ops.ask[A](reply => f(build(reply)), wait)
    )
  def ask[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): A < (Async & Abort[ActorError | Throwable]) = ops.ask(build, wait)
  final def tryAsk[A](
      build: Reply[A] => M,
      wait: WaitPolicy = WaitPolicy.default
  ): Maybe[A] < (Async & Abort[ActorError | Throwable]) =
    Abort.run[ActorError | Throwable](ask(build, wait)).map {
      case Result.Failure(ActorError.TimedOut(_)) => Absent
      case result => Abort.get(result).map(Present(_))
    }
```

And on `ActorRef[M]`:
```scala
final def toDestination: Destination[M] = Destination.fromActor(this)
```

And on `object Destination`:
```scala
def fromActor[M](ref: ActorRef[M]): Destination[M]
def fromReply[M](reply: Reply[M]): Destination[M]
def fromChannel[M](channel: Channel[M]): Destination[M]
def from[M](
    send: M => SendOutcome < (Async & Abort[Throwable]),
    trySend: M => Admission < Sync
): Destination[M]
```

- **Preserving request identity & forwarding references (`J214-6`):**
  - `Destination.fromActor(ref)` delegates `ops.ask(build, wait)` directly to `ref.ask(build, wait)`!
  - `contramap(f)` delegates `ops.ask(build, wait)` directly to `ops.ask(reply => f(build(reply)), wait)`!
  - Therefore `Mailbox`, forwarding `ActorRef` wrappers (such as `ScheduleParityCases`), AND arbitrary `contramap` chains ALL preserve `Origin.Asked(port)` identity, immediate queued discard on `close`, and actor termination/failure observation with zero intermediate queues or fibers!
- **External `ask` single-deadline & expiry (`J214-6`):**
  - `fromReply`, `fromChannel`, and `Destination.from` share a helper `askExternal(admit, build, wait)`:
    - Allocates a one-shot `ExternalReply[A]` backed by a `Fiber.Promise[Result[ActorError, A], Any]` (guarded by one synchronized/atomic `ReplyState` `Open | Settled`, returning `ReplyOutcome.Delivered` once and `ReplyOutcome.Expired` thereafter).
    - Wraps BOTH `admit(build(port))` AND `port.await` inside ONE `ActorClock.current.map(_.within[ActorError | Throwable, A](limit, ActorError.TimedOut(limit))(...))` for `WaitPolicy.Within(limit)` (or unbounded for `WaitPolicy.UntilStopped`).
    - Wraps that whole operation in `Sync.ensure(_ => port.expire)` so timeout or caller cancellation always expires the reply port before returning!
- **Compiler-checked `Channel` & `Reply` adapters (`J214-8`):**
  - `fromChannel(channel)`:
    - `trySend(m)`: `Abort.run[Closed](channel.offer(m)).map { case Result.Success(true) => Admission.Accepted; case Result.Success(false) => Admission.Full; case Result.Failure(_) => Admission.Closed; case Result.Panic(e) => throw e }`
    - `send(m)`: `Abort.run[Closed](channel.put(m)).map { case Result.Success(()) => (); case Result.Failure(_) => Abort.fail(ActorError.DestinationClosed); case Result.Panic(e) => throw e }`
  - `fromReply(reply)`:
    - `trySend(m)`: `reply.send(m).map { case ReplyOutcome.Delivered => Admission.Accepted; case ReplyOutcome.Expired => Admission.Closed }`
    - `send(m)`: `reply.send(m).map { case ReplyOutcome.Delivered => (); case ReplyOutcome.Expired => Abort.fail(ActorError.DestinationClosed) }`
  - `Destination.from(sendFn, trySendFn)`:
    - `send(m)`: `sendFn(m).map { case SendOutcome.Admitted => (); case SendOutcome.Rejected => Abort.fail(ActorError.DestinationClosed) }`

### TOP-1. Scoped `Topic[M]`, `TopicState[M]`, and Lock-Safe `SubLink` (`J214-5`, `J214-8`) (Call)

Model topic membership and open/closed lifecycle in one pure enum with invariant `case Closed[M]() extends TopicState[M]` (`J214-8`) and genuinely private-constructor `SubscriptionId`:

```scala
enum TopicError derives CanEqual:
  case TopicClosed
  case ScopeClosed

private[actors] opaque type SubscriptionId = Long
private[actors] object SubscriptionId:
  // monotonic generator via AtomicLong; no public construction

private[actors] final case class TopicEntry[M](
    id: SubscriptionId,
    destination: Destination[M],
    detachScopeHook: () => Unit < Sync
)

private[actors] enum TopicState[M]:
  case Open(entries: Vector[TopicEntry[M]])
  case Closed[M]() extends TopicState[M]
```

```mermaid
stateDiagram-v2
    [*] --> Open: Topic.create() [entries = empty]
    Open --> Open: attach(entry) [append entry]
    Open --> Open: remove(id) [filter id, return removed hook]
    Open --> Open: snapshot() [copy entries vector]
    Open --> Closed: close() [capture all hooks, clear entries]
    Closed --> Closed: attach -> Left(TopicClosed)
    Closed --> Closed: snapshot -> Left(TopicClosed)
    Closed --> Closed: remove / close -> no-op
```

**Race-free, deadlock-free `ActorScope.subscribe` (`J214-5`):**
- Never hold `ActorScope`'s lock and `Topic`'s lock at the same time!
- Use a per-subscription `SubLink` enum (`Pending`, `Attached`, `Cancelled`) held in an `AtomicReference[SubLink]` where `Pending -> Attached` AND `TopicState` insertion happen **atomically inside `Topic`'s lock**:
  1. Allocate `id = SubscriptionId.next()` and `link = new AtomicReference[SubLink](SubLink.Pending)`.
  2. Define `onScopeExit: () => Unit < Sync = () => Sync.defer(link.getAndSet(SubLink.Cancelled)).map { case SubLink.Attached => topic.removeDetached(id); case _ => () }`.
  3. Under `ActorScope`'s lock, register `onScopeExit` keyed by `id` (returning `Abort.fail(TopicError.ScopeClosed)` if `ActorScope` is not `Open`), yielding `detachScopeHook: () => Unit < Sync`.
  4. Protected by `Sync.ensure` (so interruption between step 3 and step 4 still runs `detachScopeHook()`): enter **`Topic`'s lock**:
     - If `TopicState` is `Closed()`: leave `link` unchanged, exit `Topic`'s lock, run `detachScopeHook()`, return `Abort.fail(TopicError.TopicClosed)`.
     - If `TopicState` is `Open(entries)`: attempt `link.compareAndSet(SubLink.Pending, SubLink.Attached)`:
       - If `true`: append `TopicEntry(id, destination, detachScopeHook)` to `entries` **before releasing `Topic`'s lock**, return `Right(subscription)`.
       - If `false` (`onScopeExit` already set `Cancelled`): do NOT insert, exit `Topic`'s lock, return `Abort.fail(TopicError.ScopeClosed)`.
  5. `TopicSubscription.unsubscribe` calls `topic.remove(id)` (which removes `id` under `Topic`'s lock, returns `Option[detachScopeHook]`, and runs `detachScopeHook()` *outside* `Topic`'s lock).
- **Proof of zero orphans & zero deadlocks (`J214-5`):**
  - Neither lock ever calls into the other lock (`ActorScope.close` snapshots and releases its lock before invoking `onScopeExit` callbacks; `Topic.remove`/`Topic.close` snapshots hooks and releases its lock before invoking `detachScopeHook`).
  - Because `link.CAS(Pending -> Attached)` and `entries :+ entry` execute together under `Topic`'s lock, any `onScopeExit` that observes `Attached` is serialized strictly *after* insertion completes when calling `topic.removeDetached(id)`, and any `onScopeExit` that observes `Pending` sets `Cancelled` so `attach` sees `false` and never inserts. Zero interleavings can leave an orphan entry!

**`Topic[M]` public API & error narrowing (`J214-8`):**
```scala
final class Topic[M] private (...):
  def subscriberCount: ActorCount < Sync
  def publish(event: M): Unit < (Async & Abort[TopicError | Throwable])
  def close: Unit < Sync

object Topic:
  def create[M]: Topic[M] < Sync

trait TopicSubscription:
  def unsubscribe: Unit < Sync
```

In `Topic.publish(event)`, `Abort.run[ActorError | Throwable](entry.destination.send(event))` handles every `ActorError` case exhaustively so types narrow cleanly to `TopicError | Throwable` (`J214-8`):
- `Result.Success(())` → continue
- `Result.Failure(ActorError.Closed | ActorError.DestinationClosed)` → prune `entry.id` and continue
- `Result.Failure(ActorError.Failed(cause))` → stop and `Abort.fail(cause)`
- `Result.Failure(ActorError.TimedOut(limit))` → stop and `Abort.fail(new IllegalStateException(s"Destination timed out after $limit"))` (unreachable on `send`, handled exhaustively)
- `Result.Failure(other: Throwable)` → stop and `Abort.fail(other)`
- `Result.Panic(err)` → `throw err`

### MBX-1. Two-Phase `Mailbox` Termination and `ActorEnd.MailboxClosed` (`J214-3`, `J214-7`) (Call)

Extend `ActorEnd` with `case MailboxClosed` (so `Receive` hitting an unhandled closed mailbox ends with `ActorStatus.Ended(ActorEnd.MailboxClosed)` matching `close_test.mbt:184`).

Replace `Mailbox`'s single `Finishing` transition with an explicit two-phase lifecycle on the single `Phase` enum (zero contradicting flags):

```scala
private enum Phase[+A]:
  case Open
  case Sealed
  case Closed
  case Cancelling
  case ProcessingEnded(outcome: ReceiveEnd[A])
  case Ended(outcome: ReceiveEnd[A])
```

1. **`inbox.stopProcessing(processingEnd: ReceiveEnd[Value])`** runs **immediately** when the actor handler / receive loop exits — **before** child scope teardown and **before** actor cleanup begins:
   - Atomically under `Mailbox` lock (if still `Open | Sealed | Closed | Cancelling`):
     - Sets `phase = Phase.ProcessingEnded(processingEnd)`.
     - Computes `askRejection: ActorError = processingEnd match { case ReceiveEnd.Failed(cause) => ActorError.Failed(cause); case _ => ActorError.Closed }`.
     - Rejects all active `requests` and any remaining queued entries' `request` ports with `askRejection` immediately (waking active and queued asks before cleanup starts!).
     - Stops timers, clears `queue` (if not already drained/closed), wakes all blocked `producers` and `consumer`.
   - When a blocked `ask` producer wakes up and retries `attempt`, `admitAsk` inspects `phase`:
     - `Phase.ProcessingEnded(ReceiveEnd.Failed(cause)) | Phase.Ended(ReceiveEnd.Failed(cause))` → fails immediately with `ActorError.Failed(cause)`!
     - Any other non-`Open` phase → fails with `ActorError.Closed`!
   - Plain `send` / `trySend` still report `ActorError.Closed` / `Admission.Closed` on any non-`Open` phase.
   - `status` reports `ActorStatus.Closing` during `ProcessingEnded` (until `finish` commits `Phase.Ended`).
2. **`inbox.finish(finalOutcome: ReceiveEnd[Value])`** runs **after** child scope teardown and actor cleanup finish:
   - Step 1 (under `EventHub -> Mailbox` lock): commits `Phase.Ended(finalOutcome)`, completes `ended` promise, publishes `ActorEvent.Ended(address, finalOutcome.toActorEnd)` if `Announced`.
   - Step 2: invokes `onRelease()` (`scope.release(address)`).
   - Step 3: invokes `onSettled(finalOutcome)` (completing `settled` / `ready` and notifying structured `ActorScope` if `finalOutcome` is `Failed(cause)`!).

### OWN-1. Structured `ActorScope` Ownership, `ScopeState.Closing`, Child Scopes, and Cumulative Cleanup (`J214-1`, `J214-2`, `J214-4`, `J214-9`) (Owner)

1. **Compatible `CleanupTimedOut` and `CleanupFailed` (`J214-9`):**
   ```scala
   final class CleanupTimedOut private (
       val limit: TimeLimit,
       val primary: Option[Throwable]
   ) extends Exception(
         primary.fold(s"Actor cleanup exceeded $limit")(p =>
           s"Actor cleanup exceeded $limit after ${p.getMessage}"
         ),
         primary.orNull
       ) derives CanEqual:
     override def equals(other: Any): Boolean = other match
       case that: CleanupTimedOut => this.limit == that.limit && this.primary == that.primary
       case _ => false
     override def hashCode(): Int = 31 * limit.hashCode + primary.hashCode
     override def toString: String =
       primary.fold(s"CleanupTimedOut($limit)")(p => s"CleanupTimedOut($limit, $p)")

   object CleanupTimedOut:
     def apply(limit: TimeLimit, primary: Option[Throwable] = None): CleanupTimedOut =
       new CleanupTimedOut(limit, primary)
     def unapply(error: CleanupTimedOut): Some[TimeLimit] = Some(error.limit)

   final case class CleanupFailed(
       cleanup: Throwable,
       primary: Option[Throwable] = None
   ) extends Exception(
         primary.fold(s"Actor cleanup failed: ${cleanup.getMessage}")(p =>
           s"Actor cleanup failed (${cleanup.getMessage}) after ${p.getMessage}"
         ),
         primary.getOrElse(cleanup)
       ) derives CanEqual
   ```
   Existing `CleanupTimedOut(ms(50))` calls AND `case CleanupTimedOut(limit)` pattern matches continue to compile without E107!

2. **Explicit cleanup precedence & cumulative budget (`J214-4`):**
   - Pure `CleanupOutcome` enum + `CleanupOutcome.resolve(processingEnd, cleanupResult)` tested in `ActorScopeStateLaws`:
     - Ambient `ActorRuntime` / `ReceiveRuntime` (`R80` / `R589`): unchanged (`onStop` alone → `Failed(cleanup)`; primary + `onStop` → `Failed(primary)`).
     - Structured `ActorScope` (`R609`):
       - `Ok` → keeps `processingEnd` (`Finished(a)`, `MailboxClosed`, `Cancelled`, or `Failed(p)`).
       - `Failed(c)` → `Failed(CleanupFailed(c, primaryOf(processingEnd)))` (even after `Cancelled`, failing the owner scope!).
       - `TimedOut(limit)` → `Failed(CleanupTimedOut(limit, primaryOf(processingEnd)))` (even after `Cancelled`, failing the owner scope!).
       - Initializer (`startWith`/`beginWith`) failure `initErr` + cleanup failure `c` or timeout `limit` → combined `CleanupFailed(c, Some(initErr))` or `CleanupTimedOut(limit, Some(initErr))` delivered to the **creator** via `ready` — NEVER fails the owner scope!
   - **Cumulative budget + guaranteed acquired-resource release:**
     - `ActorSetup` tags each registered step with `private enum StepKind { case AcquiredRelease, StopHook }`.
     - `runFrozenCleanup` captures `deadline = clock.now + cleanupLimit` once and runs LIFO steps each bounded by `remaining = deadline - now` (cumulative budget: two 40ms `StopHook`s under a 50ms limit time out at 50ms with `CleanupTimedOut(50ms, primary)`).
     - If a step (such as a stalled `StopHook`) exhausts the cumulative budget, `timedOut` is recorded (`CleanupTimedOut(limit, primary)`), remaining `StopHook`s are skipped, AND any remaining unexecuted `AcquiredRelease` steps still execute in LIFO order (each bounded by `cleanupLimit` as a safety ceiling) so no acquired resource's release is ever silently skipped (`J213-C4` + `J214-4` both satisfied!).

3. **Four-state `ScopeState` with shared `Closing` settlement (`J214-2`):**
   ```scala
   private[actors] enum ScopeFailure derives CanEqual:
     case None
     case Failed(cause: Throwable)

   private[actors] enum ScopeState[+Entry]:
     case Open(
         registry: LiveRegistry[Entry],
         exits: Map[SubscriptionId, () => Unit < Sync]
     )
     case Failing(
         cause: Throwable,
         registry: LiveRegistry[Entry],
         exits: Map[SubscriptionId, () => Unit < Sync]
     )
     case Closing(
         failure: ScopeFailure,
         settlement: Fiber.Promise[ScopeFailure, Any]
     )
     case Closed(failure: ScopeFailure)
   ```

   ```mermaid
   stateDiagram-v2
       [*] --> Open
       Open --> Open: reserve / release / addExit / removeExit
       Open --> Failing: fail(cause) [first uncaught actor/cleanup failure; completes scopeFailed & stops siblings]
       Open --> Closing: beginClose(settlement) [snapshots entries & exits]
       Failing --> Failing: fail(later) [keeps first cause] / release
       Failing --> Closing: beginClose(settlement) [preserves cause, snapshots entries & exits]
       Closing --> Closing: close() [joins same settlement] / fail(later) [if None, records Failed(later)]
       Closing --> Closed: finishClose() [after all entries settled & exits run; completes settlement]
       Closed --> Closed: reserve/addExit -> ScopeClosed / close() -> returns failure
   ```

   **Forbidden combinations made unrepresentable:**
   - A second concurrent `impl.close` while `Closing` receives the existing `settlement` `SharedSignal` and awaits it via deregistrable per-waiter promises — it can NEVER return early while owned actors or cleanups are still finishing, and interrupting the first closer never strands later closers (`J214-C9`)!
   - Shutdown cleanup failures (`CleanupTimedOut` / `CleanupFailed` occurring while `Closing`) update `Closing(None, s) -> Closing(Failed(cause), s)` (and `upgradeCleanupFailure` upgrades matching primary causes while keeping terminal `Closed` immutable) *before* `finishClose` transitions `Closing -> Closed(failure)` and completes `settlement` with `failure`!
   - `impl.awaitFailure` uses `SharedSignal[Throwable]` (`scopeFailed.await`) so interrupting the losing branch of `Async.raceFirst` NEVER poisons `scopeFailed` or retains callbacks (`J214-2`, `J214-C15`)!

4. **Compiler-proven `ScopeRuntime.scope[E, A]` (`J214-1`, `J214-2`, `J214-C2`, `J214-C16`):**
   ```scala
   trait ScopeRuntime:
     /** Open an actor scope bound to an enclosing Kyo `Scope`. On `Scope` exit, live actors are
       * cancelled/joined and topic subscriptions are removed; actor/cleanup failures remain
       * observable via `actor.join` and `actor.status`. Use `scope` for structured failure
       * propagation.
       */
     def openScope: ActorScope < (Scope & Sync)

     /** Run `body` inside a structured `ActorScope`. Uncaught actor/service/responder failures
       * and cleanup timeouts/failures cancel siblings, interrupt `body`, join all cleanups, and
       * fail `scope` via typed `Abort[E | Throwable]`.
       */
     def scope[E, A](
         body: ActorScope => A < (Async & Scope & Abort[E])
     ): A < (Async & Abort[E | Throwable])

     /** Variant of `scope` for bodies carrying isolatable extra effects `S` (such as `Env[R]`).
       * Non-isolatable effects (`Emit`) are excluded by `Isolate`.
       */
     def scopeWith[E, A, S](
         body: ActorScope => A < (Async & Scope & Abort[E] & S)
     )(using Frame, Isolate[S, Async, S]): A < (Async & Abort[E | Throwable] & S)
   ```

   How `LocalRuntime.scope[E, A](body)` executes cleanly without `Isolate[Abort[E], ...]` and without skipping close on body abort or interruption:
   ```scala
   private enum RaceOutcome[+E, +A]:
     case BodyFinished(result: Result[E, A])
     case ScopeFailed(cause: Throwable)
   ```
   1. Enter `Scope.run` and register `Scope.acquireRelease(Sync.defer(new Impl(...)))(_.close)` as an idempotent close backstop covering interruption both during `Async.raceFirst` and between `raceFirst` completion and `closeAndGetFailure` (`J214-C2`).
   2. Run `Async.raceFirst`:
      - Branch 1: `Abort.run[Any](body(impl)).map(r => RaceOutcome.BodyFinished(r.asInstanceOf[Result[E, A]]))` (safe by parametricity over `Abort[E]`; body aborts become normal `BodyFinished(Result.Failure(e))` values — NEVER skipping post-race close!).
      - Branch 2: `impl.awaitFailure.map(RaceOutcome.ScopeFailed(_))` (`SharedSignal.await` — NEVER poisoned and deregisters cleanly when Branch 1 wins!).
   3. Unconditionally run `Async.uninterruptible(impl.closeAndGetFailure)` (which transitions `Open/Failing -> Closing` and launches the protected settlement owner fiber uninterruptibly, cancels all remaining actors, runs all cleanups, detaches all topic subscriptions, waits for `settlement`, and returns `ScopeFailure`).
   4. Reconcile `(raceOutcome, scopeFailure)`:
      - `RaceOutcome.ScopeFailed(cause)` → prefer upgraded `scopeFailure` (`CleanupFailed`/`CleanupTimedOut` wrapping `cause`) if present, else `Abort.fail(cause)` (`J214-C14`)
      - `RaceOutcome.BodyFinished(Result.Failure(e))` → `Abort.fail(e)` (preserving caller error identity!)
      - `RaceOutcome.BodyFinished(Result.Success(a))` → if `scopeFailure == ScopeFailure.Failed(cause)` (e.g. `CleanupTimedOut` during shutdown!) → `Abort.fail(cause)`, else `a`
      - `RaceOutcome.BodyFinished(Result.Panic(err))` → if `scopeFailure == ScopeFailure.Failed(cause)` → `Abort.fail(cause)`, else `throw err`

5. **Parent-child `ActorContext.scope`, `ActorContext.self`, and `ActorScope.startReceiveWith`:**
   - `ActorContext[M]` adds `def scope: ActorScope` and `def self: ActorRef[M]`.
   - `ActorScope.startReceiveWith[M, A](name, mailbox, cleanup, payload)(build: ActorContext[M] => Receive[M, A]): ReceiveActor[M, A] < (Sync & Abort[StartError])`.
   - Inside `LocalActorScope`, each contextual actor (`startWith`, `beginWith`, `startReceiveWith`) creates a dedicated child `LocalActorScope.Impl(runtime, Hooks.none)`:
     - While the actor runs, its loop races against `childScope.awaitFailure` (so a failing child cancels the parent!).
     - As soon as the actor's loop ends (normally, via `Stop`, via failure, or via cancellation):
       1. `inbox.stopProcessing(processingEnd)` wakes active/queued/blocked asks immediately **before** child teardown (`J214-3` / `close_test.mbt:748`)!
       2. `childScope.closeAndGetFailure` cancels and joins ALL children and descendants!
       3. Actor's own cleanup runs (preserving any child failure as primary if parent finished normally, or primary parent failure if parent failed).
       4. `inbox.finish(finalOutcome)` publishes `Ended`, releases parent's name, and wakes `parent.join` — guaranteeing every child has ended before `parent.join` returns!

### TCK-1. Full 90-Scenario Parity Verification, Laws, Acceptance & Guide Sync (`J214-7`, `J214-10`) (Call)

- **Pure state laws (`modules/actors/src/test/scala`):**
  - `TopicStateLaws`: `kyo-test-prop` sequences of `attach`, `remove`, `snapshot`, `close` verifying closed-topic emptiness, subscription order, idempotent removal, and hook return exactness.
  - `ActorScopeStateLaws` (extended): `Open -> Failing -> Closing -> Closed` transition laws, shared `Closing` settlement, first-failure preservation, shutdown cleanup-failure recording, and `CleanupOutcome` precedence laws.
  - `ActorScopeBoundaryTest` (extended): deterministic gated races for `Topic` `attach`-vs-`scope.close` and `topic.close` + 100-cycle unsubscribe/pruning (`lifetime_wbtest.mbt:62`), `ScopeRuntime.scope` sibling failure interrupting blocked body, concurrent `impl.close` sharing `Closing` settlement, body abort still running `impl.close`, pre-cleanup ask wakeup (`close_test.mbt:481, 537, 748`), parent-child teardown before parent `join`, cumulative 40ms+40ms > 50ms cleanup timeout vs acquired-resource release, and `startWith` init+cleanup failure staying local to creator.
- **Black-box TCK (`modules/actors-tck`):**
  - `ServiceAndTopicContract` + `ServiceAndTopicTestSuite` (JVM, Scala.js, Scala Native) verifying `R603`–`R612`, all 90 pinned scenario names (88 behavioral on JVM/JS/Native + 2 MoonBit-only `wasm-gc` exclusions documented), and pinned fixture rows (`service_test.mbt`, `topic_test.mbt`, `ask_test.mbt`, `lifetime_test.mbt`, `close_test.mbt`, `actor_test.mbt`, `admission_test.mbt`, `tests/actors-acceptance/{service,topic,lifetime,request}.mbt`).
  - `ServiceAndTopicGuideExamples` (JVM, Scala.js, Scala Native) synced verbatim against `website/docs/journeys/actor-services-topics.md` via `modules/acceptance` guide-sync test (rejecting unmarked Scala fences and duplicate IDs), plus updated `DirectoryGuideExamples` + `website/docs/journeys/named-actors.md` compiling cleanly with `ScopeRuntime.scope[E, A]`.
  - Consumer compile-negative tests in `consumer.ActorServicesConsumerBoundaryTest` verifying `ServiceRef`, `RequestActor`, `Destination[-M]`, `Topic`, `SubscriptionId`, and old `case CleanupTimedOut(limit)` extractor compatibility.
- **BDD acceptance (`modules/acceptance`):**
  - `actor_services_destinations_topics.feature` + `ActorServicesTopicsSteps` covering `@j214.respond`–`@j214.parity` and `@R603`–`@R612`.
- **Source-aware parity check (`J214-10`):** Run `mission-control-tools port check --source .dev/ref/moon-lander` as an explicit verification step alongside `mise run check` before flipping `actors` to `ported`.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| `ScopeRuntime.scope[E, A]` type inference with union `Abort[E]` or pure `Async` bodies. | Verified in Task 1.1 against `DirectoryGuideExamples`, `DirectoryContract`, nested scopes, pure `Async`, and typed-abort callers before dependent work proceeds (`J214-1`). |
| `ActorEnd.MailboxClosed` and `ActorError.DestinationClosed` may trigger exhaustive-match warnings in existing modules (`actors`, `actors-tck`, `eventing`, `acceptance`). | Audit and update every exhaustive `match` on `ActorEnd` and `ActorError` across all workspace modules under `-Werror` / full cross-target build (`J214-9`). |
| `Topic` subscribe vs `ActorScope.close` / `Topic.close` race or deadlock. | Perform `SubLink` `Pending -> Attached` CAS + insertion atomically under `Topic`'s lock while keeping all cross-object callbacks outside both locks; verify with gated races and 100-cycle pruning (`J214-5`). |
| Cumulative cleanup budget vs guaranteed release of acquired resources. | Share one cumulative deadline across the LIFO cleanup list (producing `CleanupTimedOut` when two 40ms hooks exceed 50ms) while still executing remaining `AcquiredRelease` steps after timeout (`J214-4`). |
| Moving `actors` to `ported` prematurely if any pinned scenario or fixture row is missed. | Mechanical 90-scenario inventory check, positive `testFull` counts on JVM/JS/Native, explicit Rule 4 owner records, and `mission-control-tools port check --source .dev/ref/moon-lander` (`J214-7`, `J214-10`). |

## Migration Plan

1. Verify `ScopeRuntime.scope[E, A]`, `CleanupTimedOut` extractor compatibility, and updated `DirectoryGuideExamples` + `named-actors.md` compile cleanly first.
2. Implement pure state machines + laws (`TopicState`, `SubLink`, `ScopeState.Closing`, `CleanupOutcome`), then `RequestActor`, `ServiceRef`, `Destination`, `Topic`, two-phase `Mailbox` termination (`ProcessingEnded` + `MailboxClosed`), structured `ActorScope`, and `ActorContext.scope`.
3. Add full `R603`–`R612` TCK, boundary, acceptance, and guide-sync coverage across JVM, Scala.js, and Scala Native.
4. Update `PORTING.md` (complete 90-scenario table + Rule 4 decisions), `CONTEXT.md`, `website/docs/journeys/actor-services-topics.md`, `website/docs/journeys/named-actors.md`, `website/sidebars.ts`, `website/docs/journeys/roadmap.md`, and mark `actors: ported` in `openspec/port.yaml` only after full `Strict` + `port check --source .dev/ref/moon-lander` pass.
