# Harden Logging Sink Delivery Under Overload

## Why

J1.9 qualification (`website/docs/journeys/qualification.md`, Priority 2) identified bounded multi-sink delivery under pressure as a primary parity gap: we need proven, cross-target evidence when one bounded destination fills, stalls, or fails while a sibling destination remains healthy, alongside explicit comparison against the pinned upstream `moonrockz/moon-lander` (`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`) `logging-sinks` contract. Code inspection and adversarial review also uncovered four real defects in `moonrockz.lander.logging`:

1. `Session.deliver` re-reads `failed(i)` after a successful `write`, so a concurrent `render` failure on the same sink marks an already-confirmed write as `lost` too, producing negative `SinkCounts.unsettled`.
2. `Session.drain` called during or after a timed-out `Session.close` can wait for another full `limits.deadline` because abandoned in-flight and queued ack promises are never settled.
3. `Session` and `Logger.write` lack a per-thread reentrancy guard (`Delivery.reentrant`) and failure observer (`observer: SinkFailure => Unit < Sync`), allowing recursive logging from a renderer, error formatter (`Throwable.toString`), or observer to corrupt sequence ordering or recurse.
4. When all selected destinations fail inside `render`, `Session.admit` returns early without recording `accepted`/`admitted`/`undelivered` counts for those newly failed destinations, and multi-sink overload scenarios are not yet exercised across `logging-tck` and `acceptance`.

## User Journey

```mermaid
journey
    title J1.10 — Deliver logs safely when a bounded sink overloads
    section Emit under pressure
      Flood a stalled bounded sink alongside a healthy sibling: 4: Application
      Reject newest overflow and oversized records without blocking: 5: Session
      Reject reentrant logging and notify failure observers safely: 5: Session
    section Recover or bound shutdown
      Free failed-sink byte budget so healthy siblings keep delivering: 5: Session
      Drain or close within deadline with exact per-sink counts: 5: Operator
    section Verify parity
      Run logging-tck virtual-time laws and Cucumber-Scala BDD specs: 5: Developer
      Record pinned upstream comparison and open shared-kit gaps: 4: Maintainer
```

Stable step keys: `@j1.overload`, `@j1.reentrant`, `@j1.drain`.

## What Changes

- **Harden `Session`, `Delivery`, and `Logger` (`modules/logging`):**
  - Return whether `write` succeeded directly from `attempt` in `Session.deliver` so a concurrent `render` failure can never double-account a confirmed write as `lost` or produce negative `unsettled`.
  - Add `reentrant: Long = 0` and `totalDropped: Long` to `Delivery` (keeping `Delivery.successful` unchanged so benign reentrant drops do not alter host exit codes), plus an optional Kyo-effectful `observer: SinkFailure => Unit < Sync = _ => ()` on `Session.open`.
  - Guard `Session.notifyObserver` with fiber-scoped `kyo.Local` (`Session.activeSessions`) and guard synchronous `Session.admit` (`render`) and `Logger.write` (`Throwable.toString` and lazy `Arg` binding, including decorated and `Logger.fanOut` paths) with a single-frame synchronized per-session `activeThreads` set so same-thread/same-fiber recursive log calls increment `Delivery.reentrant` without blocking concurrent producer threads or deadlocking.
  - Settle all-selected-failed `Operation.Render` events cleanly without double-counting partial render failures or breaking count conservation.
  - Track `inFlight` work and `frozen` state in `Session` so `closeSnapshot` timeout atomically sets `timedOut = true` and completes all abandoned (`inFlight`, `pending`, and `last`) drain barriers, making concurrent and subsequent `Session.drain` calls return immediately with `timedOut = true`.
- **Expand black-box TCK (`modules/logging-tck`):**
  - Extend `DeliveryContract` with cross-target (JVM, Scala.js, Scala Native) virtual-time specs covering R76–R78 (including concurrent write+render failure, multi-sink overload recovery and second-destination timeout, failed-sink byte relief, observer/renderer/error-formatter reentrancy, and concurrent/subsequent post-timeout `drain`).
  - Add `DeliveryOverloadLaws` (`kyo-test-prop`) verifying conservation of counts and strict FIFO sequence order across JVM, Scala.js, and Scala Native.
- **Add BDD user-journey coverage (`modules/acceptance`):**
  - Add `logging_overload.feature` and step bindings verifying multi-sink overload release, timeout at the second destination, failed-sink byte-budget relief for a healthy sibling, post-timeout immediate `drain`, and reentrant observer/error-formatter isolation.
- **Document upstream comparison and parity gaps:**
  - Compare Scala observations directly against the pinned `moonrockz/moon-lander` (`1b9e87dd`) `pkgs/logging-hosting-async/session` test suite, recording verified parity, intentional Scala divergences, and missing shared-kit reference cases independently in `PORTING.md`, `openspec/port.yaml`, `website/docs/journeys/observe.md`, and `website/docs/journeys/qualification.md`.

## Out of Scope

- Mixed-format configuration parsing and nested binding (Priority 1, handled separately).
- Browser bundle size reduction (Priority 3, handled separately).
- Modifying the pinned 33-case `conformance/lock.json` or `conformance/reference.json` snapshot (shared-kit additions require a separate upstream `moon-lander` kit revision).
- Non-JVM OS filesystem rolling sinks (JS/Native file adapters remain out of this slice).

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `logging-sinks` (adds `R76`, `R77`, `R78` for multi-sink overload isolation, reentrancy/observer safety, and post-timeout drain behavior).

## Impact

- **Modules & targets:**
  - `moon-lander-logging` (JVM, Scala.js, Scala Native; pure core + Kyo `Sync`/`Async`/`Clock`/`Scope` session)
  - `moon-lander-logging-tck` (JVM, Scala.js, Scala Native; `kyo-test` + `kyo-test-prop`)
  - `moon-lander-acceptance` (JVM-only; `cucumber-scala` BDD scenarios)
- **Upstream pin:** `moonrockz/moon-lander` commit `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, `openspec/specs/logging-sinks/spec.md` (`Bounded non-raising delivery`, `Sink failures are observable and isolated`, `Explicit drain and close`).
- **Dependencies:** No new external or Kyo dependencies added.
