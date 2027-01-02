# Proposal

## Why

Wave J2.15 delivered supervised `ManagedPool`s, rendezvous placement, safe membership handoffs, bounded admission, single-authority `Clock.Deadline` timing, and isolated `ServiceDirectory` routing (`R613`–`R619`). Four requirements (10 scenarios) of the pinned upstream `actor-workers` specification (`moonrockz/moon-lander` `openspec/specs/actor-workers/spec.md` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, totaling **15 requirements and 43 scenarios**) remain open, and eight earlier scenario names (`R100`–`R103`, `R618`) were condensed during J2.3/J2.15, keeping `actor-workers` at `partial` in `openspec/port.yaml`:

1. **Optional coalescing of waiting reads (`R620`):** Equivalent queued reads with the same priority and logical routing ownership cannot yet share a single worker invocation while keeping each caller's independent admission permit, deadline, and cancellation.
2. **Progressive partial replies (`R621`):** Long-running worker calls cannot yet stream ordered typed partial updates `P` before the final reply `A` while atomically suppressing late updates after terminal settlement, timeout, cancellation, natural exit, or teardown.
3. **Opt-in idempotent retry policy (`R622`):** Callers cannot yet explicitly opt into bounded, backoff-scheduled retries (`RetryPolicy.Idempotent`) governed by a failure classifier and the remaining absolute request deadline while keeping `RetryPolicy.NoRetry` as the safe default and preserving worker panic non-retryability.
4. **Optional session heartbeat probe (`R623`):** Remote or long-lived idle worker sessions cannot yet opt into periodic liveness probes (`HeartbeatSpec` + `ManagedSession.withProbe`) that trigger supervised recovery after consecutive missed probes while keeping probes disabled by default and preventing probe/invocation overlap.
5. **Exact scenario-name & test-row parity (`J216-A1`):** Preserve the eight remaining upstream scenario names on `R100`–`R103` and `R618` so all 43 upstream scenario names exist verbatim across `openspec/specs/actor-workers/spec.md`, map every pinned upstream test row in `PORTING.md`, and record owner-approved Rule 4 decisions before promoting `actor-workers` to `ported`.

### User Journey (J2.16 — Coalesce reads, stream progress, retry safely, and probe sessions)

```mermaid
journey
  title J2.16 — Complete actor-workers parity
  section Coalescing
    Share one invocation for equivalent waiting reads: 5: Caller, ManagedPool
    Keep independent permits, deadlines, and cancellation: 5: Caller, ManagedPool
  section Streaming Progress
    Stream ordered typed partial updates before final reply: 5: Caller, ProgressivePool
    Drop late updates after completion, timeout, or teardown: 5: ProgressivePool, Worker
  section Idempotent Retries
    Keep NoRetry default and opt into RetryBudget with classifier: 5: Caller, ManagedPool
    Respect absolute request deadline, shutdown, and cancellation: 5: ManagedPool, Clock
  section Session Heartbeats
    Keep probes off by default and recover after missed remote probes: 5: Supervisor, ManagedPool
```

Stable journey step keys:
- `j216.coalesce` — Optional coalescing of waiting reads with independent permits, deadlines, and cancellation (`R620`).
- `j216.progress` — Ordered progressive partial replies and authoritative post-terminal suppression (`R621`).
- `j216.retry` — Default `NoRetry` and opt-in `Idempotent(RetryBudget, classifier)` bounded by attempts, deadline, panic provenance, cancellation, and immediate shutdown seal (`R622`).
- `j216.heartbeat` — Disabled-by-default heartbeat probes, owned per-`Ready` probe lifecycle, kill-before-event ordering, and supervised recovery (`R623`).
- `j216.parity` — Complete 15-requirement / 43-scenario `actor-workers` parity evidence, verified Docusaurus guide examples, and `openspec/port.yaml` promotion to `ported`.

## What Changes

- **Additive, 100% source-compatible public API (`J216-A2`):**
  - Keep existing abstract signatures of `ManagedWorkerPlatform.managedPool` (6 params), `ManagedPool.call` (4 params), and `ManagedSession.of`/`inMemory` constructors unchanged so external trait implementations and constructor/method-value consumers continue compiling without error.
  - Add additive methods: `ManagedWorkerPlatform.managedPoolWithCoalescing` (concrete default delegating or implemented on `Actors`), concrete default `ManagedWorkerPlatform.progressivePool`, `ManagedPool.callWithRetry` (concrete default via `RetryRunner`), `ServiceDirectory.callWithRetry`, and `ManagedSession.withProbe` (returning a new session with an attached optional liveness probe).
