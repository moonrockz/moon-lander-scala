# Design

## Context

The [J1.7 journey](proposal.md) starts with J1.6's `ServicePlan`. Its private coordinator serializes terminal decisions and wakes suspended work. `RunContext.requestStop` records Requested. `Signals.install` pushes events and the standalone JVM worker holds its OS lease through fault reporting and session close. `runFinalized` currently passes only faults to its closing action. It constructs the immutable outcome after that action.

The [new contract](specs/enclosing-host-controls/spec.md) needs an owner outside the command to initiate stop, read a parent-owned flag from a synchronous callback and receive a typed outcome even when the command never starts.

## Goals / Non-Goals

**Goals.** A parent closes child A with status 7, receives its result after both services close and launches child B in the same process. The parent retains its own listeners and decides how to use the result.

**Non-goals.** No global host registry, task-local lookup from foreign code, second lifecycle engine, detached cleanup or inferred causes based on numeric statuses.

## Decisions

### OWN-1. Hand out a narrow per-run capability

**Owner.** Retain Scala 3 ADTs, immutable outcomes, Kyo effects and the checked `ExitCode` range. The owner can retain a handle without retaining application state or gaining worker registration privileges.

**Call.** Add `StopReason.Embedder`, expose a control on the public run context and offer a read-only token. The following are proposed shapes. Synchronous effects do not suspend.

```scala
trait StopToken:
  def stopRequested: Boolean < Sync

trait RunControl extends StopToken:
  def token: StopToken
  def reason: Option[StopReason] < Sync
  def requestStop: Unit < Sync
  def stopFromEmbedder(code: Option[ExitCode] = None): Unit < Sync

trait SignalProbe:
  def read: Option[SignalKind] < Sync

enum SignalSource:
  case Quiet
  case Installed(owner: Signals)
  case External(reader: SignalProbe)
```

A startup hook hands out `ctx.control`. The example waits separately for command admission before requesting shutdown. `ctx.stopRequested`, the control and token share a single decision cell. A callback adapter captures the narrowly scoped synchronous interpreter at the integration boundary. Expose ordinary non-suspending functions to the owner, including stop and poll. Keep unsafe interpretation out of the pure reducer and the caller's application code. Do not collect a second set of flags on these adapters.

