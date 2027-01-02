# Design

## Context

`moon-lander-eventing` is one module with 770 lines. It depends on the actors, the host, the log and the mediator. It has
20 grouped scenarios (R104 to R109), which stay. The store, the deciders, the runners and the snapshot types come from
`eventing-core` 0.7.0. This change adds no library.

A note on the worked example: an order stream has 5,000 events. The program sends commands through a mediator, an actor
owns the stream, and a hosted reactor makes shipments.

## Goals / Non-Goals

**Goals:** 53 of the 54 pinned scenarios by name, three modules, snapshots, a protocol value for tests, and one log
vocabulary for both implementations.

**Non-Goals:** a mediator without effects, a new store, a port of each accessor of the source, and new pairs for
`tck:compare`.

## Decisions

### EVT-1. Three modules, one package (Owner)

```mermaid
flowchart TD
    core & logging --> eventing
    eventing & mediator --> em[eventing-mediator]
    eventing & actors & hosting --> ea[eventing-actors]
    em & ea --> tck[eventing-tck]
```

The source has one published module with four packages. Here the boundary is the dependency that a program takes. The
base has no runtime part, the mediator part needs only the mediator, and the actor part needs the actors and the host.

**Rejected:** four modules. The hosted services are 108 lines over an internal start of the projection actor. A fourth
module would save one dependency, and only for programs that use an actor and no host.

**Rejected:** a package for each module. Each caller would change its imports for no gain (SPL-1 of J1.29).

### EVT-2. `EventBridge` goes to the mediator module (Call)

`EventBridge` has mediator members (`sender`, `preview`, `reject`, `handler`) and pure ones (`step`, `react`,
`projection`). One object cannot be in two modules. The pure members move to the base as `Decision.step`,
`Reactions.react` and `Reactions.projection`. `EventBridge` stays in the mediator module and exports them, so a program
with the mediator changes only its build. `EventBridge.publishAll` is new and publishes stored events in order.

Two parts that both other modules use also go to the base: `PublishPosition`, and the function that reports a command
outcome to an observer (`EventBridge.observe` now). The hosted reactor uses `Reactions.projection`. The reviewer compiled
this arrangement with the present test kit.

**Rejected:** extension methods on `EventBridge`. They keep the old text and hide which module a program needs (SPL-2).

### EVT-3. The decider actor runs one program (Call)

```scala
enum DeciderMessage[C, S, E, R]:
  case Execute(command: C, metadata: EventMetadata, reply: Reply[Result[EventStoreError, CommandOutcome[S, E, R]]])
  case Query(reply: Reply[S])
  case Stop()

object DeciderActor:
  def receive[C, S, E, R](...): Receive[DeciderMessage[C, S, E, R], Result[EventStoreError, S]]
  def spawn[C, S, E, R](...): DeciderActor[C, S, E, R] < (Scope & Async & Abort[EventStoreError])
```

`spawn` reads the stream first, so its caller gets the error, and then starts the same loop that `receive` has. `receive`
reads the stream in each run, so one value can run many times. Its result is typed: a stream that cannot be read ends
with that error and not with an exception.

| State | Data | Next |
| --- | --- | --- |
| Hydrating | none | Warm, or Ended with the store error |
| Warm | state, version, version of the last snapshot | Warm, or Ended |
| Ended | final state, or the store error | none |

The loop owns the state as a parameter. Each step returns `Warm` or `Ended`, so there is no reference that can disagree
with the loop. `Receive.loop` returns the state *before* the last step, which is wrong after `StopAfterReply`, so the
program uses `Receive.next` with its own recursion. The handler for a closed mailbox is only around `next`. Around the
whole loop, each message would keep the context of the one before it, and the memory would grow.

**Rejected:** a program that is ready only after the stream was read. The second run would start with old data.

`join` and `stop` of the actor stay. They give an `ActorEnd`, and the program gives a `ReceiveEnd`, so the module has its
own total conversion over the public cases. `Finished` is `Completed` also when its value is a store error, because R107
says that an undecodable commit replies and then completes. `stop` stays a drain and does not send `Stop()`, so the
commands that wait are still run.

### EVT-4. Snapshots use the types of eventing-core (Owner for the failed save)

`SnapshotConfig`, its source, its codec and its policy are public. The members that restore and save are not, so the actor
has its own two functions over the public parts. A snapshot with another schema version, another stream or a payload that
does not decode means a full read. A failed load is an error of the store and is not hidden.

`DeciderRunner` and the source do not compare a snapshot with its stream. A snapshot of version 1 over an empty stream
then gives a state that no event made, and each conflict loads it again. Here the actor asks the store for the version
of the stream when it has a snapshot, at the start and after a conflict. If the stream is absent or behind the snapshot,
the actor reads the full stream. This is one more read, and only with a snapshot. The actor cannot see a snapshot whose
state is wrong for its version. The guide says that the snapshot store must be correct for that.

