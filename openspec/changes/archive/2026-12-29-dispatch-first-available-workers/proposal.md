# Proposal

## Why

A slow export can hold up independent requests on its assigned slot while another worker is free. A caller needs both the next available session and a predictable bound on work waiting for one.

## What Changes

Offer a fixed first-available pool, a shared priority queue and separate positive limits for pending work and blocked producers. Support immediate rejection, suspension and timed admission. Keep the original request deadline through startup and execution.

## Journey — J2.8 Dispatch independent exports

```mermaid
journey
    title Run exports under load
    section Submit
      j28.claim Use the next available session: 5: Producer
      j28.admit Bound the backlog: 4: Producer
    section Recover
      j28.expire Respect both deadlines: 4: Producer
      j28.stop Cancel and close safely: 5: Operator
```

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actor-workers` — fixed independent dispatch and bounded admission from `moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, `openspec/specs/actor-workers`.

## Tracking

Wave J2.8, Mission Control change `dispatch-first-available-workers`.

## Impact

`actors` and `actorsTck` on JVM, Scala.js and Scala Native, `acceptance` on JVM, journey docs and port evidence. Implementers of ActorPlatform gain a method and exhaustive matches on WorkerError gain a case. Pure values stay free of I/O. No new dependencies. Elasticity, coalescing, service directories, supervision, coordination changes and shared qualification are out of scope.