Separate the small cell and wakeup from the coordinator holding services and state. Serialize acceptance of the first reason, first request (including an absent code), first observed signal and sealed state. Wake the existing work scope outside the critical section. A completed run freezes its reads, releases its probe and ignores stale requests. No call into owner code under the decision lock. The [shutdown sequence](#shutdown-sequence) uses the existing release barrier and reverse passes.

#### Shutdown sequence

```mermaid
sequenceDiagram
    participant P as Parent
    participant H as Hosted run
    participant W as Command and workers
    participant L as Logging
    H->>P: Supply control during startup
    H->>W: Admit command
    W->>P: Ready
    P->>H: Stop from embedder with code 7
    H->>W: Cancel and await work scope
    W-->>H: Releases complete
    H->>H: Stop services and publish Stopped
    H->>L: Report faults and await close
    L-->>H: Delivery result
    H->>P: Complete with Embedder and snapshot 7
    P-->>H: Acknowledge
    H-->>P: Return selected status
```

### OWN-2. Separate the stop cause from status selection

**Call.** Keep a request slot distinct from the first cause. A request with no code consumes that slot. Preserve the Scala first application code rule for `ctx.exit` (covered by `OutcomeLaws`). In the new path an explicit code on the first accepted stop request takes precedence over an ordinary application code. If absent, fall back to the application code or zero. Store the effective choice in the existing outcome's application field. Preserve the R42 ordering of signal, usage or configuration, other fault, then application choice. No change to `requestStop` or existing one-shot callers.

The pinned `pkgs/hosting/lifetime.mbt` also has a mutable last-set application code. Port the first-request rule and keep J1.6's existing first-write behavior for multiple independent application writes. Document that difference in the parity notes. Exercise both interleavings of owner close and command return. If completion wins, a callback holding a stale control cannot change the completed status. A later observed signal may still change the selected exit before sealing.

### OWN-3. Sample the parent's level reader from the same run

**Call.** Make signal ownership mutually exclusive. The returning entry defaults to Quiet. An external reader bypasses all handler installation, restoration and escalation. The standalone worker keeps Installed with its existing Linux adapter and second-signal behavior. Preserve `ServicePlan.run` and its existing injectable `Signals` source as a compatibility path. No new Native global cancellation setting is needed in Kyo. Verify that external mode leaves platform ownership unchanged.

A parent publishes Terminate. Read once before service admission, between startup actions, before and after readiness, on synchronous polls, when actions return, at cleanup boundaries and around finalization and completion. Latch the first observed kind, including one-shot readers, and stop sampling after it is retained. An ordinary request or existing failure remains the reason. An external level never implies escalation. Read callbacks must be cheap, thread-safe and non-raising. Serialize competing reads so a consuming reader cannot lose its first result. Do not promise detection of a transient value between samples.

Use one supervised watcher per external run while no signal is retained. Match the pinned `pkgs/hosting/run.mbt` interval of 50 ms with Kyo Clock. It wakes a suspended command, and synchronous callbacks poll directly to handle a busy JS worker. Stop and join the watcher before sealing. Keep it independent of the work scope so a signal remains observable through the final report. No watcher in Quiet or Installed mode. Keep idle polling constant-time with no new per-poll fiber, service traversal, text decoding or outcome allocation. Kyo task interruption remains separate from host requests.

### OWN-4. Return the hosted result after protected reporting

**Call.** Extract the worker's launch boundary into a returning configured JVM adapter. Keep the process exit in `Worker.main`. Offer the same completion pipeline to ordinary portable hosted runs, including Scala.js and Scala Native, without imposing file I/O. The following contract sketch separates a preflight exit from a genuine hosted outcome.

```scala
enum ReportingError:
  case Failed

type Finalize = ExitCode => ExitCode < (Async & Abort[ReportingError])
type Complete = (Outcome, ExitCode) => Unit < (Async & Abort[ReportingError])

final case class RunResult(outcome: Outcome, selected: ExitCode)
enum LaunchResult:
  case Preflight(exit: Exit)
  case Hosted(result: RunResult)

trait EnclosingRunner[S]:
  def run(app: AppName, state: S, source: SignalSource,
          finalizeRun: Option[Finalize], complete: Option[Complete])(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work): RunResult < Async
```

Supply registrations, bound origins and the selected timeout when constructing the runner. After Stopped, capture the immutable hosted outcome, then report faults and run finalization with the current code. Convert delivery failure only on success. A successful custom finalizer can return a new checked code, as in pinned `console/console_wbtest.mbt` line 133. Resample the signal before each selection. Pass the outcome and the then-selected code once to completion. Resample after the callback and join signal observation before returning the final code. A late signal can select 143 while the callback retains 7 and the outcome still records Embedder. A failed finalizer or callback, including a nonfatal throw, changes only zero to 1. Never re-enter the callback to report its own failure.

The configured adapter owns the session. Close it even on timeout or prior close, then run any user completion. Make fault reports and close unconditional on the returned-outcome path. Keep session and signal ownership through completion. A typed J1.6 signal-ownership refusal already produces a host outcome and gets completion. Help, preflight rejection or exceptions before an outcome follow their original paths with resource cleanup and no synthetic outcome. A command-time configuration fault is a hosted outcome.

Protect the ordered reporting sequence from caller cancellation. Kyo RC7's `Async.uninterruptible` alone can lose the interrupted waiter's continuation. Arrange ownership in an enclosing scope with an explicit acknowledgment completed on every reporting path, including errors. Install the release barrier before exposing the cancellable wait. The owner of the scope must await that acknowledgment before releasing resources. Use gated tests to prove the handoff and closing order. The shared service deadline ends before reporting. The logging session retains its own bound.

### OWN-5. Exercise public observations in independent runners

**Call.** Add a parameterized `EnclosingContract` beside `ServiceContract` with injected public runner, event recorder, probe and completion recorder. Exercise all three Scala targets. Compare complete event order, reason, faults, delivery result, callback snapshot and final code. Drive races with Kyo promises. Check 49 ms and 50 ms virtual-time boundaries with the sleeper registered before advancement.

Run a JVM parent example via Cucumber-Scala. Use a bounded OS child for default signal regressions. In JS-specific tests launch a real Node `worker_threads` worker running linked Scala.js code. The parent waits for readiness, updates a shared atomic flag and waits for a typed observation encoded at the test boundary. Bound the parent's wait and terminate the child in all paths. A same-thread timer cannot set the flag while the worker is busy. Add a separate timer callback to exercise foreign polling. Keep JavaScript interop out of shared sources.

Compare public traces with the pinned `enclosing_test.mbt`, `foreign_probe.js_wbtest.mbt` and `console/console_wbtest.mbt` fixtures. Preserve the 33 shared cases and record independent comparisons separately. Claims remain partial where a platform or adapter lacks evidence.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| A retained handle keeps a large application alive | Hold only per-run decisions and sever probe and wakeup references on sealing. |
| A parent probe re-enters the host or blocks | Document the reader contract and test concurrent consuming reads without invoking callbacks under the state lock. |
| A cancelled wait abandons reporting | Gate both drain and callback, cancel the waiter and verify acknowledgment before releasing the owner scope. |
| A timed-out JS test leaves a busy worker | Bound the parent process and require termination even on failure. |

## Migration Plan

Build the portable runner alongside the current API, route the configured worker through the proven reporting boundary and keep existing argument files and defaults. Update exhaustive `StopReason` matches and the guide. Roll back the new entry and the worker delegation together, preserving the J1.6 lifecycle and signal regression tests.