After a commit the order is: telemetry, fan-out, save, reply. The first two are as they are now. The source reports the
command after the save. In the example the actor reads at most the events after the last snapshot.

The source and `DeciderRunner` reply with the error when a save fails after a commit. The caller then cannot tell a lost
command from a stored one. Here the caller gets `Accepted`, and the observer gets `Telemetry.SnapshotFailed(stream, kind)`
at Warning. This includes a state that does not encode. The version of the last snapshot does not change, so the next
commit tries again. A terminal commit still stops the actor.

A fan-out or a save that does not return holds the reply back. The ask of the caller then ends with its time limit, and
that result stays ambiguous, as the guide says now.

**Rejected:** the behavior of the source. R107 keeps the commit when a recipient fails, and a snapshot is less than that.

### EVT-5. The type of `fanOut` accepts topics and destinations (Call)

`fanOut` takes a function with the effect `Abort[ActorError]`. `Topic.publish` and `Destination.send` can also fail with
a `TopicError` or a `Throwable`. The parameter takes the wider effect, so `fanOut = topic.publish` compiles and each
present caller too. A failure keeps the commit and reports its position, as before.

**Rejected:** an enum with a topic case and a destination case. It says nothing that the function does not say.

### EVT-6. One log vocabulary (Owner)

The observer writes these templates. The holes are template arguments. The stream, the stream type and the projection are
context properties.

| Record | Level | Template |
| --- | --- | --- |
| Command executed | Information if accepted, else Debug | `Eventing command executed with outcome {outcome} ({emitted_count} events)` |
| Command failed | Warning for a conflict, else Error | `Eventing command failed with {error_kind}` |
| Publication failed | Error | `Eventing post-commit publish failed at index {failed_event_index} after committing {committed_count} events` |
| Batch with a position | Information with events, else Debug | `Eventing projection batch processed {events_processed} events at position {last_position}` |
| Batch with no position | the same | `Eventing projection batch processed {events_processed} events` |
| Batch failed | Warning | `Eventing projection batch failed with {error_kind} on consecutive failure {consecutive_failures}` |
| Stopped or cancelled | Information | `Eventing projection stopped ({stop_reason})` |
| Stopped by a failure | Error | `Eventing projection stopped after terminal failure {error_kind} ({stop_reason})` |
| Snapshot not saved (Scala only) | Warning | `Eventing snapshot save failed with {error_kind}` |

Counts are numbers and the position is text. The names are fixed in a table and are not made from the names of the cases:
`concurrency_conflict`, `duplicate_event_id`, `codec`, `invalid_stream`, `storage`; `accepted`, `no_op`, `rejected`;
`graceful_stop`, `cancelled`, `failed:<kind>`; `transient_conflict`, `duplicate`, `permanent`.

`EventLog.failure` adds the properties of the source: `eventing.error_kind`, `eventing.disposition`, and by case
`eventing.stream_id`, `expected_version` (`any`, `no_stream`, `stream_exists`, `exact(n)`), `actual_version` (only if the
stream exists), `event_id`, `codec_error`, `event_type`, `expected_payload` and `actual_payload`.

**The hosted service** has its own records in the source, with `eventing.service` and the full properties of the error.
The telemetry has only the kind of an error, so it is too late to make these records from it. The worker gives each step
with its full error to one private function, and the telemetry and the hosted log both come from that:

| Hosted record | Level | Template |
| --- | --- | --- |
| Started | Information | `{Service} started projection {Projection}` |
| First catch-up failed | Error | `{Service} failed startup catch-up for projection {Projection} ({ErrorKind})` |
| Retry | Warning | `{Service} projection {Projection} batch failed with {ErrorKind} on consecutive failure {ConsecutiveFailures}` |
| Terminal failure | Error | `{Service} projection {Projection} stopped after terminal failure {ErrorKind}` |
| Stopped | Information | `{Service} stopped projection {Projection}` |
| Cancelled | Information | `{Service} cancelled projection {Projection}` |

`Telemetry` gets the data for these texts. An accepted command has one event or more, and a failed publication has an
index inside its batch:

```scala
opaque type CommittedCount = Int // one or more
enum CommandResult:
  case Accepted(events: CommittedCount)
  case NoOp, Rejected
final class PublishPosition private (val count: CommittedCount, val index: Int)
object PublishPosition:
  def of(count: CommittedCount, index: Int): Result[PublishPositionError, PublishPosition]
```

A processed batch can be empty and has an `EventCount` of zero or more. A match on `Telemetry` or `CommandResult`
changes. Version 0.1.0 is the only release.

