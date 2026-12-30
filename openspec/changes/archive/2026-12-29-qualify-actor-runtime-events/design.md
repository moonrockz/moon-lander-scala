# Design

## Context

A counter watching an order worker needs the worker's identity, the reason for each loss and an optional safe value. The counter may itself be an observed actor with a bounded mailbox. Publishing to it through ordinary send would feed failures back into the same channel.

## Goals / Non-Goals

Prove the pinned event and payload rows on three Scala targets and count losses through a real subscriber. Keep the actor module independent of logging, transports and shared kit generation.

## Decisions

### EVT-1. Bind observation at creation (Call)

`events: RuntimeEvents < (Scope & Sync)` gives the caller an explicit runtime. `startWith` initializes before acquiring a worker and passes a typed context with the same runtime and a non-waiting reenqueue operation. A child started in a nested Kyo Scope via that runtime shares its channel. An independent Actors call remains silent. Failed initialization propagates its typed failure before allocation. Register Started during successful worker acquisition, before the handle escapes. The mailbox owns Open → Sealed or Closed or Cancelling → Finishing → Ended(outcome), including direct completion from Open. Seal admission as the receive loop exits, before draining child scope finalizers. Only the first finisher runs cleanup. The final promise wakes joiners after Ended publication. Removing the independent announcement flag prevents an ended, unannounced worker.

### EVT-2. Deliver without feedback (Call)

One hub owns a pure registry enum Open(Vector of subscriptions) or Closed, which cannot contain destinations. Subscribe appends or returns EventError.Closed. Scope.acquireRelease, explicit detach and failed destinations remove membership by identity. Close atomically empties and disables registration. A handle retains its own drop total. Scope closes owned reader queues, never borrowed actors.

Serialize publication on each explicit hub, releasing its mailbox monitor before taking the channel monitor and offering quietly to one destination mailbox at a time. Quiet ingress never enters another publication turn. Mark queued event entries as quiet so later discard also cannot feed back. No wait for capacity, no asynchronous publication backlog. Full increments just that subscriber's total. Closed removes it. Keep order through discard batches before Ended. The counter can use an ordinary ask as a barrier after delivery.

### EVT-3. Disclose once (Call)

`PayloadPolicy[-M]` defaults to omission. A typed Ion encoder or a Kyo Schema supplies evidence at compilation. Use an immutable Ion value ADT with vectors, checked symbol IDs, BigDecimal and Instant. Convert derived JSON structurally. Immutable sharing preserves isolation without copying every tree. Project reply envelopes to requests, and accept no policy on service creation. Only evaluate the policy for a missed message with subscribers. Require pure, short mappings and encoders. Isolate non-fatal Scala throws without logging input.

### EVT-4. Qualify through the public platform (Call)

Exercise the same queue, typed actor, parent, service and responder paths through ActorPlatformContract with Kyo promises to control mailbox occupancy and cleanup. Test compile-time exclusions and generated registry laws. A JVM application wires a counter and a logging actor. Keep shared case scores separate. Match each pinned fixture, including a rejection while shutdown is still in progress, and distinguish this from a send after join.

### EVT-5. Protect the acquisition and parent boundary (Call)

The worker-producing step uses ensureMap for synchronous Started and Scope.acquireRelease for registration in that same step. There is no intervening effect. Compare acquired handles, cleanup counts and event pairs across interrupted acquisitions.

The contextual handler receives a Kyo Scope owned for the whole loop. Run it in a scoped fiber and let its supervisor await scope release before returning any result. Cancellation signals that supervisor to exit the scope and interrupt the handler. Never interrupt the supervisor during release. Test parent stop and cancellation with a live child and require child cleanup and Ended before the parent ends. Initializers run before the child scope exists.

### EVT-6. Preserve event order at observable boundaries (Owner)

Approved 2026-12-29 under PORTING.md rule 4. Only an ungated send racing completion after close permits either Closed/Ended order. The pinned idle worker test calls close and try_send without yielding. The responder example already allows either order across a wait. On parallel runtimes, cleanup can finish before the next call. Do not delay reporting completion. Gate the handler to prove rejection before completion and join to prove rejection after it.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Nested mailbox locks | Quiet offers take only the target mailbox after releasing the source. No handler runs on publication. |
| Cost on successful sends | Skip encoding and event creation. Bypass observation serialization for the ordinary runtime. |
| Credentials | Default omit, explicit redaction and tests of captured values. |

## Migration Plan

Use a third extractor field for the optional payload. Retain queue subscription defaults. Update third-party adapters with the typed context and destination methods before adopting the new TCK. Reverting the slice restores the queue-only API.
