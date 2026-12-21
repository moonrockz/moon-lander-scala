# Refresh a workspace board with typed workers

## Why

A workspace board needs independent reads at intervals. A slow workspace must not
force all useful results to wait forever or allow refreshes to flood the workers.
An operator needs evidence of dropped work without a slow observer blocking a refresh.

## What Changes

```mermaid
journey
    title J2.3 Refresh a workspace board
    section Prepare
      j23.observe Watch a scoped refresh actor: 4: Operator
      j23.schedule Schedule a refresh: 5: Developer
    section Collect
      j23.route Choose an independent worker: 5: Developer
      j23.gather Combine the available replies in board order: 5: Developer
      j23.stop Bound waits and release work: 4: Operator
```

Build one in-process journey with explicit local observation, typed timers, bounded
coordination and a fixed in-memory pool. Leave transport, elastic and remote worker
extensions, Ion serialization, general destinations and J2.4 eventing bridges for later.

## Capabilities

### New Capabilities

- `actor-coordination` for scatter-gather and map-reduce.
- `actor-runtime-events` for scoped lifecycle and admission observations.
- `actor-scheduling` for scoped and keyed delayed messages.
- `actor-workers` for fixed routes, priority, cancellation and session isolation.

### Modified Capabilities

None. Preserve the J2.2 actor factory and send-only interface.

## Tracking

Compare each named capability under moonrockz/moon-lander `openspec/specs/`, its
`pkgs/actors` implementation and `tests/actors-acceptance` fixtures at the PORTING.md
pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Scala owns its local bindings and TCK.

## Impact

Extend actors and actorsTck on JVM, Scala.js and Scala Native and acceptance on JVM.
Reuse the existing kyo("kyo-core") and kyo("kyo-test-api") dependencies. Keep policy
values and reduction pure and free of I/O. Add the journey guide and parity evidence.
