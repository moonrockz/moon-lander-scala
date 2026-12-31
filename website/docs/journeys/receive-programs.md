# Run a receive program in a test and an actor (J2.12)

A session needs a greeting and a PIN. Either can arrive first, and other
messages may be waiting. Describe the protocol once as a `Receive[M, A]`.
Here `M` is a message and `A` is the value the owner gets when the actor
finishes. Start with a simpler protocol that reads three numbers.

## Join for a value

```scala
import kyo.{Admission as _, *}
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit

val one = Receive.next[Int]
val total = one.zipWith(one)(_ + _).zipWith(one)(_ + _)

val example = for
  actor <- Actors.startReceive(total)
  _ <- Kyo.foreachDiscard(Vector(1, 2, 3))(actor.ref.send)
  value <- actor.join
  fourth <- actor.ref.trySend(4)
yield (value, fourth)
```

Run `example` in a Kyo scope. It returns `(ReceiveEnd.Finished(6), Admission.Closed)`.
Share `actor.ref` with producers. Keep `close`, `drain`, `cancel` and `join`
with the owner. All joins see the same result after cleanup. Interrupting a
join leaves the actor running. A receive can also end with `MailboxClosed`,
`Cancelled` or `Failed(cause)`.

To trace the actor, subscribe to `events <- Actors.events` before calling
`events.runtime.startReceive(total)`. The subscription gets `Started` and
`Ended` for `actor.ref.address`. The value stays with the owner. Providers
implementing `RuntimeEvents` now return an `ActorRuntime & ReceiveRuntime`
from `runtime`. Standalone implementations of `ActorRuntime` are unchanged.

## Select messages and inspect leftovers

```scala
enum Login:
  case Hello(name: String)
  case Credentials(pin: Int)
  case Noise(text: String)

import Login.*

def login(limit: TimeLimit): Receive[Login, String] =
  val greeting = Receive.select[Login, String] {
    case Hello(name) => Present(name)
    case _ => Absent
  }
  val credentials = Receive.select[Login, Int] {
    case Credentials(pin) => Present(pin)
    case _ => Absent
  }
  greeting.zipWith(credentials)((name, pin) => s"$name:$pin")
    .within(limit)(Receive.done("timed out"))

def rehearse(limit: TimeLimit) =
  ReceiveTest.runTest(login(limit),
    Vector(Noise("x"), Credentials(7), Hello("ann"), Noise("y")))
```

Parse the limit with `TimeLimit.ofSeconds(5)` and handle a rejected value at
the configuration boundary. The fixed run returns `TestOutcome.Finished("ann:7")`
and `Vector(Noise("x"), Noise("y"))`. Use `runMessages` when only the optional
value matters. The PIN in this example is synthetic. Keep real credentials
out of logs and results.

A synchronous selector returns a projection of the oldest match. A failure
leaves the candidate in the mailbox. Skipped messages still take capacity.
With capacity one, a skipped message can block the very producer you need.
Use a deadline and handle the skipped input in the fallback, or reserve
enough capacity for the protocol.

| At the end of fixed input | Effect on an unsatisfied read |
| --- | --- |
| `TestEnd.Wait` (default) | Return `Waiting` immediately. |
| `TestEnd.Expire` | Spend the nearest wait budget and run its fallback. Without a limit return `Waiting`. |
| `TestEnd.Close` | Offer the queued input, then take the closure branch or return `MailboxClosed`. |

Each run has a fresh cursor. The fixed runner creates no actor or clock.
Effects you supply still execute. Use controlled substitutes for external I/O.

## Rehearse the deadline

```scala
import ScriptStep.*

def beforeDeadline(fiveSeconds: TimeLimit, justBefore: TimeLimit) =
  ReceiveTest.runScript(login(fiveSeconds),
    Vector(Deliver(Hello("ann")), Advance(justBefore), Deliver(Credentials(7))))
```

At 4,999 ms the login succeeds. At 5,000 ms it times out before the next
delivery. Consecutive deliveries arrive together. An advance can span
several waits, and the runner stops consuming steps at completion or failure.
Only time parked waiting for input counts against `within`. A nonmatch
does not reset the limit. Outer limits win ties.

A scripted `Receive.eval` can sleep on Kyo virtual time. For example,
`Receive.eval[Int, Int](Async.sleep(1.second).andThen(42))` finishes
with 42 after an advance of one second. Half a second alone gives
`Waiting`. Use a fresh clock and put an advance at each expected Kyo
wake. The script observes pending sleeps and Kyo exposes their completion
at the supplied advance boundaries. Substitute external I/O in a test.

For a step that asks a silent actor on a shared `ActorTestClock`, pass that
clock and `WorkBarrier(threeSeconds, () => clock.awaitPending())` to
`runScript`. This example assumes the ask registers the only alarm. With
other alarms, supply a signal specific to the operation. The barrier
coordinates the first `eval` or loop handler, which must be able to finish
by the declared boundary. Two seconds followed by one second drives the
same three-second ask. Ending at two seconds returns `Waiting` and releases
the pending work. A registered one-second ask under that same three-second
limit stops the clock at one second, leaving a two-second timer pending.
Use a fresh barrier for each run.

## Continue, stop or recover

- Use `map` to change the result, `flatMap` to choose the next receive,
  `andThen` to drop a value and `Receive.eval` for deferred Kyo work.
- `Receive.poll` takes the oldest message or runs its empty branch at once.
  A closed empty mailbox selects `onClosed` instead.
- `Receive.loop` carries state with `Next.Continue`. A `Next.Stop` consumes
  the delimiter and returns the previous state. Closure also returns that state.
  `receiveAll` handles mail until closure. `receiveN` takes a checked
  `MessageCount` and stops at that count or earlier closure.
- `recover` handles ordinary errors inside its operand. Handler errors occur
  after consumption. Cancellation bypasses recovery. A failed actor leaves
  siblings running in Scala.

Extend `moonrockz.lander.actors.tck.ReceiveContract` with a
`ReceiveRuntime & ActorPlatform`. Run the built-in implementation with
`sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`.
The depth cases cover 100,000 reads in both directions and nested recovery.
