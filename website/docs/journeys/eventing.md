---
sidebar_position: 12
---

# Schedule a shipment from an order (J2.4)

A buyer orders seven items. Save the order first, then let a hosted reactor
schedule the shipment. If fulfillment goes offline, the order remains in the
store. The projection resumes at its last saved checkpoint.

Three modules share the package `moonrockz.lander.eventing`. Take only the ones that your program needs:

| Your program | Module | It brings |
| --- | --- | --- |
| Sends commands through a mediator | `moon-lander-eventing-mediator` | `EventBridge`, `EventPublisher` and the mediator |
| Owns a stream in an actor, or runs projections in a host | `moon-lander-eventing-actors` | `DeciderActor`, `ProjectionActor`, `EventServices`, the actors and the host |
| Only observes and classifies | `moon-lander-eventing` | `Telemetry`, `EventLog`, `StoreErrorKind`, `BackoffPolicy` and no runtime |

They work with [eventing-scala](https://github.com/moonrockz/eventing-scala)
0.7.0 on JVM, Scala.js and Scala Native. The runnable example uses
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
remaining events. `EventBridge.publishAll` publishes stored events that you already have. A direct topic is best effort. Use a checkpointed projection
when a consumer needs replay.

## Route to a shipment actor

Start one actor per shipment stream inside a Kyo `Scope`. Pass the shipment
store, decider and ID generator to `DeciderActor.spawn`. The actor folds the
stream once, answers `state` from memory and handles one command at a time.
It reloads and re-decides after an optimistic conflict. Even the last conflict
refreshes the cache. A failed refresh or undecodable commit closes the actor.
A timed-out ask can still have committed. Use stable command identities and
make the decision safe to repeat.

### Start from a snapshot

A long stream makes each start slow. Give the actor a snapshot store, and it reads
only the events after the last snapshot:

```scala
def warm(id: StreamId, events: EventStore, shelf: SnapshotStore, every: SnapshotPolicy,
    ship: Decider[Int, Int, Int, String], ids: IdGenerator
)(using EventCodec[Int], SnapshotCodec[Int]) =
  DeciderActor.spawn(
    id, events, ship, ids,
    snapshots = Present(SnapshotConfig(shelf, EventClocks.runtime, every))
  )
```

`SnapshotPolicy.every(100)` gives a checked policy that saves after each 100 events.
After a commit the actor works in this order: telemetry, `fanOut`, save, reply. So a
slow snapshot store makes the reply slower.

A failed save does not change the reply. The caller gets `Accepted`, the observer gets
`Telemetry.SnapshotFailed`, and the next commit tries again. A snapshot of another
stream or schema version, one that does not decode, and one that is ahead of its stream
all cause a full read. The actor cannot detect a snapshot whose state is wrong for its
version, so the snapshot store must be correct for that. A failed load is a store error
and stops the start.

Old records need an `upcaster`, and `readBatchSize` limits one read of a long stream.

### Test the decisions without an actor

`DeciderActor.receive` gives the same program as a value. `ReceiveTest.runTest` runs it on
a list of `DeciderMessage`s, as [receive programs](receive-programs.md) shows. Each run
reads the stream again, so one value can run many times.

### Connect the actor to the reactor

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
`EventBridge.handler` accepts a route function and a target sender. To send the
commands to a typed actor destination, use `ActorReactions.projection(reactor, destination)(message)`.
A failed delivery keeps the checkpoint, so the batch runs again.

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
immediately by default. The default backoff starts at 100 ms, doubles and stops at
30 s. `StopHost` reports a worker fault while
`StopServiceOnly` keeps the host running.

Each projection reports its end one time, also when its scope cancels it:
`Graceful`, `Cancelled` or `Failed(kind)`.

## Read the log

`EventingObserver.logging` writes one record for each event, without custom metadata,
payloads or error text:

| Record | Level |
| --- | --- |
| `Eventing command executed with outcome {outcome} ({emitted_count} events)` | Information if accepted, else Debug |
| `Eventing command failed with {error_kind}` | Warning for a conflict, else Error |
| `Eventing post-commit publish failed at index {failed_event_index} after committing {committed_count} events` | Error |
| `Eventing projection batch processed {events_processed} events at position {last_position}` | Information with events, else Debug |
| `Eventing projection batch processed {events_processed} events`, before the first position | Debug |
| `Eventing projection batch failed with {error_kind} on consecutive failure {consecutive_failures}` | Warning |
| `Eventing projection stopped ({stop_reason})` | Information |
| `Eventing projection stopped after terminal failure {error_kind} ({stop_reason})` | Error |
| `Eventing snapshot save failed with {error_kind}` | Warning |

The stream, its type and the projection are context properties, such as `eventing.stream_id`.
An empty poll is a batch of zero events, so it gives a Debug record.

The `logger` of a service writes other records, which name the service:
`{Service} started projection {Projection}`, one for each failure that is tried again, and
one for the end. They hold the safe properties of the error, as `EventLog.failure` adds
them. They do not show batches that succeed. With a logging observer and a `logger`, a retry
and the end have a record in each set.

On shutdown the worker finishes the active batch and saves its checkpoint.
The host timeout can interrupt that work. For direct use call `stop` before
leaving the scope for graceful drain. Scope release alone cancels the worker.

## Verify another store

Extend `moonrockz.lander.eventing.tck.EventingContract` in a test project with
fresh `newStore` and `newCheckpoints` effects. Run `testFull` for every supported
target. The repository's `MemoryBridgeTest` demonstrates the binding.

[PORTING.md](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md#j217--complete-eventing-bridges)
maps each scenario of the source to its test.
