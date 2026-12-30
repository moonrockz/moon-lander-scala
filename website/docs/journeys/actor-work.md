---
sidebar_position: 11
---

# Refresh a workspace board (J2.3)

A board reads independent workspaces on a schedule. Some reads take longer than
others. Use a fixed worker pool to isolate the calls and a coordinator to collect
results in display order. Observe the refresh actor without holding up its mailbox.

The examples use `moon-lander-actors` on JVM, Scala.js and Scala Native. Run
`mise run test:acceptance` to exercise the board, a deadline and a stalled observer.

## Collect results in board order

Suppose the workspace inputs are 3, 1 and 2. Each session doubles its input.
Two slots can process independent jobs concurrently. The reducer sees the
successful rows in input order and builds `Vector(6, 2, 4)` even if the second
workspace replies first.

```scala
import kyo.*
import moonrockz.lander.actors.*

def readBoard(size: PoolSize, limit: FanOutLimit)
    : MapReduceReport[WorkerError, Int, Vector[Int]] < (Async & Abort[CoordinationError]) =
  Scope.run {
    for
      workers <- Actors.pool[Int, Int](size)(_ => WorkerSession(n => n * 2))
      deadline <- Clock.deadline(2.seconds)
      result <- Actors.mapReduce(
        Vector(3, 1, 2), limit, CompletionPolicy.BestEffort, Some(deadline)
      ) { (_, n, budget) =>
        Abort.run[WorkerError](workers.call(n, deadline = budget))
      }(_.map(_._2))
    yield result
  }
```

Use `PoolSize.of(2)` and `FanOutLimit.of(2)` to check settings before starting.
For a recurring refresh, create the pool in the owner scope and reuse it across
ticks. A pool creates one session per used slot on demand. The pool size limits
sessions. The fan-out limit applies to one coordination run.

Inspect `result.report.entries` as well as `result.reduced`. Every input keeps a
position, even when a call expires. To preserve application identifiers, pass
a vector of `Branch(id, payload)` to `Actors.gather`. Parse each unique ID with
`BranchId.parse` before starting. The limit is 128 Unicode scalar values. Empty
names, ASCII controls and DEL are invalid.

| Completion policy | When collection ends |
| --- | --- |
| `All` | Every row succeeds or one fails. |
| `FirstSuccessful` | One row succeeds or all fail. |
| `Quorum(k)` | The required successes arrive or become impossible. Use `QuorumCount.of` to construct a positive count. |
| `BestEffort` | Every row settles or the deadline arrives. The report remains satisfied even with missing rows. |

The coordinator marks unfinished rows cancelled after an early decision and
expired at the deadline. Pass the same `Clock.Deadline` to each worker. Zero
time remaining wins over a simultaneous reply. On external interruption Kyo
can still be releasing branch resources after the caller joins. Inspect cleanup
after the owning scope exits, as in [J2.9 coordination](coordination.md).

## Schedule the refresh

Start an actor whose handler collects the board. Pass its reference to
`Actors.sendAfter(ref, delay, Refresh)` for one refresh or
`Actors.sendRepeated(ref, schedule, Refresh)` to repeat. Construct delays with
the core `TimeLimit`. Choose `ActorSchedule.fixed(delay)` or
`ActorSchedule.exponential(first, maximum)`. Apply `upTo(count)` with a checked
`MessageCount` to cap the number of sends.

A full mailbox delays admission. The next delay starts once admission succeeds.
The owner scope cancels pending timers on exit. Calling `timer.cancel` leaves
admitted messages in place. Use `timer.join` to await completion.

For debouncing, use `Actors.startTimed[State, Message, Key]`. The handler receives
`(timers, state, message)`. Calling `timers.startSingle(key, delay, message)`
replaces that key and removes its old queued tick. `timers.cancel(key)` also
removes pending ticks. Keys are local to this actor. No ordering guarantee applies
to simultaneous timers on independent live fibers. For deterministic tests and
selective receive, see [Poll and renew a session](actor-scheduling.md).

## Observe the actor

Obtain `hub <- Actors.events` and `probe <- hub.subscribe()` inside a Kyo scope.
Start the actor through `hub.runtime.start`. Read `probe.take` to wait for an event
or `probe.poll` for an immediate snapshot. Match addresses to the actor handle.

- `Started` precedes delivery. `Ended` follows cleanup and includes the terminal outcome.
- `Undelivered` distinguishes a full mailbox, a closed target and discarded work.
  Messages returned by explicit close stay with the owner. Events omit message bodies by default.
  See [Trace missing orders](runtime-events.md) for payloads and actor subscribers.
- A full subscription increments its own `dropped` count. Other subscribers keep
  receiving events. Call `unsubscribe` or leave the subscriber scope to detach it.

The default `Actors.start` stays silent. Pass the same observed runtime explicitly
where several owners should publish to one channel.

## Route calls and recover a slot

`Actors.router` selects from existing references without another mailbox.
Round robin advances on every attempt, including rejection. For affinity, pass
`Routing.Keyed` with a stable hash. Selection treats the bits of a Scala `Long`
as unsigned. Keep the order and size fixed to preserve placement.

In a pool, interactive requests precede waiting batch requests. Each tier is FIFO.
The pending bound applies per slot. Handle `Busy` when it fills. Cancelling queued
work removes only that job. `Expired` means the budget ran out before invocation,
including during initialization. `TimedOut` means the invocation had started.
The pool retires failed or interrupted sessions and never replays an active job.
Use `shutdown` or leave the scope to stop the pool. Session release is synchronous.

## Verify the binding

Extend `moonrockz.lander.actors.tck.ActorPlatformContract` with
`def platform: ActorPlatform` and run the J2.2 `ActorContract` for the base API.
Use `sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`
for the supplied implementation. Virtual clock tests use explicit gates before
advancing time. No remote worker driver, elastic membership,
Wasm or GraalVM Native Image runtime is qualified by these tests.
