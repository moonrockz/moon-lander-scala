# Proposal

## Why

`moon-lander-scala` currently provides fixed-size `WorkerPool` (`R100`–`R103`) and fixed `AvailablePool` (`R550`–`R553`), leaving `actor-workers` `partial` in `openspec/port.yaml`. Applications that serve bursty keyed or independent workloads cannot scale worker capacity within checked bounds without risking duplicate key execution during membership changes, cannot supervise per-slot restart budgets/backoff/idle retirement, and cannot isolate independent named service pools behind a checked `ServiceDirectory`.

This change delivers **Wave J2.15** (slice 1 of 2 for `actor-workers` parity against pinned `moonrockz/moon-lander` commit `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, source capability `openspec/specs/actor-workers/spec.md`): supervised `ManagedPool`s with elastic scaling, portable unsigned 64-bit rendezvous placement, safe membership handoffs, and isolated `ServiceDirectory` routing across JVM, Scala.js, and Scala Native.

### User Journey — Scale Supervised Worker Pools and Route Named Services (J2.15)

```mermaid
journey
    title J2.15 — Scale supervised worker pools and route named services
    section Configure
      Define checked bounds, restart budget, and placement (@j215.policy): 5: Developer
      Register isolated named service pools in a directory (@j215.directory): 5: Developer
    section Scale and Route
      Place keyed work deterministically via rendezvous hashing (@j215.rendezvous): 5: Developer
      Grow elastic capacity under sustained contention (@j215.elastic): 5: Operator
      Preserve key fencing, priority, and deadlines across handoff (@j215.handoff): 5: Operator
    section Recover and Retire
      Apply slot restart budgets, backoff, and idle retirement (@j215.supervise): 5: Operator
      Shut down cleanly during startup, transfer, or retirement (@j215.stop): 5: Operator
```

Stable step keys: `@j215.policy`, `@j215.directory`, `@j215.rendezvous`, `@j215.elastic`, `@j215.handoff`, `@j215.supervise`, `@j215.stop`.

## What Changes

- **Checked elastic, supervision, and placement domain types (`moon-lander-actors`):**
  - Zero-allocation `opaque type`s: `SlotId` (`0..63`), `CallId` (`>= 1`), `RestartCount` (`>= 1`), `KeyHash` (64-bit key hash), `RendezvousScore` (unsigned 64-bit score), `MembershipRevision` (`>= 0`, saturating), `SessionGeneration` (`>= 0`, saturating), `CreditOrder` (`>= 0`, saturating), `TimerGeneration` (`>= 0`, saturating), `WorkerTime` (saturating monotonic ms), and `ServiceName` (1..128 ASCII letter-first `[A-Za-z][A-Za-z0-9_.-]*`, case-sensitive).
  - Immutable smart-constructed policies and snapshots: `ElasticPolicy` (`minimum`, `maximum`, `threshold`, `cooldown`, `idle`), `PoolSizing` (`Fixed` | `Elastic`), `Membership` (non-empty deduplicated `SlotId` set with portable SplitMix64 unsigned 64-bit `Rendezvous.score` and lowest-ID tie-breaking), `RestartPolicy` (`Permanent` | `Transient` | `Temporary`), `RestartBudget` (sliding window + non-empty backoff schedule), `WorkerSpec` (private-constructor class with `with*` builders so J2.16 additions preserve source compatibility), and `DispatchPolicy[-Q]` (`FirstAvailable` | `Keyed`).
  - Typed, private-constructor diagnostic errors: `ElasticPolicyError`, `WorkerConfigError`, `ManagedPoolError` (with `ExpiryPhase`: `Admission` | `Queued` | `Execution`), `InvalidServiceName` + `ServiceNameRule`, `ServiceError` (including `DuplicatePool` preventing distinct service names from aliasing one pool), and `ServiceCallError`.
- **Pure deterministic state machines (tested via `kyo-test-prop` laws before effect wiring):**
  - `WorkerSupervisor` (`SupervisorState`, `SupervisorEvent`, `SupervisorAction`, `step`, sliding restart-window pruning, `availableAt`, `prepare`).
  - `ManagedPoolState` pure controller state machine deriving published `Membership` from authoritative lanes, placing `Joining`/`Leaving` exclusively inside `ResizePhase`, tracking reservations by unique `ReservationId`, preserving logical-slot inactivity across session idle retirement, and enforcing single-owner key fencing and permit conservation.
- **Scoped `ManagedPool[Q, A]` and `ServiceDirectory[Q, A]` (`moon-lander-actors`):**
  - Additive capability trait **`ManagedWorkerPlatform`** (mixed into `Actors`, leaving `ActorPlatform` completely unchanged for source compatibility) exposing `managedPool(...)` with `ManagedSession[Q, A]` (`ManagedSession.of(...)` requiring explicit lifecycle callbacks plus signal-backed `ManagedSession.inMemory(...)` and `ManagedSession.fromWorkerSession(...)`), single-owner `Scope.acquireRelease` session teardown, `Clock.Deadline` single-authority timing, `PoolMetrics` / `PoolEvent` observation, and graceful shutdown settling all callers once and reaping every session.
  - `ServiceDirectory.of(...)` providing immutable, duplicate-name-free and duplicate-pool-free registration, `services`, `lookup`, `call`, and `shutdown` with unconditional admission and queue isolation between services.
- **Verification & Documentation:**
  - Black-box cross-platform TCK (`ElasticWorkerContract` and `ServiceDirectoryContract`) in `moon-lander-actors-tck` covering public `R613`–`R619` contracts and pinned fixture vectors on JVM, Scala.js, and Scala Native.
  - Pure unit, property-law (`kyo-test-prop`), compile-negative, and deterministic white-box gated-race tests (`ManagedPoolBoundaryTest`) in `moon-lander-actors`.
  - JVM `cucumber-scala` user-journey feature (`elastic_workers_and_service_pools.feature`) and synchronized Docusaurus guide (`website/docs/journeys/elastic-workers.md`) + `website/docs/journeys/roadmap.md`, `CONTEXT.md`, `PORTING.md`, and `openspec/port.yaml` updates.

### Out of Scope (Deferred to J2.16 or Later)

- **Deferred to J2.16 (`actor-workers` slice 2 of 2, which completes `actor-workers` parity to `ported`):**
  - Optional coalescing of waiting reads (`coalesce` predicate and shared recipient tracking).
  - Progressive partial replies (`ProgressivePool[Q, P, A]`, `ProgressiveSession[Q, P, A]`).
  - Opt-in idempotent retry policy (`RetryBudget`, `RetryPolicy.NoRetry | Idempotent`).
  - Optional session heartbeat probes (`HeartbeatSpec`, `ManagedSession` probe hook).
- **Out of scope for `actor-workers` in-process module:**
  - OS subprocess spawning/stdio transport (adapters supply `ManagedSession` factories; in-memory sessions prove all contracts cross-platform).
  - Changing existing `ActorPlatform`, `WorkerPool`, `AvailablePool`, `Router`, `WorkerError`, or `R100`–`R103` / `R550`–`R553` signatures or behavior (100% source- and behavior-compatible).
- `actor-workers` remains `partial` in `openspec/port.yaml` after J2.15 until J2.16 lands the remaining four extension requirements.

## Capabilities

### New Capabilities

_(None — extends existing `actor-workers` capability.)_

### Modified Capabilities

- `actor-workers`: Adds requirements `R613`–`R619` covering per-slot supervision and restart windows, elastic pool supervision, portable unsigned 64-bit rendezvous placement, safe membership changes and key fencing, managed `FirstAvailable` credits and independent growth, full managed bounded admission and deadlines across handoff, and isolated named service directories (`ServiceName` / `ServiceDirectory`).

## Tracking

- Advances Wave J2 (`actor-workers`, slice 1 of 2) tracked in GitHub issue `#37` (`moonrockz/moon-lander-scala#37`) and `openspec/port.yaml` (`actor-workers`, pinned to `moonrockz/moon-lander` commit `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`).
- Adversarial review findings `J215-1`–`J215-15` are recorded in the Mission Control ledger for `add-elastic-workers-and-service-pools` and mapped to blocking closure tasks in `tasks.md`.

## Impact

- **Affected sbt modules & targets:**
  - `moon-lander-actors` (JVM, Scala.js, Scala Native): pure domain models, state machines, `ManagedWorkerPlatform`, `ManagedPool`, `ServiceName`, `ServiceDirectory`, unit/law/compile-negative/race tests. Pure domain core remains free of I/O; zero new external dependencies (uses existing `kyo(...)` dependencies and `moon-lander-core` `TimeLimit` / `Quoted`).
  - `moon-lander-actors-tck` (JVM, Scala.js, Scala Native): black-box TCK suites (`ElasticWorkerContract`, `ServiceDirectoryContract`, guide example fixture). Zero new dependencies.
  - `acceptance` (JVM only): `cucumber-scala` user-journey feature (`elastic_workers_and_service_pools.feature`), step definitions, and guide-sync verification test.
  - `website/` (Docusaurus): new user-journey guide (`website/docs/journeys/elastic-workers.md`) and `website/docs/journeys/roadmap.md` update.
- **API compatibility:** Strictly additive. Existing `ActorPlatform`, `WorkerPool`, `AvailablePool`, `Router`, `WorkerError`, `WorkerSession`, `PoolSize`, `QueueLimits`, `AdmissionPolicy`, and `CallPriority` remain 100% source- and behavior-compatible.
