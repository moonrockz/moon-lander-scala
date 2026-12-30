# Trace missing orders (J2.10)

An order worker stops taking messages. Did a customer hit a full queue,
send to a closed worker, or lose work the worker had already accepted?
Use an event channel to answer those questions on JVM, Scala.js and Scala Native.

## Attach a probe before starting work

Run this example inside the application. The probe waits for the worker's
end instead of polling its status. Sending one more order after that gives
a deterministic rejection.

```scala
import kyo.*
import moonrockz.lander.actors.*

final case class Order(item: String, quantity: Int) derives Schema

val trace = Scope.run {
  for
    hub <- Actors.events
    probe <- hub.subscribe()
    worker <- hub.runtime.start[Unit, Order]((), payload = PayloadPolicy.json[Order]) {
      (_, _) => Next.Stop
    }
    started <- probe.take
    _ <- worker.ref.send(Order("coffee", 1))
    ended <- probe.take
    admission <- worker.ref.trySend(Order("tea", 2))
    missed <- probe.take
  yield (started, ended, admission, missed)
}
```

The events share `worker.address`. The final event carries `Undelivered.Closed`
and the Ion struct for the tea order. Use `probe.poll` for an immediate read.
Each subscription has its own capacity and `dropped` counter. Monitor that
counter before relying on a bounded probe to account for every loss.

## Follow the right lifetime

`Actors.start` stays silent. Pass the same `hub.runtime` into independent
scopes to collect their events together. For a worker that owns children,
use `hub.runtime.startWith`. Its initializer can fail before any event. In
the handler, call `ctx.runtime.start` in the provided scope. The child then
shares the channel and finishes cleanup before the parent's end. A fresh
`Actors.start` in that handler stays independent of the channel.

`Started` means the worker can receive. `Ended` follows cleanup and carries
the outcome reported by the handle. Closing admission and completing cleanup
are distinct. To know that processing has ended, await `join` or observe
`Ended`. If you send immediately after `close`, cleanup can finish before
your send runs. Both traces are valid only in that race.

| Timing of the rejected send | Events for this actor |
| --- | --- |
| A handler still holds shutdown open | Started → Closed → Ended |
| Cleanup finishes first, including any send after join | Started → Ended → Closed |

Here Closed means an `Undelivered` event with reason `Closed`. The message
is rejected in either case.

## Count losses from an actor

A subscriber can combine runtime events with ordinary commands. For example,
ask a counter for the totals after the worker has ended.

```scala
enum Counter:
  case Observe(event: ActorEvent)
  case Totals(reply: Reply[Map[Undelivered, Int]])

def attach(hub: RuntimeEvents) =
  for
    counter <- hub.runtime.start[Map[Undelivered, Int], Counter](
      Map.empty, MailboxPolicy.Unbounded
    ) {
      case (counts, Counter.Observe(ActorEvent.Undelivered(_, why, _))) =>
        Next.Continue(counts.updated(why, counts.getOrElse(why, 0) + 1))
      case (counts, Counter.Totals(reply)) =>
        reply.send(counts).andThen(Next.Continue(counts))
      case (counts, _) => Next.Continue(counts)
    }
    registration <- hub.subscribe(counter.ref.eventTarget(Counter.Observe.apply))
  yield (counter, registration)
```

Use `counter.ref.ask[Map[Undelivered, Int]](Counter.Totals.apply)` to read
the counts after earlier deliveries. An unbounded counter trades drop
protection for memory. Use a bounded mailbox when traffic can outpace it.

| Reason | What happened |
| --- | --- |
| `Full` | A non-waiting send or `ctx.reenqueue` found no room. |
| `Closed` | Admission had already ended. |
| `Discarded` | Stop, failure or cancellation removed queued work in FIFO order. |

For a capacity-one worker blocked on order 1, enqueue 2 and try 3. Cancel,
then try 4 and 5. Expect one full, one discarded and two closed. An explicit
`close` instead hands pending work back to its caller without counting it
as discarded.

A full observer loses only its own delivery. Its losses never trigger
more runtime events. A closed observer detaches on the next delivery.
Call `registration.unsubscribe` or exit the subscription scope to stop
delivery without shutting down the counter. Closing the hub ends all
subscriptions and makes future subscriptions fail with `EventError.Closed`.

## Limit what leaves the worker

The default omits message bodies. JSON and Ion policies disclose the
whole encoded value. For a protocol with credentials, allowlist fields.

```scala
final case class User(value: String)
final case class Secret(value: String)
final case class Login(user: User, secret: Secret)

val safe = PayloadPolicy.custom[Login] { login =>
  IonValue.Struct(Vector(
    "user" -> IonValue.Text(login.user.value),
    "secret" -> IonValue.Text("[redacted]")
  ))
}
```

Pass `payload = safe` when starting that worker. For typed decimals and UTC
timestamps supply a `ToIon[M]` and choose `PayloadPolicy.ion[M]`.
`create` omits service closures. `respond` projects only the request.
Encoders and event wrappers run synchronously, so keep them short and
pure. Do logging or I/O inside the receiving actor. An encoder defect
omits the body and a mapping defect detaches the faulty destination.

## Verify your implementation

Run `sbt "actorsTckJVM/testFull; actorsTckJS/testFull; actorsTckNative/testFull"`.
The public `ActorPlatformContract` covers the counter, lifetime ordering,
losses and disclosure. The JVM acceptance scenario also routes an order and
an Ion symbol to a memory logger, then waits for a flush reply.
