# Design

## Context

The upstream acceptance journey writes an order, projects a summary and schedules
a shipment in a second store. Scala already has typed mediators, scoped actors,
a host coordinator and published eventing-scala 0.7.0 for all three targets.

## Goals / Non-Goals

Reuse the published contracts directly. Demonstrate replay and shutdown with the
memory adapter. Remote delivery, snapshots for warm actors and exactly-once
side effects remain outside this slice.

## Decisions

### EVT-1. Owner — typed composition

Bind the decider, event codec, store, ID generator and handlers at construction.
Use Scala types and Kyo effects across all three targets. Keep the path free of
runtime scanning and proxies. The originating project owns shared cases.

### EVT-2. Call — separate persistence and notification

`StreamCommand[C](streamId: StreamId, command: C, metadata: EventMetadata)` is
immutable. A pure step returns `Result[R, Decision[S,E]]`. The same step can be
bound to a Sender. For persistence, wrap DeciderRunner.execute in a typed Sender
returning `CommandOutcome[S,E,R] < (Async & Abort[EventStoreError | PostCommitFailure | MediatorError])`.
Publish each committed event in version order or one Chunk. Concurrent mode
parallelizes subscribers within a publish. Use the actual returned batch for
zero-based failure coordinates. Only confirmed acceptance permits publication.
A runner error can include a post-append decode or snapshot error. Never infer
rollback or automatically replay a command on that basis.

### EVT-3. Call — causal commands and warm state

A Reactor emits a Chunk. Dispatch in sequence with fresh metadata containing
the original correlation and the triggering event ID as causation. A shipment
actor folds history at spawn and after conflicts, then appends at NoStream or
Exact. The common path costs O(emitted events), excluding the decision and store.
A final conflict also refreshes the cache. Fail closed on failed refresh. Process
queries through the same mailbox and complete a terminal reply before stopping.
Use a typed post-commit callback for optional fan-out.

### EVT-4. Call — one projection actor for both lifetimes

Use Actors.startTimed and a coalesced wake. Drive one CatchUpRunner.catchUpOnce
per batch. Check the stop signal between drain batches. A successful handler
precedes checkpoint save. Redelivery is possible, so dispatchers must tolerate
duplicates. Use an opaque positive AttemptCount and FailureLimit, capped TimeLimit
arithmetic and a FailurePolicy enum. Retry failures on the active Kyo clock.
Observer callbacks run under Sync in order and cannot turn a commit into a failure.
Only allowlisted identifiers and classifications reach the logger.

### EVT-5. Call — let the host own startup resources

Service hooks can use Work (Scope plus existing Operation). Normal hook
implementations still typecheck. Code invoking a hook directly must provide Scope.
The coordinator owns resources across startup through teardown separately from
the command scope. Build per RunContext at Start, optionally catch up before
readiness, register a Lifetime.Stopping drain and deliver the handle. On timeout
the scope cancels remaining work. Map startup errors to the host hook fault,
and expose details to the caller via a typed callback. Terminal policy selects
isolated service stop or failing host stop. Use the same service for reactors.

### EVT-6. Call — public TCK and evidence

Ship moon-lander-eventing-tck with fresh store and checkpoint factories.
Run the same black-box contract against eventing-memory on JVM, JS and Native.
Exercise append conflicts, post-commit failures, wake coalescing, timer boundaries
and shutdown during a blocked batch with explicit signals and virtual time.
Use kyo-test-prop for policy laws and JVM Cucumber for the order journey.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Restart after dispatch before checkpoint | Document replay and require idempotent consumers. |
| Concurrent external writers | Re-decide after optimistic conflicts. Warm queries only see hydrated state. |
| Unbounded historical read at startup | Limit the example to short streams, use DeciderRunner for snapshots. |
| Slow handlers | Bound graceful teardown by the host timeout. Cancellation may interrupt a batch. |

### EVT-7. Call — close the gaps found in adversarial review

Check the run's stop token at every batch admission, including startup, since
earlier Stopping observers may block. Close the mailbox before joining. Run
initial catch-up on the scoped actor and race its readiness against a read-only
RunContext.awaitStop signal. Register drain before waiting so a stalled batch
enters the host timeout. In StopHost mode the worker reports a fault through RunContext.failWorker
before terminating. This preserves even a late fault during drain or after
an application selected 0. A detached join observer could miss that fault.
Decode recorded rows before folding warm state. On decode or refresh failure,
reply with the typed error and stop. Observe failed fan-out and retain the commit.