- **Coalescing waiting reads (`R620`, `J216-A3`–`J216-A5`, `J216-A13`):** Model per-caller `RecipientId` ownership across waiting, promotion, coalescing, dispatch, cancellation, expiry, and settlement, with phase-specific recipient payloads on `WorkLifecycle`, separated logical routing owner vs physical reservation slot, exhaustive shared-invocation terminal transitions, and explicit consumer interchangeability contract.
- **Progressive partial replies (`R621`, `J216-A6`, `J216-A7`):** Add `ProgressiveSession[Q, P, A]` (with `of`, `inMemory`, and `withProbe`), `ProgressivePool[Q, P, A]`, and authoritative per-attempt `PartialGate` revocation prior to settlement publication across all exits (reply, timeout, cancellation, natural exit, shutdown) without holding the pool monitor across user callbacks; clarify immediate streaming across retry attempts.
- **Opt-in idempotent retry (`R622`, `J216-A8`–`J216-A10`, `J216-A15`):** Add checked domain types `RetryCount` (`first`, `next`, `of`), `RetryError` (`NonPositiveMaxRetries`, `EmptyRetryBackoff`), `RetryBudget`, and `RetryPolicy` (`NoRetry`, `Idempotent(budget, retryable)`), immediate pool admission-seal notification, preserved `Abort.fail` vs `Abort.panic` provenance so worker defects never enter the retry classifier, and absolute backoff deadlines scheduled via `ActorClock.scheduleDeadlines`.
- **Optional session heartbeats (`R623`, `J216-A11`, `J216-A12`, `J216-A14`):** Add checked `MissedProbeLimit` (`>= 1`), `HeartbeatConfigError` (`NonPositiveMaxMissed`), `HeartbeatSpec`, `WorkerSpec.heartbeat` / `withHeartbeat` / `withoutHeartbeat`, `WorkerSupervisor.missedHeartbeats` (`ActorCount` with checked `increment`) + `HeartbeatOk` / `HeartbeatMissed`, owned per-`Ready` heartbeat lifecycle fenced before `Busy` invocation authorization, and kill-before-`UnexpectedExit` ordering.
- **Scenario parity, tests, TCK, BDD, docs, and manifest promotion (`J216-A1`, `J216-A16`):** Preserve all 8 missing upstream scenario titles in `R100`–`R103` and `R618`, add pure transition laws before effects, add cross-target TCK contracts (`CoalescingAndRetryContract`, `ProgressiveAndHeartbeatContract`) including all hostile counterexamples, add JVM Cucumber scenarios, sync Docusaurus guide examples (`elastic-workers.md`, `roadmap.md`), map every pinned test row in `PORTING.md`, and promote `actor-workers` to `ported` in `openspec/port.yaml`.

### Out of Scope

- Eventing bridges (`eventing-bridges`, `eventing-mediator`, `eventing-actors`, `eventing-hosting`).
- External OS child-process / stdio worker adapters (`pkgs/plugins/process`).
- MoonBit-only `wasm-gc` runtime target.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `actor-workers`: Preserve the 8 remaining upstream scenario titles on `R100`–`R103` and `R618` and add `R620`–`R623`, completing full 15-requirement / 43-scenario parity with `moonrockz/moon-lander` `openspec/specs/actor-workers/spec.md` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.

## Tracking

- Tracked under Wave J2 in GitHub issue `#37` (`PORTING.md` / `openspec/port.yaml` `actor-workers`, pinned to `moonrockz/moon-lander@1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`).

## Impact

- **Affected sbt modules & targets:**
  - `moon-lander-actors` (JVM, Scala.js, Scala Native): pure domain/policy/state files (`ManagedWorkerPolicy.scala`, `WorkerSupervisor.scala`, `ManagedPoolState.scala`, `Scheduling.scala`) remain free of I/O; runtime additions in `ManagedSession.scala`, `ProgressivePool.scala`, `ManagedPool.scala`, `ServiceDirectory.scala`, and `Actors.scala`. No new dependencies (existing `kyo(...)` dependencies unchanged).
  - `moon-lander-actors-tck` (JVM, Scala.js, Scala Native): public black-box TCK suites, source-compatibility consumer fixtures, and compile-checked guide examples.
  - `acceptance` (JVM): Cucumber-Scala Gherkin user-journey scenarios and guide sync verification.
  - `website/`: Docusaurus guide updates (`elastic-workers.md`, `roadmap.md`) and Scaladoc verification.
- **Owner-approved Rule 4 decisions (recorded before implementation):**
  1. **Checked `RetryCount` on `RetryBudget.delayFor` (`J216-A1`, `J216-A15`):** `RetryBudget.delayFor(attempt: RetryCount)` accepts checked positive 1-based `RetryCount` (`RetryCount.first = 1`, `next` saturating; matching `RestartBudget.backoffFor(failureCount: RestartCount)`), rejecting `<= 0` at `RetryCount.of(Int)` instead of clamping negative/zero raw `Int` indices as in upstream `delay_for(-1)` / `delay_for(0)`.
  2. **Checked `MissedProbeLimit` and `ActorCount` (`J216-A1`, `J216-A15`):** `HeartbeatSpec.of(interval: TimeLimit, maxMissed: MissedProbeLimit)` parses `MissedProbeLimit` at the boundary (`MissedProbeLimit.of(Int): Result[HeartbeatConfigError, MissedProbeLimit]`), and `WorkerSupervisor.missedHeartbeats` returns checked non-negative `ActorCount` with checked `ActorCount.increment`.
  3. **Additive source-compatible trait extensions (`J216-A2`):** Existing abstract `ManagedWorkerPlatform.managedPool`, `ManagedPool.call`, and `ManagedSession.of`/`inMemory` signatures remain unchanged; coalescing, progressive pools, retries, and session probes are added via additive methods (`managedPoolWithCoalescing`, `progressivePool`, `callWithRetry`, `ManagedSession.withProbe`).
  4. **Kyo fiber interruption semantics (`J216-A8`):** Interrupting a caller fiber during retry backoff or an active call cancels waiting work / detaches active work and propagates Kyo's native `Panic(Interrupted)` to the interrupted fiber, while internal/explicit cancellation signals settle waiting recipients with typed `ManagedPoolError.Cancelled`.
