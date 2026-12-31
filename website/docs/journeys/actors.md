---
sidebar_position: 10
---

# Run a typed counter (J2.2)

A counter accepts increments from several callers. Each caller can read the total
without holding a lock or sharing mutable state. Use `moon-lander-actors` on the
JVM, Scala.js or Scala Native.

## Start the counter

Give each message its own case. The type of the reply port fixes the response
type at compile time. A single handler sees the previous state and decides
whether to continue or stop.

```scala
import kyo.*
import moonrockz.lander.actors.*

enum Counter:
  case Add(amount: Int)
  case Read(reply: Reply[Int])

def count: Int < (Async & Abort[ActorError]) =
  Scope.run {
    for
      actor <- Actors.start[Int, Counter](0) { (n, message) =>
        message match
          case Counter.Add(value) => Next.Continue(n + value)
          case Counter.Read(reply) => reply.send(n).andThen(Next.Continue(n))
      }
      _ <- actor.ref.send(Counter.Add(7))
      total <- actor.ref.ask(Counter.Read.apply)
    yield total
  }
```

The result is `7`. The read waits behind the increment even if the increment
suspends. Each actor has its own consumer. Give producers the `ActorRef[Counter]`
and keep the `Actor[Counter]` handle for shutdown. Both expose the same local
address. An address alone cannot send a message.

## Bound the backlog

`send` returns when the mailbox admits the message. The default mailbox holds
128 waiting messages in addition to the active handler. A full mailbox suspends
senders. Cancelling a blocked send leaves no message. Once admitted, a message
stays queued even if the caller stops waiting.

Use `MailboxCapacity.of(3).map(MailboxPolicy.Bounded(_))` to build a policy
from a checked capacity. Handle `InvalidCapacity` before passing the policy as
the second argument to `start`. Choose `MailboxPolicy.Unbounded` only when the
application limits outstanding work elsewhere.

For immediate feedback, match `ref.trySend(message)` on
`moonrockz.lander.actors.Admission` (`Accepted`, `Full` or `Closed`).
Use an explicit import for this enum if you also import `kyo.*`.
`queuedCount` and `waitingSenders` are snapshots. A handler that waits for a
reply from its own mailbox can block forever.

## Ask for a reply

A single 30-second deadline includes both admission and the reply. Pass
`WaitPolicy.Within(limit)` with a core `TimeLimit` for a different deadline,
or `WaitPolicy.UntilStopped` to wait until a reply or termination. Only the
first reply is delivered. Later replies, including replies after cancellation
or timeout, return `ReplyOutcome.Expired`.

Handle `ActorError.TimedOut`, `Closed` and `Failed` through Kyo `Abort`.
`tryAsk` returns `Absent` on timeout and preserves the other errors.
An admitted increment may already have taken effect when a caller times out.
Retrying it could count twice.

## End the lifetime

| Operation | What happens to admitted work |
| --- | --- |
| `actor.drain` | Seals admission and waits through cleanup. A later close, stop, failure or cancellation can cut the drain short. |
| `actor.close` | Returns a FIFO vector of queued messages once, even when empty. Discarded asks fail promptly. The current handler can still reply. |
| `actor.cancel` | Discards queued work, requests cooperative interruption and waits for termination. |
| `actor.join` | Observes termination without starting shutdown. Leaving this wait or a drain wait does not cancel the actor. |

`Next.Stop` ends the actor. Normal scope exit cancels live actors and waits
for cleanup. Supply `onStop = () => ...` for a synchronous Kyo release.
`join`, `drain` and `cancel` return an `ActorEnd` of `Completed`, `Cancelled`
or `Failed(cause)`. Inspect the result to detect failure. A handler failure
takes precedence over a cleanup failure. Siblings continue independently.

## Verify an implementation

Extend `moonrockz.lander.actors.tck.ActorContract` from
`moon-lander-actors-tck` and supply `def runtime: ActorRuntime`. Run the built-in
implementation with `sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`.
Run the counter scenarios with `mise run test:acceptance`.

This slice covers anonymous state actors. Named discovery, selective receive,
service actors, topics, supervision and eventing bridges remain outside it.
The protocol uses direct typed calls with no runtime classpath scanning, reflection
or dynamic proxies. Scala Native tests do not qualify GraalVM Native Image packaging.

For a typed result and a reusable protocol see
[J2.12 — Run a receive program in a test and an actor](receive-programs.md).

Continue with [J2.3 — Refresh a workspace board](actor-work.md) to schedule work,
observe lifecycle events and coordinate independent reads across worker sessions.
