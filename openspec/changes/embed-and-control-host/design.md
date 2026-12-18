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
  def requestStop(code: Option[ExitCode] = None): Unit < Sync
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

**Call.** Carry a first-request slot separately from the first terminal cause and the current application choice. In the enclosing path, serialize ordinary application writes and the first request with the same reducer. The latest ordinary write wins. Only the first request can write an explicit code and a first request with no code leaves the application choice intact. A second request never writes it. In pinned `pkgs/hosting/run_wbtest.mbt` lines 407–429, 3 followed by request 4 selects 4. A subsequent cleanup write of 5 selects 5 despite another request for 9. Check the same rule for Embedder. Preserve signal, usage or configuration, other failure, application choice and success precedence in that order.

Keep the existing J1.6 entry's first-write behavior (covered by `OutcomeLaws`) using an internal selection policy fixed at entry. The new enclosing entry follows the pinned chronology. Both policies share the coordinator. Document the distinction and test the two entry points side by side. Expose the optional checked code on the control's ordinary request as well as its owner request. Keep the old parameterless context method. Reject new stop-code writes after a terminal cause already ended execution, while allowing cleanup to set the application choice before the outcome is captured. Never infer a reason from a code. A late observed signal may still change final status before sealing.

### OWN-3. Sample the parent's level reader from the same run

**Call.** Make signal ownership mutually exclusive. The returning entry defaults to Quiet. An external reader bypasses all handler installation, restoration and escalation. The standalone worker keeps Installed with its existing Linux adapter and second-signal behavior. Preserve `ServicePlan.run` and its existing injectable `Signals` source as a compatibility path. No new Native global cancellation setting is needed in Kyo. Verify that external mode leaves platform ownership unchanged.

A parent publishes Terminate. Read once before service admission, between startup actions, before and after readiness, on synchronous polls, when actions return, at cleanup boundaries and around finalization and completion. Latch the first observed kind, including one-shot readers, and stop sampling after it is retained. An ordinary request or existing failure remains the reason. An external level never implies escalation. Read callbacks must be cheap, thread-safe and non-raising. Serialize competing reads so a consuming reader cannot lose its first result. Do not promise detection of a transient value between samples.

Use one supervised watcher per external run while no signal is retained. Match the pinned `pkgs/hosting/run.mbt` interval of 50 ms with Kyo Clock. It wakes a suspended command, and synchronous callbacks poll directly to handle a busy JS worker. Stop and join the watcher before sealing. Keep it independent of the work scope so a signal remains observable through the final report. No watcher in Quiet or Installed mode. Keep idle polling constant-time with no new per-poll fiber, service traversal, text decoding or outcome allocation. Kyo task interruption remains separate from host requests.

### OWN-4. Return the hosted result after protected reporting

**Call.** Extract the worker's launch boundary into a returning configured JVM adapter. Keep the process exit in `Worker.main`. Offer the same completion pipeline to ordinary portable hosted runs, including Scala.js and Scala Native, without imposing file I/O. The public adapter constructs an outcome at the point where a launch decision is made. Its process exit and the completion snapshot can differ.

```scala
enum ReportingError:
  case Failed

type Finalize = ExitCode => ExitCode < (Async & Abort[ReportingError])
type Complete = (Outcome, ExitCode) => Unit < (Async & Abort[ReportingError])

final case class RunResult(outcome: Outcome, selected: ExitCode)

trait EnclosingRunner[S]:
  def run(app: AppName, state: S, source: SignalSource,
          finalizeRun: Option[Finalize], complete: Option[Complete])(
      observe: HostEvent => Unit < Async
  )(command: RunContext[S] => Work): RunResult < Async
```

Supply registrations, bound origins and the selected timeout when constructing the runner. After Stopped on a started lifecycle, capture the immutable hosted outcome, then report faults and run finalization with the current code. Convert delivery failure only on success. A successful custom finalizer can return a new checked code, as in pinned `console/console_wbtest.mbt` line 133. Resample the signal before each selection. Pass the outcome and the then-selected code once to completion. Resample after the callback and join signal observation before returning the final code. A late signal can select 143 while the callback retains 7 and the outcome still records Embedder. A failed finalizer or callback, including a nonfatal throw, changes only zero to 1. Never re-enter the callback to report its own failure.

The configured adapter owns the session. Use the bounded close result described in OWN-5 before user completion, including after service timeout or prior close. Make fault reports and close unconditional on the returned-outcome path. Keep session and signal ownership through completion. A typed J1.6 signal-ownership refusal already produces a host outcome and gets completion. For the returning configured entry, preserve the pinned preflight outcomes in `pkgs/hosting/configuration.mbt` lines 204–228 and `run.mbt` lines 140–165 and 276–280. Help returns Requested. Usage, invalid options and configuration errors return StartFailed with the appropriate typed fault. Pass each through the same finalization and completion pipeline without starting services or opening a logging session. Keep the existing help and diagnostic output exactly once. Sample an external reader for these outcomes, retaining the preflight reason. A factory error translated into StartFailed is also a returned outcome. Only a construction or installation exception that escapes before any outcome bypasses the callback. Release any acquired resources and propagate that exception. A configuration fault inside a running command stays Failed and takes the normal cleanup path.

Protect shutdown from the instant a terminal cause is accepted, including child interruption, the work-scope drain, reverse service passes, Stopped, reports, log close and completion. Install the owner barrier before exposing the control. Run the coordinator in a scope owned independently of the cancellable wait. On waiter cancellation request normal shutdown if still active and await the coordinator acknowledgment before the enclosing scope can finish. The deadline must still interrupt an over-budget stop hook. Release signals last and expose the result through the owner even when an individual waiter was interrupted.

