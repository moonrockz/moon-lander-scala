# Design

## Context

The [login journey](proposal.md) needs one reusable protocol. A greeting can
arrive after the credentials. A five-second budget spans both reads. J2.11
exposes a single reader to an actor callback, an ordered test clock and a
supervisor that awaits cleanup. That callback ends in Unit. The [receive
requirements](specs/actors/spec.md) add a value and a way to test the protocol
without scheduling an actor.

## Goals / Non-Goals

Make the same immutable description work in a fixed run, a virtual-time
script and a live mailbox. Keep application effects explicit and isolate run
state. Preserve existing state actor and inbox callback signatures. No new
scheduler, general simulation of external effects, implicit retries or change
to sibling supervision.

## Decisions

### RCV-1. Describe the protocol once (Call)

Proposed public usage, with synchronous selectors returning `Maybe` and the
checked limit supplied by the caller.

```scala
def login(limit: TimeLimit): Receive[Login, String] =
  Receive.select[Login, String](hello)
    .zipWith(Receive.select[Login, Int](credentials))((name, pin) => s"$name:$pin")
    .within(limit)(Receive.done("timed out"))
```

A final class with private construction hides the interpreter. Use Scala
`map`, `flatMap`, `zip`, `zipWith`, `andThen`, lazy `onClosed`, `recover` and
`within`. Keep total `done`, deferred `eval`, `next`, `select`, `poll`, `loop`,
`receiveAll` and `receiveN` in the companion. Selectors may signal
`Abort[Throwable]` synchronously. Evaluate user work afresh on each run.
Use the existing `Next[S]`, `TimeLimit` and opaque `MessageCount` for loop
control, finite waits and counts. A stop consumes the delimiter and returns
the prior state. A handler failure occurs after consumption.

```scala
def eval[M, A](work: => A < (Async & Abort[Throwable])): Receive[M, A]
def loop[M, S](initial: S)(
    step: (S, M) => Next[S] < (Async & Abort[Throwable])
): Receive[M, S]
def select[M, A](choose: M => Maybe[A] < (Sync & Abort[Throwable])): Receive[M, A]
```

A function that directly reads an inbox would tie tests to actor startup.
Instead lower descriptions to a typed trampoline. Tail steps carry a
continuation, including both success and unwind paths. Suspend descent into
either operand and return from each continuation through the driver, including
the success path of recovery. Use a Kyo loop for effectful steps. Keep ordinary
failures, closure and expiry separate so a recovery can only intercept a
step error. Normalize non-fatal user exceptions at the callback boundary.
Propagate Kyo interruption unchanged, including when work is parked.
Avoid recursive evaluation of accumulated functions, reflection and casts of
message payloads. Test both construction depth and execution depth.

#### Execution lifecycle

