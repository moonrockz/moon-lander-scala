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

type Hook[S] = RunContext[S] => Unit < (Async & Abort[HookError])
final case class Service[S](name: ServiceName, hooks: Map[Phase, Hook[S]])
trait Plan[S]:
  def add(service: Service[S]): Result[RegistrationError, Plan[S]]
  def run(state: S)(command: RunContext[S] => Unit < (Async & Abort[CommandError]))
    : Outcome < (Async & Scope & Emit[HostEvent])
```

Use smart constructors for names and codes. Use one versioned Unicode data source matching the pin for XID membership, invisible exclusions and full case mappings across targets. Preserve original spelling and do not normalize. Use an immutable vector and a map keyed by folded name. Each insertion scales with the name length plus persistent collection updates. Six passes are linear with a fixed number of hooks per service. Cache folded keys at registration. No string parsing on the worker hot path.

### HOST-2. Track eligibility separately from readiness

**Call.** A single coordinator sequences hooks and lifetime notifications. The [state transitions](#run-lifecycle) separate successful binding from readiness. Track eligibility by registration index. A count of successful starts is insufficient because an optional start can make a later service eligible earlier. In the worker example, if the resource opens but the consumer fails, only the resource closes. If the consumer fails in started, close both. Each run owns fresh state. Serialize late-handler registration with publication and invoke handlers outside the state transition.

#### Run lifecycle

```mermaid
stateDiagram-v2
  [*] --> Preflight
  Preflight --> Done: help or invalid inputs
  Preflight --> Starting: bound
  Starting --> Running: all passes succeeded
  Starting --> Stopping: failure or request
  Running --> Stopping: completion, failure or request
  Stopping --> Finalizing: cleanup complete or timed out
  Finalizing --> Done: logging closed
  Done --> [*]
```

### HOST-3. Supervise work inside the run

**Call.** Use Kyo Scope, Fiber and a first-cause promise. A checked stop token exposes a cheap cancellation read and a typed stop check. Keep the token and terminal outcome local to the run. Accept worker registrations only while the run admits work. Register ownership before exposing a child. A background worker failure records a named fault and wakes the coordinator even while the command is suspended. Normal worker return does not end the run. Preserve the first cause independently from later fault aggregation.

Interrupt and join cooperative child work and run command finalizers before starting stop hooks. Never interrupt the coordinator from a hook requesting its own stop. Represent requested cancellation separately from failure, including during cleanup. Treat an unexpected nonfatal exception like a typed failure and keep raw exceptions out of public diagnostics. No detached polling fiber per service.

### HOST-4. Bind limits and finish logging once

**Call.** Reuse the parsed discovery options, single layered snapshot and checked `TimeLimit` decoder used by `check`. The example selects `server.shutdown_timeout`. Bind the configured value before opening any file. Use one Kyo Clock budget for the entire stop phase. Expiry interrupts the active hook and suppresses further hook dispatch. Publish Stopped and report faults from a protected finalizer outside the expired operation. The logging session remains open for final reports and has its own existing bounded close. Preserve R29, R32 and R34. Use a pure outcome reducer to apply R42 independently from the stop reason.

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
