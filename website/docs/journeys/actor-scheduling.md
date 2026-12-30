# Poll and renew a session (J2.11)

A session polls a service three times. A busy session can also get an extension
while its old expiry is already in the mailbox. Use a scoped send for a poll
that should survive admission. Use a keyed timer for an expiry the session
can withdraw.

## Choose the delay sequence

Parse durations with `TimeLimit.ofMillis` or `ofSeconds` and counts with
`MessageCount.of`. Handle a failed parse at the configuration boundary.
`ActorSchedule.fixed(second).upTo(three)` waits a second before each poll.
Using `upTo` again can only shorten the sequence. Without a count, use
`delays.take(n)` to inspect a finite prefix.

For retries, `ActorSchedule.exponential(first, maximum)` caps the first
delay and every doubling. Starting at one second with a five-second maximum
gives 1, 2, 4, 5, 5 seconds. Each call to `delays` starts fresh.

## Run a controlled session

This example uses `moon-lander-actors` on JVM, Scala.js and Scala Native.
A single advance admits all three polls. Draining the actor waits for the
handler to finish before reading the log.

```scala
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit

val polls = ActorTestClock.run { clock =>
  Scope.run {
    val second = TimeLimit.ofSeconds(1).getOrElse(sys.error("delay"))
    val ten = TimeLimit.ofSeconds(10).getOrElse(sys.error("advance"))
    val three = MessageCount.of(3).getOrElse(sys.error("count"))
    for
      log <- AtomicRef.init(Vector.empty[String])
      session <- Actors.start[Unit, String](()) { (_, message) =>
        log.updateAndGet(_ :+ message).andThen(Next.Continue(()))
      }
      rule = ActorSchedule.fixed(second).upTo(three)
      timer <- Actors.sendRepeated(session.ref, rule, "poll")
      _ <- clock.advance(ten)
      _ <- timer.join
      _ <- session.drain
      messages <- log.get
    yield messages
  }
}
```

Live applications use the same send operations inside a Kyo scope. The
runtime uses Kyo time by default. For a single notification use
`Actors.sendAfter(session.ref, second, "notice")`. Cancelling before
admission reports `Stopped`. Cancelling after the final admission reports
`AlreadyFired` and leaves that message queued. Scope exit stops pending work.

A bounded mailbox can delay a poll. If a ten-second timer waits two seconds
for space, its next tick is due at second 22. It cannot build a backlog of
missed sends. Closure stops a repeat. To supervise a group of timers use
`TimerScope.run` with `TimerDestination.actor(ref)`, a Kyo channel, or a
nonblocking callback. If you wrap an actor reference, forward both arguments to
`sendTick(message, admission)`. This keeps the target in charge of marking
a parked or admitted send. A callback failure reaches the group as
`ActorError.Failed`. Adapt the input with `contramap`.

## Withdraw the old expiry

Give each independent timer a key. Here only a renewal replaces the expiry.
The first message starts the timer. The example assumes a checked `ttl`.

```scala
enum Key:
  case Expiry
enum Session:
  case Renew, Expire

def session(ttl: TimeLimit) =
  Actors.startTimed[Unit, Session, Key](()) { (timers, _, message) =>
    message match
      case Session.Renew =>
        timers.startSingle(Key.Expiry, ttl, Session.Expire)
          .andThen(Next.Continue(()))
      case Session.Expire => Next.Stop
  }
```

Replacement invalidates an old tick waiting for space or already queued.
It cannot retract a message that the handler has taken. Other messages stay
in order. `timers.cancel(Key.Expiry)` drops the pending expiry. When using a
retained table, `tryStartRepeated` reports `TimerStart.Closed` after shutdown.

For an initial timer before any message, use `Actors.receive[Session, Key]()`
and start it through `inbox.timers`. The program is the sole reader. Use
`inbox.select` to leave unmatched messages queued, or `inbox.within(ttl)`
to distinguish a message, closure and timeout. A selector can invalidate a
tick before claiming it. A bounded `ActorCleanup.Within` reports
`ActorEnd.Failed(CleanupTimedOut(limit))` on expiry after normal completion.

## Decide what the test needs to observe

`ActorTestClock.run` starts at zero. It orders registered actor alarms by
deadline and registration, including repeated sends. A blocked admission
lets virtual time continue. Nested actors inherit time and an ask uses its
destination's clock. If a child installs the first alarm asynchronously,
use `clock.awaitPending()` before advancing. Pass a checked `MessageCount`
to wait for several registrations. A readiness signal from the child can
identify a specific registration when other alarms are active.

Admission and handler completion are separate observations. For an actor
that forwards a message through forty more actors before the next deadline,
have the last actor complete a promise. Use
`clock.advanceAndAwait(window)(delivered.get)` when the first alarm starts
that relay. The barrier runs after **each** alarm. It must be able to finish
at the current time. Use a fresh test clock around each scoped scenario.
Independent live fibers have no equal-deadline start order guarantee.

Run `mise run test:acceptance` for both session scenarios. The public
`ActorPlatformContract` also exercises stalled destinations, cancellation,
selection and cleanup. See [Trace missing orders](runtime-events.md) for
observing a closed destination.
