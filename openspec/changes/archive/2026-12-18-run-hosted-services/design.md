# Design

## Context

[The worker journey](proposal.md) extends the current one-command host. Today `Host.invoke` emits Started as soon as binding succeeds. Wrapping a service runner inside its command would announce readiness before startup and publish lifetime events twice. The new runner must own its own event sequence. The [requirements](specs/host-lifecycle/spec.md) apply only to this opt-in path.

## Goals / Non-Goals

**Goals.** Start a resource and its consumer in order. Give the operator a reliable readiness signal, cleanup after partial startup and a final outcome. Preserve the short APIs for applications without services.

**Non-goals.** No ambient service locator, implicit restart policy, general embedder driver or platform dependencies in the shared model.

## Decisions

### HOST-1. Validate an immutable plan

**Owner.** Scala 3 ADTs and explicit Kyo effects. **Call.** Build a plan before execution and pass the application state as a type parameter. These proposed signatures describe the boundary.

```scala
opaque type ServiceName = String
opaque type ExitCode = Int
enum Phase:
  case Starting, Start, Started, Stopping, Stop, Stopped
enum StopReason:
  case Completed, Requested
  case Signal(kind: SignalKind)
  case StartFailed(fault: Fault)
  case Failed(fault: Fault)

enum HostedCommandError:
  case Usage
  case Configuration(error: ConfigError)
  case Failed(fault: Fault)
  case StopRequested

type Hook[S] = RunContext[S] => Unit < (Async & Abort[HookError])
final case class Service[S](name: ServiceName, hooks: Map[Phase, Hook[S]])
trait Plan[S]:
  def add(service: Service[S]): Result[RegistrationError, Plan[S]]
  def run(state: S)(command: RunContext[S] => Unit < (Async & Abort[HostedCommandError]))
    : Outcome < (Async & Scope & Emit[HostEvent])
```

Use smart constructors for names and codes. Use one versioned Unicode data source matching the pin for XID membership, invisible exclusions and full case mappings across targets. Preserve original spelling and do not normalize. Use an immutable vector and a map keyed by folded name. Each insertion scales with the name length plus persistent collection updates. Six passes are linear with a fixed number of hooks per service. Cache folded keys at registration. No string parsing on the worker hot path.

### HOST-2. Track eligibility separately from readiness

