---
sidebar_position: 15
---

# Add audit to shipment notifications (J2.7)

A shipment already goes to three subscribers. Subscriber two can fail. You want
to notify an auditor as well, without changing the report that existing callers
receive. Keep the original topic and extend a wrapper around it.

## Bind the shipment handler

Put one handler for this signature in scope. The Scala compiler resolves
`Mediator.bind` at the call site. A missing or ambiguous handler is a compiler
error. There is no runtime search. When two policies need different handlers for
the same signature, use [explicit senders](mediator.md) or supply one with
`using`.

```scala
import kyo.*
import moonrockz.lander.mediator.*

final case class Shipment(id: String)
given Handler[Unit, String, Shipment, Nothing] = (_, key) => Shipment(key)

val shipments = Mediator.bind[Unit, String, Shipment, Nothing]
```

Use `Mediator.wrapSender(shipments).use(step)` to place a new policy **outside**
the original pipeline. Calling `shipments.use(step)` puts the step inside the
previously attached layers.

## Extend one group

This example makes both failures reproducible. The first and third subscribers
succeed. The second aborts with the shipment ID and the auditor aborts with
`"audit"`.

```scala
val core = Mediator.topic[Unit, Shipment, String]((_, _) => ())
  .add((_, shipment) => Abort.fail(shipment.id))
  .add((_, _) => ())

val original = Mediator.wrapTopic(core)
val extended = original.add((_, _) => Abort.fail("audit"))

def notifyShipment(id: String): Dispatch[String, Unit] =
  shipments.send((), id).map(shipment => extended.publishConcurrent((), shipment))
```

| Publication | Handler count | Failure positions |
| --- | ---: | --- |
| `original.publish` or `original.publishConcurrent` | 3 | 2 |
| `extended.publish` or `extended.publishConcurrent` | 2 | 1 for the group, 2 for audit |
| `core.add(audit)` directly | 4 | 2 and 4 |

The wrapper always runs the original group sequentially. With
`publishConcurrent`, audit can start before the first original subscriber
and finish before the group. Its failure still appears at position 2, after
the group's failure. Both modes report failures in registration order.
Use `publish` when audit must wait for all three original subscribers.
Both operations wait for every admitted subscriber on ordinary completion.
The original middleware stays inside the group.
Middleware attached to the wrapper surrounds the whole extended publication.

## Inspect a failure

Run `Abort.run[String | MediatorError](notifyShipment("a"))` inside Kyo.
Match `Result.Failure(MediatorError.PublishFailed(outer))`. The first failure's
`cause` is another `Result.Failure(MediatorError.PublishFailed(inner))`.
Read `inner.handlers` and `inner.failures.map(_.position)` to locate the original
second subscriber. The auditor's error stays separate.

Use `failures.lift(0)` for safe access to the first failure. Its **position** is
one-based. Log only the aggregate message. Causes may include private data.
An adapter can supply a vector of optional errors to
`MediatorError.fromPublishErrors`. Each `Absent` is a success. An empty or
all-success vector yields no error.

## Distinguish cleanup from recovery

**To stop work during shutdown**, interrupt the dispatch fiber. Active work
stops and pending sequential subscribers are skipped. Each entered
`Middleware.ensuring` hook runs once. The caller observes `Interrupted` even
if cleanup fails. This is an accepted difference from MoonBit, where protected
handler cleanup can replace cancellation with an error.

**To receive a cleanup error**, pass a cancellation signal in the typed context
and keep awaiting the send. In the R515 test the caller interrupts a Kyo promise.
The handler observes the signal with `getResult` and returns a typed error.
Both direct invocation and `send` preserve that error.

See [the exit examples](mediator-parity.md) for subscriber and whole-call limits.

## Verify an implementation

Extend `MediatorContract`, `DispatchContract`, `CompositionContract` and
`SuspensionContract` in separate test classes. Supply your `Mediator` to each.
Run `sbt "mediatorTckJVM/testFull; mediatorTckJS/testFull; mediatorTckNative/testFull"`
for the bundled implementation. Run `mise run test:acceptance` for the shipment
scenario. The [shared comparison](messaging-parity.md) remains a separate
MoonBit JS and Scala JVM check.
