# Stop on a Signal as ASP.NET Core Does, and Prove It in the SignalR Suite (J3.4)

## Why

J3.3 left one leg of the source compatibility suite unported: the suite sends SIGINT and SIGTERM to a hub program while an official client is connected. The owner decided on 2026-12-31 that this leg follows ASP.NET Core SignalR and not the source, because the source behavior is shaped by limits of MoonBit signal handling.

A measurement of the same day (ASP.NET Core 10.0.14 and 11.0.0 on Linux) shows the difference. ASP.NET Core stops gracefully on a signal and ends with the exit code 0. This port ends with 130, 143 or 131, as the source does. So the change reaches the status rule of the host, and not only the suite. The owner chose one rule for every run, for a program that owns its process and for a child that reads a signal from its parent.

This change builds on #74, which makes the signal adapter public (`ProcessSignals.platform`) and ports the 27 scenarios of `enclosing-host-controls`.

## What Changes

```mermaid
journey
    title J3.4 Stop a hub program with a signal as ASP.NET Core does
    section Operate
      j1.stop Send SIGTERM to a hosted program and get the exit code 0 after a clean stop: 5: Operator
      j1.stop Send a second signal and end the program at once with 130, 143 or 131: 4: Operator
    section Call
      j1.complete Read the signal of a child run from its outcome and get the code of its work: 4: Developer
    section Prove
      j34.signal Send SIGINT and SIGTERM to our hub program and to both ASP.NET Core hubs with one check: 5: Developer
```

- **BREAKING** `moon-lander-hosting`: a signal no longer sets the status of an outcome. A signal stop with no fault gives 0, and a fault or an application status keeps its code. The outcome still records the signal and the reason `Signal(kind)`.
- **BREAKING** `moon-lander-hosting`: `SignalKind.status` becomes `SignalKind.haltStatus`, the status of a process that a second signal ends at once (130, 143, 131).
- **BREAKING** `moon-lander-hosting`: a run reads the signal reader of its parent only until its outcome is made. A signal that comes while the launcher reports or finalizes stays with the parent and changes no code.
- `moon-lander-signalr-compat`: six signal runs (SIGINT and SIGTERM for our hub program and for each ASP.NET Core hub), a hub program that a host runs with `ProcessSignals.platform`, and a client that holds one connection of the official JavaScript client with automatic reconnect. The ASP.NET Core fixture hub also ends when its host starts to stop. On a host that is not Linux the report lists the signal runs as not run.
- `PORTING.md`, `openspec/port.yaml`, the guides: the new status rule with each scenario whose result now differs from the source, the signal leg, the names of the source scenarios that differ here, and two notes of `signalr-client` that are out of date. Each capability keeps its status `partial`.

### Out of Scope

- SIGQUIT, which ASP.NET Core also takes as a stop. The JVM keeps it for thread dumps.
- Signal runs of the suite on Windows and macOS. The suite sends signals with `kill` on Linux.
- A change of the adapters of #74, beyond the new name of the halt status.
- A Scala Native transport or listener. They are the next changes.
- A second server of ours in the matrix. The source runs its suite against a native and a wasm server.
- An option that brings back 130 and 143 for a stop that completed. A launcher that wants them can read `Outcome.signal`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `host-lifecycle`: R37 (one scenario), R41 (exit code of a signal stop), R42 (status order).
- `enclosing-host-controls`: R43, R45 to R48 and R362 to R370, where the text or a scenario names a code that a signal selected.
- `signalr-compatibility`: adds R159 (signal stop).

## Tracking

Wave J3, after Slice J3.3 (#38). The source is the signal leg of `scripts/check-signalr.mbtx` (`run_signal`) and `openspec/specs/host-lifecycle` of `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. The reference is ASP.NET Core 10 and 11, measured, and run by the suite from now on.

## Impact

- `modules/hosting` (JVM, Scala.js, Scala Native): `Outcome.status`, `SignalKind`, `Reporting.finish`, `Enclosing.launch`, `RunState`, and the two adapters that read the halt status. No new dependency.
- `modules/hosting-tck` (JVM, Scala.js, Scala Native) and the tests of `modules/hosting` and `modules/lander`: the contracts and the pinned tests assert the new codes.
- `modules/signalr-compat` (JVM and Scala.js sources, JVM runner): the run model, the report, the runner, a hub program. Not published.
- `signalr-peers/dotnet/Hub`, `signalr-peers/js/hold.mjs`, `mise-tasks/check/signalr`, `scripts/ci` (the hosting module becomes an input of the SignalR job).
- `modules/acceptance`: `WorkerProcessTest`, `ConfiguredHostTest`, the compatibility feature.
- A program or a parent that reads the code 130, 143 or 131 to learn that a signal stopped a run gets the code of the work now, and reads the signal from the outcome.