**Rejected:** new names beside the old ones. Each record would have two names for one value.

### EVT-7. One owner reports the end (Call)

Now a projection that its scope cancels reports nothing. The report of a normal stop is in the fiber that called `stop`,
so it is lost when that fiber is interrupted. Three places can end a projection: a terminal failure, a stop and the close
of the scope.

The actor does not report its end. Its private state says what it decided:

| State | Data | Next |
| --- | --- | --- |
| Running | last position, number of events | Running, BackingOff, Failing |
| BackingOff | the above and the attempt | Running, BackingOff, Failing |
| Failing | the above and the store error | none |

`launch` also starts one reporter fiber that no scope interrupts. It waits for the end of the actor and makes the one
reason: `Failed` if the state is Failing or a defect ended the actor, `Cancelled` if the actor was cancelled, else `Graceful`. Then it sets the public
status to Stopped, tells the observer and the hosted log, runs the failure callback, answers the startup if it waits, and
completes the promise of the end, in this order. `join`, `stop` and the finalizer of the scope wait for that promise.

- **Two reports cannot occur**, because one fiber reports and it runs one time.
- **No report cannot occur**, because no caller can interrupt that fiber, and it ends when the actor ends. The start of
  the actor and of its reporter is one acquire with no interrupt point between them.
- **A failure of the first catch-up always has a receiver.** The start hook and the reporter complete one promise, and the
  first one counts: `CaughtUp`, `Failed(error)` or `LeftToHost`. When the host stops, the hook leaves. A later failure
  then goes to the host and not to a hook that nobody reads (found by the code review, J217-C2).
- **A failed hosted worker reaches the host before the stop hook returns**, because the hook waits for the promise.
- An observer or a callback that throws does not stop the steps after it, as now.

The finalizer first cancels the actor and then waits. That wait ends when the batch ends, so a handler must let itself be
interrupted. A handler that blocks its thread can hold the scope open. The present actor has the same limit, and the host
still reports its timeout (R109).

The request to stop stays a separate reference. It says what a caller wants and not what the projection did.

**Rejected:** the change of the status to Stopped as the right to report. The review interrupted the winner between that
change and its report, and nobody reported.

**Rejected:** a report from each place that ends the actor. That is how the third place was forgotten.

### EVT-8. Kyo limits for the sync and wasm-gc parts (Owner)

The pinned scenario `Pure decider step through sync mediator middleware` runs through `EventBridge.preview`. A pipeline
that has only immediate work does not suspend, and `Decision.step` has no effect at all. J2.7 ported the synchronous
mediator in the same way.

`Virtual clock on wasm-gc and wall clock on event-loop targets` is ported with the virtual and the system clock of Kyo.
`Four-target execution including wasm-gc` is excluded.

### EVT-9. Differences that stay (Call)

`PORTING.md` names them: one `PolicyError` in place of three errors, a `BuildFailed` that holds an `EventStoreError` (an
exception in a factory is a defect and stops the host), a `RunningProjection` handle in place of a message type, and no
last error and no last batch size in the status. `stop` of a projection returns after the end, and the source replies just
before it. `BatchProcessed` comes for each batch that saved its checkpoint, and the source adds the batches of one pass.
The default backoff becomes the one of the source: 100 ms, factor 2, at most 30 s. Now it is a fixed second.

The source has an adapter from a reactor to an actor. `ActorReactions.projection(reactor, destination)(message)` is that
adapter in the actor module. It changes a failed delivery into a storage error, so the checkpoint stays and the batch
runs again (R106).

### EVT-10. Where the tests are (Call)

Scenarios that need a store are in `EventingContract`, so another store can run them. Pure ones are in the tests of their
module. Each test has the pinned name. Each module has a test with `typeChecks`, as J1.29 has, that proves R650 and gives
the module its first tests. Cases that need a snapshot store or the runtime clock are in the memory binding, because the
contract asks an external store for neither. Tests use gates and the virtual clock. None waits for real time. A time of
the system clock must be between two readings around it.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| A user of 0.1.0 must change the build and some matches | The changelog has a table of old and new names |
| A new case of the test kit fails an external store | The changelog says so. The cases use only the store contract |
| New parameters change the method descriptors of `spawn` and `reactor` | They come after the present ones, and the changelog says that programs must be compiled again |
| `spawn` changes from `Actors.start` to a receive program | The cases of R107 stay as they are and must pass first |
| A save makes the reply slower | The policy is `never` by default, and the guide gives the order |
| The PR is large | The tasks have an order in which each group passes alone, and the move of files is its own commit |

## Migration Plan

Add `moon-lander-eventing-mediator` for `EventBridge`, and `moon-lander-eventing-actors` for the actors and the services.
The imports stay. A rollback is a revert of the PR, because no stored data changes.