**Call.** A single coordinator sequences hooks and lifetime notifications. The [state transitions](#run-lifecycle) separate successful binding from readiness. Check pending requests before visiting the first registration and between steps, even when no hook is supplied. Track eligibility by registration index. A count of successful starts is insufficient because an optional start can make a later service eligible earlier. In the worker example, if the resource opens but the consumer fails, only the resource closes. If the consumer fails in started, close both. Each run owns fresh state. Serialize late-handler registration with publication and invoke handlers outside the state transition. Recheck the stop token before admitting the command after Started handlers return.

#### Run lifecycle

```mermaid
stateDiagram-v2
  [*] --> Preflight
  Preflight --> Done: help or invalid inputs
  Preflight --> Starting: bound
  Starting --> Ready: all passes succeeded
  Ready --> Running: Started handlers returned without stop
  Ready --> Stopping: handler requested stop
  Starting --> Stopping: failure or request
  Running --> Stopping: completion, failure or request
  Stopping --> Finalizing: cleanup complete or timed out
  Finalizing --> Done: logging closed
  Done --> [*]
```

### HOST-3. Supervise work inside the run

**Call.** Use Kyo Scope, Fiber and a first-cause promise. A checked stop token exposes a cheap cancellation read and a typed stop check. Keep the token and terminal outcome local to the run. Accept worker registrations only while the run admits work. Register ownership before exposing a child. A background worker failure records a named fault and wakes the coordinator even while the command is suspended. Normal worker return does not end the run. Preserve the first cause independently from later fault aggregation, first requested application code and first observed signal. A late SIGTERM can override the exit code without rewriting an earlier failure reason.

Keep a coordinator-owned work scope inside the lifetime of the services. On stop, close admissions, interrupt and join cooperative child work, then wait for asynchronous releases before publishing Stopping. Kyo RC7 Fiber.interruptAwait alone can return before asynchronous finalizers. Use an explicit completion acknowledgement for each managed asynchronous release, including the failure path. Have the coordinator await these acknowledgements without interrupting its own scope. Never interrupt the coordinator from a hook requesting its own stop. Represent requested cancellation separately from failure, including during cleanup. Treat an unexpected nonfatal exception like a typed failure and keep raw exceptions out of public diagnostics. No detached polling fiber per service.

### HOST-4. Bind limits and finish logging once

**Call.** Reuse the parsed discovery options, single layered snapshot and checked `TimeLimit` decoder used by `check`. The example selects `server.shutdown_timeout`. Bind the configured value before opening any log file. Decode the optional selected key from the snapshot before applying defaults. A missing key preserves a builder override. The worker argument file must use the same pinned JDK runtime option as check to keep machine stderr parseable. Use one Kyo Clock budget for the entire stop phase. Expiry interrupts the active hook and suppresses further hook dispatch. Publish Stopped and report faults from a protected finalizer outside the expired operation. The logging session remains open for final reports and has its own existing bounded close. Preserve R29, R32 and R34. Use a pure outcome reducer to apply R42 independently from the stop reason.

### HOST-5. Keep signal ownership at the process boundary

**Call.** Install handlers only in the dedicated worker launcher. Reserve one owner per process, restore prior handlers on exit or partial installation failure and keep the handler path free of application callbacks and logging. A JVM shutdown hook alone cannot provide the identity and escalation required by R41. Qualify a process-local adapter on the pinned JDK using child processes before relying on it. Fail explicitly if ownership cannot be acquired. A second handled signal uses the immediate exit path only in this standalone process. The portable runner only consumes typed requests. Other target adapters remain unclaimed.

### HOST-6. Prove behavior through public observations

**Call.** Extend `hostingTck` with a supplied runner and recording services. Compare complete ordered event, hook and finalizer traces, typed reasons, faults and statuses. Use Kyo promises for synchronization and virtual time for boundary tests. Generate registration and failure positions against an independent trace model. The JVM acceptance harness waits for explicit readiness or stop-hook markers, sends signals only to its own child, bounds execution and cleans up in all outcomes. Assert stdout, stderr, final JSONL and exit status. Keep portable upstream observations separate from Scala supervision and OS evidence.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Cancellation races with registration or a late failure | Force both interleavings with gates. Check that every owned child finalizes once. |
| A blocking operation ignores cooperative cancellation | State that the stop-hook budget excludes earlier command unwinding and cannot preempt arbitrary foreign calls. Exercise escalation in a subprocess. |
| Unicode data or JVM signal access differs across runtimes | Qualify representative counterexamples and the actual launcher. Keep parity partial and record any gaps. |
| A log failure hides the original cause | Test concurrent faults, retain status precedence and use the independent diagnostics stream. |

## Migration Plan

Introduce the opt-in runner and example alongside the current commands. Keep the one-shot host and selector TCK green. Rollback removes the worker entry and new registration surface without changing existing configuration formats.

## Independent review and closure criteria

The requirements checkpoint cleared planning. The independent host_challenge adversarial review of 634611a found four issues. The revised plan incorporates the following checks as implementation gates. OpenSpec validation verifies structure only. The implementation evidence below records the results of all four behavior checks.

| Finding | Evidence and correction | Required proof |
| --- | --- | --- |
| P1 startup stop | Pinned hosting run_test.mbt line 350 and signals_wbtest.mbt line 114 require checks before the first step and after Started. | Tasks 2.1–2.2 must prove no premature eligibility, no command invocation, one cleanup and the expected status for each trace in R36–R37. |
| P1 asynchronous release | A gated JVM probe on Scala 3.9.0 and Kyo 1.0.0-RC7 showed a completed child with a pending release after interruptAwait. HOST-3 requires explicit release acknowledgement. | Task 3.1 must hold asynchronous cleanup behind a promise and prove no Stopping until release on JVM, JS and Native. |
| P2 fault classification | The existing CommandError only exposes Failed. HostedCommandError preserves the usage and configuration cases in pinned hosting run_wbtest.mbt line 312. | Task 4.3 must prove both error categories survive a failing cleanup hook with status 2. |
| P2 timeout defaults | Check supplies 30 seconds when the key is absent. HOST-4 preserves the builder value and validates before opening logs. | Task 4.1 must prove missing, valid and invalid overrides against a non-default builder. |

The signal adapter and platform claims require the process tests in task 4.2. Do not mark these items complete until the corresponding tests pass.

## Implementation and review evidence

The implementation uses an immutable `ServicePlan` and a per-run coordinator.
The observer is an explicit Kyo callback so the launcher can reuse the
one-shot event interpreter. `HostedCommandError` is shared by hooks and
commands. The coordinator records the service and phase for hook faults.
The command and workers use scoped `Fiber.init`. The enclosing work scope
awaits each owned scope's drain before service teardown. Both the command
and worker release gates in `ServiceContract` would fail if a join alone
allowed Stopping to run early.

| Review concern | Verified behavior |
| --- | --- |
| Startup admission and rollback | The TCK covers pending termination, readiness stop or failure, sparse eligibility and retry. Generated traces cover interruption in the three forward passes. |
| Asynchronous release | The sibling failure and requested cancellation cases gate cleanup with promises and check the complete trace after release. |
| Fault priority | JVM subprocesses exercise command usage, configuration and application status alongside failing cleanup. |
| Shutdown budget | Launcher tests cover 30 s, 5 s, 100 ms and invalid overrides. The virtual clock holds shutdown open at 99 ms and expires it at 100 ms. |
| P1 inherited ignored signals | Independent probes showed that a normal return from handler installation could still leave the signal ignored. The adapter now rejects either ignored disposition and restores prior handlers before returning failure. |
| P2 final report interruption | A signal after Stopped could lose diagnostics. The lease now spans fault reporting and log close. A gated subprocess sends TERM during reporting and checks both faults and status 143. |
| P3 escalation evidence | A second signal can halt during a file write. The escalation test checks a synchronous final-hook marker instead of reading a potentially partial file. |

The independent delivery checkpoint after corrections returned **continue**.
The [parity notes](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md#j16-host-evidence) distinguish the
independent upstream fixtures from the unchanged automated kit.

The local Strict gate passed on 2026-12-18. TestCountPlugin recorded 288
passing tests in 85 suites across 26 projects with no skips. Each JVM,
Scala.js and Scala Native hosting project ran 7 tests and each hosting
contract project ran 17. The Linux JVM acceptance project ran 20 tests,
including both worker scenarios through Cucumber-Scala. Both guide paths,
the Docusaurus production build, strict OpenSpec validation and the pinned
Mission Control port check passed. The fresh JVM comparison at ba438ac
matched all 33 pinned MoonSpec cases. No host cases were added to that kit.
