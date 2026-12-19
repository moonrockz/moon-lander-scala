# Design

## Context

Moon-Lander owns the portable contracts and shared cases. This binding uses the upstream
counter, mailbox, request and lifetime examples. Scala owns these local tests and TCK.
J2.2 covers anonymous state actors only. The remaining upstream surface stays partial.

## Goals / Non-Goals

Make a counter safe through suspension, pressure, deadline and shutdown. No actor system,
transport, classpath discovery, new mediator behavior or Native Image qualification.

## Decisions

### API-1. Protocol composition (Owner)

Keep the Foundatio.Mediator convention and compile-time generation lineage in view.
MoonBit explicit wiring is a language choice. Scala enum constructors such as
`Read(reply: Reply[Int])` and exhaustive handlers directly compose typed protocols at compile
time. There is no runtime scanning, proxy, reflection, protocol cast or need to generate a
dispatcher for one typed handler. Keep this path suitable for future GraalVM packaging.
Scala Native evidence covers a different toolchain.

```scala
enum Next[+S]:
  case Continue(state: S)
  case Stop
opaque type MailboxCapacity = Int
// ActorRuntime
def start[S, M](initial: S, mailbox: MailboxPolicy, onStop: () => Unit < Sync)(
  handle: (S, M) => Next[S] < (Async & Abort[Throwable])
): Actor[M] < (Scope & Sync)
// ActorRef[M]
def trySend(message: M): Admission < Sync
def send(message: M): Unit < (Async & Abort[ActorError])
def ask[A](build: Reply[A] => M, wait: WaitPolicy): A < (Async & Abort[ActorError])
```

### MAIL-1. Exact bounds (Call)

Use an immutable FIFO with an explicit count and one consumer. Serialize short transitions
in the effect shell. No handler, user callback or suspension under the mailbox lock.
A waiter observes the signal for the same snapshot as its full or empty observation.
Signal on capacity, data or shutdown and retry the condition. Cancellation never leaves a
producer-owned message in a side queue. Keep policy construction pure and capacity unboxed.
Enqueue and dequeue are amortized O(1). A close snapshot costs O(n). Wake-up contention
can cause retries. Compare against a plain Channel, whose capacity rounds up to a power of two
and whose close operations lack per-request notification. Test capacity three.

### ASK-1. Correlation (Call)

Use a per-ask typed promise with a type-independent failure hook. Track outstanding requests
until completion or abandonment. Wrap both admission and waiting in one Kyo timeout. An
outer caller finalizer expires the port under the same lock as admission. The timeout
child alone cannot guarantee this on caller interruption. Recheck expiry on each retry. Distinguish discarded queued asks from in-flight asks
on close. Do not allocate a reply promise for ordinary sends.

### LIFE-1. Ownership (Owner)

A Kyo Scope owns the worker. Close discards, drain seals, cancel interrupts. Observe failure
through typed ActorError and a terminal ActorEnd on join. A failed actor does not cancel
siblings or fail the enclosing Kyo scope automatically in this slice. Keep cleanup synchronous,
once per worker, before reporting termination. Protect shared signals from waiter interruption.
Drain and join return the same ActorEnd. Test an interrupted drain and close during drain.
A cancelled drain waiter cannot reopen the mailbox. Scope finalization follows Kyo semantics.

### TCK-1. Evidence (Call)

Extend ActorContract with a public ActorRuntime factory. Use distinct public handle, reference
and reply interfaces. Run the same suspension, independent actors, exact bounds, cancellation,
failure, shutdown and virtual deadline tests on all three targets. JVM Cucumber exercises the
counter. Property laws cover positive capacity parsing. Use explicit Kyo gates and no wall sleeps.

## Risks / Trade-offs

A handler can block its own progress by awaiting work on itself. Backpressure offers no
fairness guarantee across concurrent producers. Cancellation is cooperative. Bound the queue
by default and expose queue depth. Record partial parity in the port map.
