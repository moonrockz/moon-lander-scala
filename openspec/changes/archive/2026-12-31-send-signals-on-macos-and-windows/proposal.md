# Run the Signal Runs of the SignalR Suite on macOS and Windows (J3.5)

## Why

J3.4 runs the six signal runs of the SignalR suite on Linux only, and reports them as not run on each other system. The owner decided on 2026-12-31 that a signal leg for Linux alone is not enough.

The source sends its signals with `kill`, so its leg runs on Linux and macOS and not on Windows. macOS needs one change here: the suite starts each server with `env --default-signal`, an option of GNU `env` that macOS does not have. Windows has no signals. A console program there gets console events, and no part of the suite can send one today.

A measurement of 2026-12-31 on Windows 11 (ASP.NET Core 10.0.16 and 11.0.1, and the hub program of this port on a JVM 25) shows what the reference does there:

| Event | ASP.NET Core 10 and 11 | Hub program of this port, JVM |
| --- | --- | --- |
| Ctrl+C | Graceful stop, exit code 0, the client loses its socket | Graceful stop, exit code 0, the client gets a Close message |
| Ctrl+Break | Graceful stop, exit code 0 | No stop: the JVM keeps the event for its thread dump |
| The close of the console | Ends with `0xC000013A` in about 130 ms | Ends with `0xC000013A` in about 110 ms, and the client gets no Close message |
| Ctrl+C for a process that inherited "ignore Ctrl+C" | Ignored, the server keeps its client | Ignored, the server keeps its client |

So Ctrl+C is the one event of Windows that both sides take as SIGINT. .NET maps SIGTERM to the shutdown of the system, and Windows has no documented call that sends that event to one process. The design records an undocumented way and why this change does not use it.

This change builds on #78 (J3.4), which adds the signal runs.

## What Changes

```mermaid
journey
    title J3.5 Prove the stop on a signal on each system of CI
    section Prove
      j35.signal Run the six signal runs on macOS with the signals of Linux: 5: Developer
      j35.signal Send Ctrl+C on Windows to our hub program and to both ASP.NET Core hubs: 5: Developer
      j35.signal Read in the report why Windows runs no SIGTERM run: 4: Developer
    section Operate
      j1.stop Read in the guide what a console close does to a JVM host on Windows: 3: Operator
```

- `moon-lander-signalr-compat` (JVM and Scala.js sources, JVM runner): a signal run names the way its system sends the signal. Linux and macOS use `kill`. Windows sends Ctrl+C through a console program. A system that the suite does not know reports each run as not run, as before.
- The suite starts a server of a signal run with `perl` on Linux and macOS, which puts SIGINT and SIGTERM back to their default action and then becomes the server. This replaces `env --default-signal`.
- `signalr-peers/dotnet/ConsoleEvents`: a new fixture program for Windows. `host` runs a server in a hidden console of its own, with Ctrl+C turned on, sends Ctrl+C to that console when it is asked to, and ends with the exit code of the server. `send` asks a host for that. `check` tests the program itself.
- On Windows the three SIGTERM runs are reported as not run, with the reason. They do not fail the task.
- **BREAKING** for a caller of the runner: `--require-signal-runs` takes the system that the caller read (`linux`, `macos` or `windows`), and the runner fails each signal run when it reads another one.
- `mise-tasks/check/signalr` builds the console program, checks it on Windows, and passes its system to the runner on Linux, macOS and Windows.
- CI runs the job `SignalR peers` on Ubuntu, macOS and Windows.
- `PORTING.md`, `openspec/port.yaml`, the guides: the measurement, the runs of each system, and what a console close does to a JVM host on Windows.

### Out of Scope

- SIGQUIT and Ctrl+Break. ASP.NET Core stops for both, and the JVM keeps both for its thread dump. They come with the Scala Native listener, which gives the suite a server of ours that takes them.
- A change of what a host does with a console close. The JVM host and ASP.NET Core end the same way, and the Scala Native host follows the pinned driver (J1.21).
- A change of the adapters of `moon-lander-hosting`. The JVM adapter cannot turn Ctrl+C on for a process that inherited it as ignored. This stays a recorded difference between the targets.
- The Scala Native client transport and the Scala Native listener. They are the next changes, and with them the suite gets its second server and the remaining pairs.
- A signal leg for the clients of Microsoft as the stopped side. The source has none.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `signalr-compatibility`: R159 no longer names the systems, and R169 (signals of each system) is new.

## Tracking

Wave J3, after Slice J3.4 (#78). The source is `run_signal` of `scripts/check-signalr.mbtx` of `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, which sends `kill -INT` and `kill -TERM` and so runs on Linux and macOS. The Windows runs have no counterpart in the source. Their reference is ASP.NET Core 10 and 11, measured, and run by the suite from now on.

## Impact

- `modules/signalr-compat` (JVM and Scala.js sources, JVM runner): `SignalSystem`, `SignalHost`, `SignalWay`, `NotRun`, `SignalRuns`, `SignalPlan`, the launches of a signal run, the report and the exit code. Pure code stays free of I/O, and the module gets no new dependency. It is not published.
- `signalr-peers/dotnet/ConsoleEvents` (new, built for `net10.0` and `net11.0` like the other fixtures, never packed or published).
- `mise-tasks/check/signalr`, `.github/workflows/ci.yml`, `scripts/ci` (a test of the workflow).
- `modules/acceptance`: the compatibility feature and its steps.
- `modules/hosting` (JVM): the comment of `ProcessSignals.platform` states what a console close does. No code changes.
- CI time: the job `SignalR peers` runs three times, one of them on a macOS machine and one on a Windows machine, for each pull request that changes a SignalR input and for each push to `main`.
