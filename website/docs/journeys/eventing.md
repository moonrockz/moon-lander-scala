---
sidebar_position: 12
---

# Schedule a shipment from an order (J2.4)

A buyer orders seven items. Save the order first, then let a hosted reactor
schedule the shipment. If fulfillment goes offline, the order remains in the
store. The projection resumes at its last saved checkpoint.

Use `moon-lander-eventing` alongside [eventing-scala](https://github.com/moonrockz/eventing-scala)
0.7.0 on JVM, Scala.js or Scala Native. The runnable example uses
`eventing-memory` for two independent stores and a checkpoint store.
Run `mise run test:acceptance` to exercise the journey in `eventing.feature`.
The complete wiring lives in `EventingSteps.scala` in the JVM acceptance module.

## Place the order

Supply a typed `Decider`, an `EventCodec` and a generator of unique event IDs.
Here is the sender for an integer quantity, an integer total and a string rejection.
The examples use `kyo.*`, `moonrockz.eventing.*`, `moonrockz.lander.eventing.*`
and `moonrockz.lander.mediator.*`.

```scala
def orderSender(
    store: EventStore,
    place: Decider[Int, Int, Int, String],
    ids: IdGenerator,
    notifyBuyer: Topic[Unit, StoredEvent[Int], String]
)(using EventCodec[Int]) =
  EventBridge.sender[Unit, Int, Int, Int, String](
    DeciderRunner(store, place, ids),
    publisher = EventPublisher.perEvent(notifyBuyer)
  )
```

For a parsed `StreamId` and `CorrelationId`, call
`sender.send((), StreamCommand(order, 7, EventMetadata(Present(correlation))))`.
Middleware can enrich the context. The sender's optional `metadata` function
selects the metadata for every event. Use `EventBridge.step` to preview a pure
decision or `EventBridge.preview` to run it through sender middleware.

| Result | What the application knows |
| --- | --- |
| `Accepted` | The runner returned the stored records. Ordered publication ran if configured. |
| `NoOp` or `Rejected` | No notification ran. Use `EventBridge.reject` to translate domain rejection to a mediator error. |
| `EventStoreError` | The runner failed. Read the stream before retrying. Decoding or saving a snapshot can fail after append. |
| `PostCommitFailure` | The commit succeeded. Inspect the stream ID, last version, committed count, zero-based index and cause. Recover the notification separately. |

A topic waits for all subscribers. `DispatchMode.Concurrent` overlaps subscribers
for a single notification. The next event waits for that group. For a single
batch use `EventPublisher.batch`, whose failure index is zero.
`RecordAndContinue` reports failed notifications to the observer and attempts the
remaining events. A direct topic is best effort. Use a checkpointed projection
when a consumer needs replay.

## Route to a shipment actor

Start one actor per shipment stream inside a Kyo `Scope`. Pass the shipment
store, decider and ID generator to `DeciderActor.spawn`. The actor folds the
stream once, answers `state` from memory and handles one command at a time.
It reloads and re-decides after an optimistic conflict. Even the last conflict
refreshes the cache. A failed refresh or undecodable commit closes the actor.
A timed-out ask can still have committed. Use stable command identities and
make the decision safe to repeat.

To wire the actor into a reactor, use this dispatcher with
`EventServices.reactor`. Map actor errors into the store error channel expected
by a projection. Treat a rejected shipment as a failed delivery here.

```scala
import moonrockz.lander.actors.ActorError
import moonrockz.lander.hosting.*

def ship(actor: DeciderActor[Int, Int, Int, String])(
    ctx: RunContext[Unit], quantity: Int, metadata: EventMetadata
): Unit < (Async & Abort[EventStoreError]) =
  Abort.run[ActorError](actor.execute(quantity, metadata)).map {
    case Result.Success(CommandOutcome.Rejected(_)) =>
      Abort.fail(EventStoreError.StorageError("shipment rejected"))
    case Result.Success(_) => ()
    case _ => Abort.fail(EventStoreError.StorageError("shipment unavailable"))
  }
```

Each emitted command keeps the order's correlation ID. Its causation ID is
the order event ID. Custom metadata stays with the source. For a direct topic,
`EventBridge.handler` accepts a route function and a target sender.

## Run fulfillment with the host

```scala
def fulfillment(
    service: ServiceName, projection: ProjectionName,
    orders: EventStore, checkpoints: CheckpointStore,
    actor: DeciderActor[Int, Int, Int, String],
    ready: RunningProjection => Unit < Sync
)(using EventCodec[Int]) =
  ServicePlan.empty[Unit].add(
    EventServices.reactor[Unit, Int, Int](
      service, projection, orders, checkpoints, BatchSize.first,
      Reactor(quantity => Chunk(quantity)),
      startup = StartupMode.CatchUpBeforeReady,
      started = ready
    )(ship(actor))
  )
```

Handle registration errors, then run the plan inside the actor's owning scope.
The start hook catches up existing orders before exposing the handle.
`Background` lets the host start while the first batch runs. Call `wake` after
a new order commits to avoid waiting for the next poll. Wakes coalesce and
cannot bypass backoff. A handler failure leaves the checkpoint in place, so
a retry can deliver the same command again. Keep shipment events in a separate
store or filter the source stream type to avoid a feedback loop.

Use `EventServices.projection` with a runner factory for custom views, or
`ProjectionActor.start` for direct scoped use. `FailurePolicy.StopAfter`
counts consecutive failures. Success resets the count. Codec errors stop
immediately by default. `StopHost` reports a worker fault while
`StopServiceOnly` keeps the host running. Use `EventingObserver.logging` for
structured fields without custom metadata, payloads or error text.

On shutdown the worker finishes the active batch and saves its checkpoint.
The host timeout can interrupt that work. For direct use call `stop` before
leaving the scope for graceful drain. Scope release alone cancels the worker.

## Verify another store

Extend `moonrockz.lander.eventing.tck.EventingContract` in a test project with
fresh `newStore` and `newCheckpoints` effects. Run `testFull` for every supported
target. The repository's `MemoryBridgeTest` demonstrates the binding.