Kyo RC7's `Async.uninterruptible` shields the operation while its waiter remains interruptible. Complete the owner acknowledgment on every reporting path, including errors. Use gated tests to prove the handoff and closing order. The shared service deadline ends before reporting. The logging session retains its own bound.

### OWN-5. Bound log close and preserve uncertainty

**Call.** `Session.close` currently seals admission on entry. On expiry it interrupts the writer and can return before the worker's `finished` acknowledgment. Retain R32's bound. Provide the configured owner with a read-only close snapshot, separate from the two-argument portable callback. Publish it before completion, with states for no session, acknowledged close and timed-out close. A timeout does not certify physical resource closure. The JVM adapter can supply this observation by closing over it when adapting the configured callback to `Complete`. Keep delivery types out of portable hosting.

```scala
final case class SinkCounts(confirmed: Long, lost: Long, unsettled: Long)
enum LogClose:
  case NoSession
  case Acknowledged(delivery: Delivery, counts: Map[SinkName, SinkCounts])
  case TimedOut(delivery: Delivery, counts: Map[SinkName, SinkCounts])

type ConfiguredComplete =
  (Outcome, ExitCode, LogClose) => Unit < (Async & Abort[ReportingError])
```

Count selected work per sink at acceptance. In one consistent snapshot partition each sink's selected deliveries into confirmed writes, known losses and unsettled work. Never subtract fan-out writes from an event count. A blocked close can time out even with zero unsettled writes. Freeze the first close result for the adapter, including early or concurrent close. Keep the existing public delivery API compatible. Do not reissue destination close or wait for a second deadline. A sink that resumes late cannot rewrite the callback's observation. Test both a blocked write with a second record queued and an independently blocked close under Kyo virtual time. Verify a healthy second destination and repeat close as counterexamples.

### OWN-6. Exercise public observations in independent runners

**Call.** Add a parameterized `EnclosingContract` beside `ServiceContract` with injected public runner, event recorder, probe and completion recorder. Exercise all three Scala targets. Compare complete event order, reason, faults, delivery result, callback snapshot and final code. Drive races with Kyo promises. Check 49 ms and 50 ms virtual-time boundaries with the sleeper registered before advancement.

Run a JVM parent example via Cucumber-Scala. Use a bounded OS child for default signal regressions. In JS-specific tests launch a real Node `worker_threads` worker running linked Scala.js code. The parent waits for readiness, updates a shared atomic flag and waits for a typed observation encoded at the test boundary. Bound the parent's wait and terminate the child in all paths. A same-thread timer cannot set the flag while the worker is busy. Add a separate timer callback to exercise foreign polling. Keep JavaScript interop out of shared sources.

Compare public traces with the pinned `enclosing_test.mbt`, `foreign_probe.js_wbtest.mbt` and `console/console_wbtest.mbt` fixtures. Preserve the 33 shared cases and record independent comparisons separately. Claims remain partial where a platform or adapter lacks evidence.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| A retained handle keeps a large application alive | Hold only per-run decisions and sever probe and wakeup references on sealing. |
| A parent probe re-enters the host or blocks | Document the reader contract and test concurrent consuming reads without invoking callbacks under the state lock. |
| A cancelled wait abandons shutdown | Gate release, B.stop, drain and callback separately. Verify both ordinary and expired paths through lease release. |
| A timed-out JS test leaves a busy worker | Bound the parent process and require termination even on failure. |

## Migration Plan

Build the portable runner alongside the current API, route the configured worker through the proven reporting boundary and keep existing argument files and defaults. Update exhaustive `StopReason` matches and the guide. Roll back the new entry and the worker delegation together, preserving the J1.6 lifecycle and signal regression tests.

## Implementation evidence

Local verification at `e1ec379592dc34e55c265d9a7f15e4a3f8cd0167` passed `mise run check`, including
strict OpenSpec validation and Docusaurus type checking and production build.
The table counts the sbt test suites once, excluding the separate CI and
TCK tooling runs.

| Target | Suites | Tests passed |
| --- | ---: | ---: |
| JVM | 39 | 154 |
| JS | 28 | 105 |
| Native | 27 | 103 |

- `lander/prepareParent` followed by `java @target/parent.args` printed
  Stopping Embedder, First Embedder 7, Stopping Completed, Second Completed 0
  and Parent alive. Cucumber checks these lines and the parent exit status.
- `EnclosingContract` passed 16 tests per target. Gated waiter interruption
  covered work release, ordinary and expired stop, drain and completion.
  TERM during drain produced 143 at callback and return. During completion
  the callback kept 0 and the return was 143.
- The Node timer and real shared-memory workers passed on Scala.js.
  The JVM foreign thread and all nine Linux worker process tests passed.
  The process test for a failed sink and blocked stop uses a two-second
  shutdown budget after a loaded JVM expired before reaching the hook at
  100 ms. The portable service test checks 99 and 100 ms under virtual time.
- The logging TCK froze per-sink counts for a blocked write and a blocked
  destination close. The 14 configured launcher tests included a callback
  with a timed-out snapshot, early close and escaping errors.
- `mission-control-tools port check --source ../moon-lander` passed at
  `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. `mise run tck:compare`
  matched all 33 unchanged cases on the clean implementation commit.
  [Independent comparisons and remaining gaps](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md#j17-enclosing-host-evidence)
  remain separate from that count.