The driver owns one execution. Each transition replaces the current step.
See [execution lifecycle](#execution-lifecycle). A parked read owns its
selector and continuation. A running step owns its stack of handlers and
active limits. A terminal step has no continuation. Only the driver may
advance this state. A description has no cursor, clock or mutable accumulator.

```mermaid
stateDiagram-v2
    [*] --> Running
    Running --> Running: value or handled error
    Running --> Reading: request input
    Reading --> Running: claim or fallback
    Reading --> Parked: no matching input
    Parked --> Reading: new mail
    Parked --> Running: timeout or closure handler
    Parked --> Waiting: end of open transcript
    Reading --> Closed: unhandled closure
    Parked --> Closed: unhandled closure
    Running --> Finished: final value
    Running --> Failed: uncaught error
    Reading --> Failed: uncaught selector error
    Running --> Cancelled: interruption
    Reading --> Cancelled: interruption
    Parked --> Cancelled: interruption
```

### RCV-2. Rehearse with deterministic input (Call)

```scala
enum TestEnd:
  case Wait, Expire, Close
enum TestOutcome[+A]:
  case Finished(value: A)
  case Waiting, MailboxClosed
final case class TestRun[M, A](outcome: TestOutcome[A], remaining: Vector[M])
enum ScriptStep[+M]:
  case Deliver(message: M)
  case Advance(by: TimeLimit)

def runTest[M, A](program: Receive[M, A], messages: Vector[M],
    atEnd: TestEnd = TestEnd.Wait): TestRun[M, A] < (Async & Abort[Throwable])
def runScript[M, A](program: Receive[M, A], steps: Vector[ScriptStep[M]],
    clock: ActorTestClock): TestRun[M, A] < (Async & Abort[Throwable])
```

Expose these runners on `ReceiveTest`, with a value-only `runMessages`
projection and a fresh-clock overload of `runScript`. Only user-supplied
work can introduce asynchronous dependencies in a fixed run. The runner
uses an immutable FIFO input cursor. It never starts a fiber or reads time
for a fixed sequence. Close starts sealed with the supplied entries still
readable. Wait returns immediately at the first unsatisfied blocking read.
Expire spends exactly the earliest budget and resumes its branch, or reports
waiting if there is no limit. A poll never spends time. Only a finished
outcome carries a value. Deliveries beyond the consumed script prefix are
absent from the remaining mail.

A script owns the unconsumed steps, queued input and any unspent portion of
the current advance. Admit consecutive deliveries together before the first
read and after each fully consumed advance. At a wait, advance only up to
the earlier of the next input boundary and the next receive expiry. Resolve
an expiry before a delivery following the same advance. Resume the program
and apply any residual interval to its next wait. Stop at a result or error
before considering further steps. Test with 4,999 ms, 5,000 ms and a later
60-second advance.

### CLK-1. Synchronize the shared clock at observable boundaries (Owner)

Carry forward the J2.11 owner decision. Use explicit barriers when application
work must run before time moves again. A scheduler yielding a fixed number
of times gives no guarantee that an ask has registered its deadline.

### CLK-3. Keep work alive across partial advances (Call)

Offer a `runScript` overload with a registration barrier for one known
asynchronous step. The test supplies the operation's checked `TimeLimit`
and a signal that its wait is registered. The script alone advances this
clock. In the silent-actor fixture `awaitPending()` identifies the only
alarm on a fresh clock. Use a signal specific to the operation when other
alarms exist. Run each asynchronous step in a scoped fiber so that a Kyo
sleep leaves the driver free to advance virtual time. With no explicit
barrier, wait for completion, a pending Kyo sleep or an actor wait registered
by that step. Kyo exposes pending sleeps at script advance boundaries.
Use a fresh control and place an advance at each expected wake. Arbitrary I/O
still needs a test double or explicit coordination.

The script driver owns one scoped work fiber and the following states.

| State | Data and next transition |
| --- | --- |
| Registering | Race the registration signal against observing the work result. Early completion consumes no advance. The supplied limit sets an upper bound. Track actor alarms for this work under the clock lock. |
| Pending | Keep the same fiber, boundary and script cursor. Buffer deliveries and advance at most to the earlier of the barrier and the next registered work deadline. After a partial advance, check for completion without blocking and continue with the next step. |
| Settling | At a work deadline, await the result or the next wait before moving time again. At the declared upper bound, await the operation that can now finish without further advances. Resume the receive with any unused interval, or discard that interval on termination. |
| Released | No fiber or barrier remains. Propagate failure or return the result. If steps run out while the work still needs time, return Waiting after cleanup. |

Race observers only. Losing the registration race must never interrupt the
work itself. Bracket the fiber and barrier so exhaustion, error or interruption
cancels and joins outstanding work and removes its alarm before returning.
Exercise both a single three-second advance and two seconds followed by one.
The latter leaves one ask pending at two seconds and no alarm at three.
A one-second ask under the same three-second barrier returns at one second
with an unrelated two-second timer still pending. Each work fiber starts
with an open set of registrations. Only an empty set can enter Waiting
with a driver notification. Registration wakes the driver and restores
Open. On interruption, move to Closed and release all remaining alarms
synchronously, even when Kyo drains the scope on another fiber.

### CLK-2. Account only for mailbox waiting (Call)

An enclosing wall-time timeout would interrupt work between reads. Instead
store a run-local amount of cumulative parked time. On entry push a frame
with its expiry at the current amount plus the checked limit and the nearest
active expiry so far. Prefer the outer frame on equality. Pop on success,
and on timeout discard through the selected frame before evaluating the
fallback. A recovery or closure handler likewise leaves its protected
region before running. The driver owns this stack. Encode a finite positive
remainder separately from due or unbounded waits. Use monotonic Kyo duration
arithmetic without converting elapsed fractions to whole milliseconds per
wake. Use the actor clock for live registration and measure from park to
wake, excluding rescans and user work. No fresh limit per nonmatch. A
10 ms inner expiry under a 12 ms limit leaves only 2 ms for the next wait.

Keep `TimeLimit` at the public boundary. Internally use distinct opaque
types for a positive remaining `Duration` and an absolute monotonic deadline.
At park, sample the destination clock and register the deadline in the same
mailbox transition. Use the controlled calendar's current instant for virtual
time and the captured Kyo clock's monotonic reading for live time. Extend
private alarm registration to preserve duration precision. Schedule from
the remaining duration at registration and expire immediately if already
due. Never round-trip through `TimeLimit.fromKyo`, which rejects fractional
milliseconds. A wake 9.5 ms into a 10 ms wait leaves exactly 0.5 ms to park.

### BOX-1. Commit a projection against the original entry (Call)

Use the existing mailbox as the single owner of admission and dequeue.
Provide a private read operation distinguishing message, empty, closed and
expired, with separate FIFO and projecting paths. On a timed FIFO wait
retain J2.11's atomic transfer under the mailbox lock. For a parked typed
read, check the stored deadline under that lock before transferring a FIFO
entry or notifying a selector. At or after the deadline, expire the read
and leave the arrival queued even if the alarm callback has yet to run.
Before the deadline, a transfer or notification records the wake instant
and ends that park. A later callback for the old registration has no effect.
This rule governs parked reads only. On select, examine a
snapshot outside the lock, remember skipped entry identities for this read,
and commit the first successful projection only if the entry still exists.
If invalidated by close or timer cancellation discard the projection and
rescan. A selector failure leaves the candidate untouched. Check for new
mail and closure again in the critical section before parking.

A parked select races only its notification against expiry. The mailbox
owns one registration whose state goes from parked to notified, expired
or released under the same lock. Only its winner may resume the read.
Bracket release of the registration and alarm on every exit, including
interruption. Never race a destructive dequeue against an independent
timeout fiber. Dequeueing and reinserting skipped messages would admit a
blocked producer too early. A sealed mailbox still offers queued matches.
A closed or sealed input with no match triggers the closure path.

### END-1. Join the typed terminal outcome (Call)

```scala
enum ReceiveEnd[+A]:
  case Finished(value: A)
  case MailboxClosed, Cancelled
  case Failed(cause: Throwable)

trait ReceiveActor[M, A]:
  def ref: ActorRef[M]
  def join: ReceiveEnd[A] < Async
  def close: Maybe[Vector[M]] < Sync
  def drain: ReceiveEnd[A] < Async
  def cancel: ReceiveEnd[A] < Async

trait ReceiveRuntime:
  def startReceive[M, A](program: Receive[M, A],
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None): ReceiveActor[M, A] < (Scope & Sync)
```

Implement the additional factory on `Actors` and local runtimes. Declare
`RuntimeEvents.runtime: ActorRuntime & ReceiveRuntime` and give the event
hub's runtime the same public type. A caller holding `RuntimeEvents` can
then call `events.runtime.startReceive(...)` on the observed channel without
a cast. Standalone `ActorRuntime` implementations need no change. Custom
`RuntimeEvents` providers must expose both capabilities on their runtime.
Expose a send-only reference. The existing callback API
retains its scoped reader. A receive program cannot acquire or return that
reader through the new API.

Use the existing supervised launch path. Thread the successful return
(value or unhandled closure) through supervised completion to one typed
terminal publication. Use a generic internal completion type so existing
Unit actors can project their established `ActorEnd`. The mailbox owns
open, sealed, closed, cancelling, finishing and ended phases. Finishing owns
the provisional outcome through cleanup. Ended owns the committed outcome.
Wake all joiners from the same terminal transition. A notification cannot
supply a second verdict. Never wait on a separate value promise following
failure or cancellation. Project normal completion and unhandled closure to
the existing completed lifecycle event. Cancellation recorded before a
normal finish wins. A primary failure survives cleanup failure. Failed
cleanup precludes publishing a successful result. Cancelling a join only
detaches that waiter.

The pinned `select_test.mbt` also checks owner-scope failure. Preserve the
existing Scala actor-local failure boundary and report the divergence in
`PORTING.md`. This work grants no rule 4 waiver. Supervision stays open
under the broader partial `actors` capability.

### TCK-1. Prove the protocol through public operations (Call)

Accept a `ReceiveRuntime` in the reusable actors TCK. Test the same login
and finite sum via the runner and a live actor. The public TCK owns the
14 source scenarios plus the runner, selection, script and depth rows
from `pkgs/actors/runtime/{receive,select,script,stack}_test.mbt`. Cross-check
`tests/actors-acceptance/{counter,mailbox,lifetime}.mbt`. Record the known
owner-scope exception explicitly. Test rejected reads by compile-time
checks with a positive control. Use Kyo gates, joins, and virtual time
without sleeps. Exercise Kyo property laws for composition, reuse, selection
order and nested budgets. Cucumber covers the journey on JVM. Keep the
shared conformance score separate.

Subscribe before launching the finite receive through the public event
runtime. Expect one Started and one Ended(Completed) for the address on
`actor.ref`. Keep the two capacity-one cases separate. The 20 ms acceptance
case observes "expired", "skip", "match". In the 30 ms runtime case, gate
the continuation after timeout and before the next read. Check
`actor.ref.queuedCount` while the sender of B is blocked, then release the
gate. The full observation is "timed out", "queued 1", "A", "B".

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Deep programs retain too much state | Allocate frames per active composition and release on exit. Reuse the loop step, keep FIFO amortized constant time, and test 100,000 steps in both directions. |
| Selective reads are linear in queue size | Scan only unseen candidates per wait, account for the cost of snapshot and removal, and avoid copying payloads. Test duplicate values with different identities. |
| Stalled application work | Bound tests with hang guards, gate shared-clock advances and keep user effects outside mailbox locks. |
| A new terminal path changes existing behavior | Run existing shutdown, cleanup, scheduling, events and worker suites across all targets alongside the new TCK. |

## Migration Plan

Adopt the new factory per protocol. Existing inbox programs continue to
compile. Roll back the additive API and its internal launch changes together
if the original actor suites regress. No serialized state or lock migration.
