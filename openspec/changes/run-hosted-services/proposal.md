# Run hosted services and shut down gracefully

## Why

Today a configured command can log its work, but the operator cannot run it as a supervised service. A worker should be able to depend on a resource opened earlier, release it on termination and report why the process exited even if startup only partly succeeded.

## What Changes

```mermaid
journey
  title J1.6 Run a configured worker
  section Prepare
    J1.register Register two named services and a command: 5: Developer
    J1.ready Observe readiness after both services start: 5: Operator
  section Operate
    J1.work Supervise a background worker: 5: Developer
    J1.rollback Inspect a failed startup and retry: 4: Operator
  section Shut down
    J1.stop Request shutdown and drain the services: 5: Operator
    J1.outcome Inspect final logs and exit status: 5: Operator
```

- Add an opt-in service runner alongside the existing single-command API. A small JVM worker example will use one configuration snapshot, typed service state, lifecycle events and the configured logging session.
- Track completed starts, stop in reverse order, supervise child fibers and enforce a single configurable shutdown deadline. Test request and signal precedence.
- Prove portable behavior through a reusable TCK, then exercise real interrupt and termination signals in isolated Linux JVM child processes.

### Out of scope

Keep the public embedder control surface and external signal readers for J1.7, browser integration for J1.8 and wider platform qualification for J1.9. This slice does not claim OS signal support for Windows, JS or Native or JVM handling of SIGQUIT. Existing `hello` and `check` remain one-shot commands. No service container, dependency graph, retries or process supervisor.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `host-lifecycle` gains service registration, ordered hooks, startup rollback, managed background work, cancellation, shutdown limits, signal handling and outcome selection. Existing diagnostic and delivery contracts apply unchanged.

## Tracking

J1.6 in the Scala journey roadmap. Follow `moonrockz/moon-lander/openspec/specs/host-lifecycle/spec.md` and the related `time-limits` and `logging-sinks` contracts at the PORTING.md pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Preserve all existing shared cases and distinguish local tests from independent upstream evidence.

## Impact

- `hosting` and `hostingTck` (JVM, Scala.js, Scala Native) own the pure model, Kyo runner and public contract tests. Add only the Kyo dependencies needed for concurrency via `kyo("kyo-core")`. Reuse the existing Kyo test API and laws.
- `lander` and `acceptance` (JVM) own process I/O, the worker example, signal installation and Cucumber-Scala tests. Reuse `core`, `config`, `diagnostics` and `logging` with no OS dependencies in portable domain code.
- Update the Docusaurus guide, terminology and parity manifest. Keep host parity partial until remaining contracts have evidence.
