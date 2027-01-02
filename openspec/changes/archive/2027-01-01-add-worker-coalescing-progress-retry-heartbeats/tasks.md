# Tasks

## 1. Vertical tracer, checked domain types, and pure state laws

Tracking: GitHub issue `#37` (Wave J2.16 — complete `actor-workers` parity, findings `J216-A1`–`J216-A17`).

- [x] 1.1 Write the failing vertical tracer tests in `modules/actors-tck` (`CoalescingAndRetryContract`, `ProgressiveAndHeartbeatContract`, consumer source-compatibility fixture verifying unchanged external `ManagedWorkerPlatform` / `ManagedPool` / `ManagedSession` implementations for `J216-A2`, and compile-negative boundary checks for `J216-A15`) and `modules/acceptance` (`elastic_workers_and_service_pools.feature` scenarios for `@j216.coalesce`, `@j216.progress`, `@j216.retry`, `@j216.heartbeat`) and confirm compilation fails before implementation.
- [x] 1.2 Implement checked pure domain types and pure state machines in `modules/actors` with zero I/O, private diagnostic constructors, and checked successor operations (`ActorCount.increment` in `Scheduling.scala`, `RetryCount` with `first`/`next`/`of`, `RetryError`, `RetryBudget`, `RetryPolicy`, `RetryProgress`, `MissedProbeLimit`, `HeartbeatConfigError`, `HeartbeatSpec`, `WorkerSpec.heartbeat` / `withHeartbeat` / `withoutHeartbeat`, `WorkerSupervisor.missedHeartbeats` + `HeartbeatOk` / `HeartbeatMissed`, `CoalescedWorkState` phase-indexed recipient model, `PartialGate`, and `HeartbeatPhase`); verify with `RetryAndHeartbeatLaws` (`kyo-test-prop`) and `WorkerSupervisorTest` across JVM, Scala.js, and Scala Native (`sbt "actorsJVM/testFull; actorsJS/testFull; actorsNative/testFull"`) covering `J216-A3`, `J216-A14`, `J216-A15`.

## 2. Coalescing waiting reads (`R620`) and opt-in idempotent retry (`R622`)

Tracking: GitHub issue `#37` (Wave J2.16).

- [x] 2.1 Refactor `ManagedPoolImpl` to stable per-caller `RecipientId` + phase-indexed `WorkPhase` with derived pending permits, separated logical routing owner vs physical reservation slot, exhaustive shared-invocation terminal transitions (both `cancel-then-expire` and `expire-then-cancel`, surviving recipient, simultaneous deadline vs reply/failure), immediate `admissionSealed` notification, preserved `Abort.fail` vs `Abort.panic` provenance across driver/init/invoke, and additive `ManagedWorkerPlatform.managedPoolWithCoalescing`, `ManagedPool.callWithRetry`, and `ServiceDirectory.callWithRetry` using absolute backoff deadlines via `ActorClock.scheduleDeadlines`; verify with `ManagedPoolBoundaryTest` (gated races closing `J216-A3`, `J216-A4`, `J216-A5`, `J216-A8`, `J216-A9`, `J216-A10`, `J216-A13`) and `CoalescingAndRetryContract` (including hostile cases for `J216-A16`: exact `maxRetries + 1` exhaustion, schedule clamping, surviving shared recipient, mixed retry policies on one shared invocation, distinct auth/freshness contexts, and `WaitUntil`/FIFO re-admission) across JVM, Scala.js, and Scala Native.
- [x] 2.2 Wire JVM Cucumber steps in `ElasticWorkerSteps` for `@j216.coalesce` and `@j216.retry` and verify `sbt "acceptance/testFull"` passes those scenarios.

## 3. Progressive partial replies (`R621`), session heartbeats (`R623`), and verified docs

Tracking: GitHub issue `#37` (Wave J2.16).

- [x] 3.1 Implement `ProgressiveSession[Q, P, A]` (`of`, `inMemory`, `withProbe`), `ProgressivePool[Q, P, A]`, concrete default `ManagedWorkerPlatform.progressivePool` with settlement-coupled `PartialGate.close()` outside the pool monitor and per-attempt retry isolation, plus `ManagedSession.withProbe` and `ManagedPoolImpl` owned per-`Ready` `HeartbeatPhase` supervision fenced before `Busy` invocation authorization with kill-before-`UnexpectedExit` ordering; verify with `ManagedPoolBoundaryTest` (gated emitter and heartbeat races closing `J216-A6`, `J216-A7`, `J216-A11`, `J216-A12`) and `ProgressiveAndHeartbeatContract` (including hostile cases for `J216-A14`, `J216-A16`: probe-disabled combinations, stale probe completion, `HeartbeatOk` reset, full `Temporary`/`Transient`/`Permanent`/exhausted/window-reopen recovery matrix, and live-attempt-1 + suppressed-late-attempt-1 + attempt-2 streaming sequence) across JVM, Scala.js, and Scala Native.
- [x] 3.2 Wire JVM Cucumber steps in `ElasticWorkerSteps` for `@j216.progress` and `@j216.heartbeat`, add compile-checked J2.16 examples in `ElasticWorkerGuideExamples` synced verbatim into `website/docs/journeys/elastic-workers.md` (enforced by `ElasticWorkerGuideSyncTest`), update `website/docs/journeys/roadmap.md`, and verify `sbt "acceptance/testFull"` and `mise run check:docs`.

## 4. Full 43-scenario parity, independent review, and Strict verification

Tracking: GitHub issue `#37` (Wave J2.16).

- [x] 4.1 Verify every one of the 43 pinned `actor-workers` scenario names (including the 8 preserved titles on `R100`–`R103` and `R618`) and pinned upstream test rows has executable cross-target proof on JVM, Scala.js, and Scala Native (`J216-A1`), update `PORTING.md` (complete J2.16 evidence matrix + Rule 4 decisions), promote `actor-workers` from `partial` to `ported` in `openspec/port.yaml`, and verify `mission-control-tools port check --source .dev/ref/moon-lander`, `mise run validate`, and `mise run lint` (including `lint:standards` zero new boolean flags).
- [x] 4.2 Run an independent code review against `AGENTS.md`, `CODING_STANDARDS.md`, and `.agents/factory/local.md`, close all findings (`J216-A1`–`J216-A17` and any code-review findings) in the Mission Control ledger against fresh `Strict` evidence (`mise run check` across JVM, Scala.js, Scala Native, Playwright, and Docusaurus/Scaladoc) and `mise run tck:compare` (50/50 shared cases).

## Workflow follow-up

- Sync `openspec/changes/add-worker-coalescing-progress-retry-heartbeats/specs/actor-workers/spec.md` into `openspec/specs/actor-workers/spec.md`, archive the completed change, run the pre-PR Delivery Manager checkpoint, record verdicts on issue `#37`, push `feat/j2-16-worker-coalescing-progress-retry-heartbeats`, and open an unmerged PR against `main`.
