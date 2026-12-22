# Proposal

## Why

J2.5 lets a maintainer answer which messaging behaviors have actually passed in both languages. For example, local fan-out tests cannot establish whether two failures identify the same subscribers in both bindings.

```mermaid
journey
    title J2.5 Compare the messaging contracts
    section Run the shared kit
      j2.route Compare dispatch outcomes: 5: Maintainer
      j2.observe Observe scoped actors and work: 5: Maintainer
      j2.ship Follow a shipment across bridges: 5: Maintainer
    section Audit
      j2.compare Verify coverage and gaps: 5: Maintainer
```

## What Changes

Extend the Moon-Lander reference kit and bind its new cases through public Scala APIs. Refresh the locked export. Keep the existing 33 configuration and logging cases identifiable and publish a scoped evidence matrix.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `port-qualification` adds paired messaging observations and their evidence boundaries.
- `logging-sinks` keeps the independent overload record separate as the kit grows.

## Tracking

Use the stable keys above and R250–R253. Upstream owns the cases. This repository owns Scala bindings and qualification.

## Impact

The upstream source is moonrockz/moon-lander at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7` for openspec/specs/{mediator, mediator-async, actors, actor-coordination, actor-runtime-events, actor-scheduling, actor-workers, eventing-bridges, eventing-mediator, eventing-actors, eventing-hosting}. The kit has its own revision.

Only JVM acceptance and evidence tooling change in Scala. The mediator, actors, eventing and associated TCK modules remain cross-built for JVM, Scala.js and Scala Native. Pure domain code stays I/O-free. No new Kyo dependency, API redesign, runtime generation, performance comparison, Native Image or full parity claim is in scope.
