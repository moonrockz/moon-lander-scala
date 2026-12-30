# Proposal

## Why

A board can fetch workspaces concurrently, but callers need to know why work stopped and which rows survived. With J2.8 available we can run the pinned worker example and expose the same decisions to pure callers and live coordinators.

## What Changes

- Publish an immutable gather state machine, use it in Kyo and finish report helpers and optional fan-out defaults.
- Prove validation, policy actions, bounded dispatch, cleanup and order across targets, including the first-available pool.
- **BREAKING** for exhaustive matches and direct construction of the old control error. ControlCharacter carries the offending character and GatherStatus gains Cancelled.

## Journey — J2.9 Collect a workspace board

```mermaid
journey
    title Collect an ordered board
    section Plan
      j29.plan Check workspace identities and bound calls: 5: Developer
      j29.settle Decide when enough rows arrived: 4: Developer
    section Deliver
      j29.stop Close unfinished reads: 5: Operator
      j29.reduce Display successful rows in workspace order: 5: Reader
```

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actor-coordination` from `moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, `openspec/specs/actor-coordination`.

## Tracking

Wave J2.9, Mission Control change `qualify-actor-coordination`.

## Impact

`actors` and `actorsTck` on JVM, Scala.js and Scala Native, `acceptance` on JVM, journey guide and port ledger. The state machine stays free of I/O. No new dependencies. Worker policies, additional shared fixtures, eventing and new runtime targets stay out of scope.
