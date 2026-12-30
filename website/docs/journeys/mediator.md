---
sidebar_position: 9
---

# Route a command and notify subscribers (J2.1)

A greeting service returns one reply. Two subscribers record the greeting and a
third can refuse it. The caller needs to know who failed and whether the other
subscribers finished. Run the example journey from the repository root with
`mise run test:acceptance`. The scenarios also cover waiting subscribers and a
service that misses its deadline.

## Ask for a greeting

Use `moon-lander-mediator` on the JVM, Scala.js or Scala Native. The following
program runs inside an existing Kyo application. Its four sender type arguments
are the context, request, reply and application error. Use `Nothing` when the
handler has no application-specific failure.

```scala
import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.logging.Logger
import moonrockz.lander.mediator.*

final case class Greet(name: String)

def greet(logger: Logger, limit: TimeLimit): Dispatch[Nothing, String] =
  val sender = Mediator.sender[String, Greet, String, Nothing] {
    (prefix, request) => s"$prefix ${request.name}"
  }.use(Middleware.logging(logger))
   .use(Middleware.timeout(limit))
   .use((_, request, next) =>
     next(request.copy(name = request.name.trim)).map(_ + "!")
   )

  sender.send("Hello", Greet(" Ada "))
```

The result is `Hello Ada!`. The compiler checks requests against the sender.
A second handler needs a separate sender. Use an application error such as
`Closed` in place of `Nothing` to allow `Abort.fail(Closed(...))` and handle
the unchanged error with `Abort.run[Closed | MediatorError]`.

## Apply policy around the call

The first step is outermost. Here the logger observes the deadline as well as
the handler. It records entry and then success, failure or cancellation. These fixed
messages omit the name, reply and error details.
Use a scoped logger to add a correlation ID. Put only public text in
`MediatorError.Rejected` because its reason appears in the message.

A custom step receives the same context and a continuation bound to that context.
Return a cached reply directly to skip the inner steps. Otherwise call `next`
once and consume the returned computation once inside the step. Never save,
fork or replay it. Use `Middleware.before` for a check, `Middleware.after` to
observe success and `Middleware.ensuring` for synchronous cleanup on every exit.
The cleanup ends before the caller has the reply or the failure. A function that is
generic in its error type needs a `ConcreteTag[E | MediatorError]` to use it, as
`Middleware.logging` does. In a custom step, name the failure type if you call
Kyo's `Sync.ensure` yourself: `Sync.ensure[R, E | MediatorError, Async](_ => cleanup)(next(input))`.
The short form runs the cleanup of a typed failure after the caller has the failure.
Keep cleanup small and infallible. A nonfatal cleanup defect is discarded to
preserve the original outcome.

## Publish the reply

Pass the greeting to this function. A topic starts with one subscriber.
Each `add` returns a new topic, leaving the original usable.

```scala
def notifySubscribers(greeting: String): Result[MediatorError, Unit] < Async =
  for
    received <- AtomicRef.init(Vector.empty[String])
    topic = Mediator.topic[Unit, String, Nothing]((_, text) =>
      received.updateAndGet(_ :+ text).unit
    ).add((_, _) => Abort.fail(MediatorError.Rejected("closed")))
     .add((_, text) => received.updateAndGet(_ :+ text).unit)
    result <- Abort.run[MediatorError](topic.publish((), greeting))
  yield result
```

Both recorders receive the greeting. Match
`Result.Failure(MediatorError.PublishFailed(report))` and read
`report.failures.map(_.position)` to get `Vector(2)`. Positions start
at one. Use `report.failures.lift(0)` to inspect the first failure and its Kyo
`cause`. Log only the aggregate message. Causes can contain private information.
Topic middleware can handle the aggregate once after all subscribers finish.

Use `publishConcurrent` when subscribers may overlap. It allows one concurrent
operation per subscriber and waits for all results. The report keeps registration
order even when completions arrive out of order. Keep the default `publish`
when a subscriber depends on the previous one. Immediate and suspended handlers
share a flat list. Use [`Mediator.wrapTopic(original)`](mediator-composition.md)
to pass through the original report until the first `add`. That addition makes
the original group slot one.

## Stop the work

Construct a deadline with `TimeLimit.ofMillis(50)` and handle invalid input
before calling `greet`. Middleware expiry interrupts its inner computation and
raises `MediatorError.TimedOut(limit)`. A subscriber's own timeout counts as
one failed slot. Interrupting the caller stops active work and skips pending
sequential subscribers. Cancellation requires cooperative Kyo work. It cannot
preempt arbitrary blocking code or undo side effects.

## Verify another implementation

Depend on `moon-lander-mediator-tck` in test scope and supply your public factory.

```scala
import moonrockz.lander.mediator.tck.MediatorContract

class MyMediatorTest extends MediatorContract:
  def mediator: Mediator = Mediator // replace with your implementation
```

Run `mise exec -- sbt "mediatorJVM/testFull; mediatorTckJVM/testFull"`.
Use the `JS` and `Native` suffixes for the other targets. The contract suite
uses promises to coordinate subscribers and Kyo virtual time to check a
pending call at 49 ms and expiry at 50 ms.
