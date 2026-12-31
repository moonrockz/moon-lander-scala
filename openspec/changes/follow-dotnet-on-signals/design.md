# Design: Stop on a Signal as ASP.NET Core Does (J3.4)

## Context

### What was measured

A probe of 2026-12-31 ran the stock shape of an ASP.NET Core SignalR program (`builder.Build()`, `MapHub`, `app.Run()`) on Linux arm64 (Ubuntu 26.04 in WSL 2, runtimes 10.0.14 and 11.0.0). A raw WebSocket client held one hub connection, and the probe sent one signal to the process. The probe is not in the repository; the signal runs of this change repeat its main result on each run of the suite.

| Case | ASP.NET Core 10.0.14 and 11.0.0 |
| --- | --- |
| SIGINT, SIGTERM, SIGQUIT with an idle connection | `ApplicationStopping`, `OnDisconnectedAsync(null)`, `ApplicationStopped`, `Run` returns, exit code 0, in 15 to 60 ms |
| What the client reads | The socket ends with no hub Close message and no WebSocket Close frame |
| A hub method that waits with `Context.ConnectionAborted` | Cancelled, then the same stop, exit code 0 |
| A hub method that ignores the token | Abandoned: the process ends in under 60 ms with the exit code 0 |
| The fixture shape of RUN-4, with its standard input held open | Exit code 0 after 12 to 21 ms for SIGINT and SIGTERM with a connected client |
| A process that was started with SIGINT ignored | It ignores SIGINT and keeps its client, and still stops on SIGTERM |
| A second signal 500 ms later | Not measured: the process had ended |

Not measured: a stop that passes `HostOptions.ShutdownTimeout`, Ctrl+C on Windows, and macOS.

### What the source does

`run_signal` of `scripts/check-signalr.mbtx` connects the official JavaScript client with automatic reconnect (`hold.mjs`). The client writes `connected` after `invoke("add", 1, 1)`. The script sends `kill -INT` or `kill -TERM` to the hub program and expects the client to write `reconnecting`, which it does only for a close with no error. The server must end with 130 or 143 on native, and with -2 or -15 on wasm, where Moonrun ends the process by the signal itself.

### What this port does today

This change builds on #74, which gives `moon-lander-hosting` the public adapter `ProcessSignals.platform` on the JVM, Scala.js and Scala Native, the kind `SignalKind.Quit`, and the requirements R360 to R371 with the 27 scenarios of the source.

`Outcome.status` puts a recorded signal first, so a worker that stopped cleanly on SIGTERM ends with 143. `Reporting.finish` and `Enclosing.launch` read the signal again at four points so that a late signal can still change the selected code. About thirty scenarios of `host-lifecycle` and `enclosing-host-controls` name a code that a signal selected. A stop of a hub sends each client a Close message with `allowReconnect = true`.

## Goals / Non-Goals

**Goals**

- A run that a signal stopped cleanly gives the code 0, as ASP.NET Core does. This holds for a program that owns its process and for a child that reads the signal from its parent.
- A second signal still ends the process at once, with 130, 143 or 131.
- One check runs against a hosted hub program of this port and against both ASP.NET Core hubs, so the reference is a test and not a note.

**Non-Goals**

- The items of "Out of Scope" in the proposal.
- A change of what a client sees when our server stops. Our server sends a Close message that allows a reconnect, ASP.NET Core drops the socket, and the official client reconnects in both cases. Each signal run asserts the kind of its own server.

## Decisions

### SIG-1. A signal does not set the status (Owner, 2026-12-31)

The owner chose one rule for every run: a signal is a reason to stop and never a code. The owner confirmed it after the count of the scenarios that it changes was known.

```scala
final case class Outcome(
    reason: StopReason,
    faults: Vector[Fault],
    signal: Option[SignalKind],
    application: Option[ExitCode]
):
  /** Usage or configuration (2), any other fault (1), the application status, or 0. */
  def status: Int =
    if faults.exists(usageOrConfiguration) then 2
    else if faults.nonEmpty then 1
    else application.fold(0)(_.value)
```

The outcome still holds `signal` and the reason `Signal(kind)`, so stop hooks, events, a finalizer and a parent see why the run stopped. A fault of a signal stop (a timeout, a failed hook, a failed log delivery) gives 1 or 2 as for any other stop. ASP.NET Core was not measured for a stop that passes its time limit, so that row follows the existing rule of this port for faults.

Alternatives: the rule only for a run that owns its signals, which leaves the host with two status rules; and an option that selects 0 or 128 plus the signal, which doubles each of the thirty scenarios for a need that `Outcome.signal` serves.

### SIG-2. `SignalKind.status` becomes `haltStatus` (Call)

```scala
/** A signal that asks a process to stop. */
enum SignalKind(val haltStatus: Int):
  case Interrupt extends SignalKind(130)
  case Terminate extends SignalKind(143)
  case Quit extends SignalKind(131)
```

The value has one use left: the adapters of the JVM and of Scala.js end the process with it when a second signal arrives during a stop. The C file of Scala Native has its own table. With the name `status` a reader takes it for the status of an outcome.

### SIG-3. No read of the signal after the outcome is made (Call)

`Enclosing.select` and the override in `Enclosing.launch` exist only to let a signal replace the code. With SIG-1 they select nothing, so they go:

```scala
private[lander] def finish(outcome: Outcome): RunResult < Async =
  val initial = Enclosing.code(outcome.status)
  for
    reported <- attempt(initial)(report(outcome).map(_ => initial))
    finalized <- attempt(reported)(finalizeRun(reported))
    returned <- attempt(finalized)(complete(outcome, finalized).map(_ => finalized))
  yield RunResult(outcome, returned)
```

The rule "a failed callback changes only a successful status to 1" stays.

A reader of the parent can be one that hands each signal out one time. If the run kept reading after its outcome, it would take a signal that it can no longer show, and the parent would never see it. So the run gives the reader back when it makes its outcome. `RunState` already has the state for that: its reader is `Some(probe)` while the run reads and `None` after a signal was taken or the run was closed. `RunState.outcome` is the one step that makes the outcome, so it also sets the reader to `None` after its last read and before it reads the outcome. It takes the lock of the reader for that and then the lock of the decision; a signal that the last read took is accepted before the outcome is read. No caller can make an outcome and keep the reader. The watch fiber ends at its next turn, as it does today after a signal.

| Reader of a run | Means | Next |
| --- | --- | --- |
| `Some(probe)` | The run reads the probe at each check | A signal was read, the outcome was made, or the run closed: `None` |
| `None` | The run reads nothing | Final |

No new field: the three ways to end reading share the one state, so a run cannot read with a made outcome.

The scenarios that named a code selected by a signal stay as scenarios in which the signal changes nothing. They keep the protection of the callbacks under test, and they fail if the old rule comes back. Two of them keep a source name that the new rule makes loose, "A late signal changes only status" (R46) and "Preserve signal status" (R42): OpenSpec refuses to rename a scenario in a change, and the source name is the key to the source scenario. Their text says what holds now, and `PORTING.md` names both.

### RUN-1. Six signal runs (Call)

```scala
/** A signal that asks a program to stop. */
enum StopSignal(val flag: String) derives CanEqual:
  case Interrupt extends StopSignal("INT")
  case Terminate extends StopSignal("TERM")

/** The server of a signal run. */
enum SignalServer derives CanEqual:
  case Ours
  case AspNet(version: DotNet)

/** What the holding client reports. */
enum SignalCheck(name: String) extends RunCheck derives CanEqual:
  /** An invocation completed. */
  case Connected extends SignalCheck("signal-connected")
  /** The client reconnects, and a Close message arrived on its socket before. */
  case ReconnectAfterClose extends SignalCheck("signal-reconnect-after-close")
  /** The client reconnects, and no Close message arrived on its socket. */
  case ReconnectAfterLoss extends SignalCheck("signal-reconnect-after-loss")

enum Run:
  case OfPair(pair: Pair)
  case Silent(client: OurClient)
  case Signal(server: SignalServer, signal: StopSignal)

enum Asked:
  case OfPair(pair: Pair, scenarios: Vector[Scenario])
  case Silent(client: OurClient, silent: Vector[SilentCheck])
  case Signal(server: SignalServer, signal: StopSignal)
```

Names: `signal-int-ours`, `signal-term-ours`, `signal-int-aspnet10`, `signal-term-aspnet10`, `signal-int-aspnet11`, `signal-term-aspnet11`. A signal run asks for `Connected` and for the reconnect check of its server: `ReconnectAfterClose` for ours, `ReconnectAfterLoss` for ASP.NET Core. The checks follow from the server, so `Asked.Signal` holds no list. A client that reports the other kind fails the run with the existing failures `NoResult` and `NotExpected`. `--scenario` with a signal run is refused, as with a silent run.

The ASP.NET Core runs are the reference. They fail when ASP.NET Core ends with another code, or starts to send a Close message.

### RUN-2. The steps of a signal run (Call)

One fiber of the runner owns the run and both processes, which end with its scope.

| State | Holds | Step to the next |
| --- | --- | --- |
| Server starting | The server | It writes `ready`: start the client |
| Client connecting | Server, client | The client writes `pass signal-connected`: send the signal with `kill -<flag> <pid>` |
| Signalled | Server, client | The client ends within `SignalLimit` (15 seconds): read its exit code |
| Client ended | Server | The server ends within `ServerStopLimit`: its exit code must be 0 |
| Judged | Nothing | |

- A client that ends, fails or runs out of time before `signal-connected` gives a failed run, and no signal is sent.
- The standard input of the server stays open until its exit code is read. Its end also stops both hub programs and would hide a server that ignores the signal.
- A server of a signal run starts through `env --default-signal=INT,TERM`. A process that inherits an ignored SIGINT (a background job of a shell passes that on, and so does a JVM to its children) would otherwise ignore the signal on .NET and refuse to start on our side.
- When the client does not end within `SignalLimit`, the failure says whether the server still runs (`Failure.SignalIgnored`) or ended (`Failure.TimedOut(Step.ClientRun)`).
- A `kill` that cannot start or fails is `Failure.SignalNotSent`.
- The runtime line of an ASP.NET Core hub is checked as for a pair, so `signal-*-aspnet10` cannot run on .NET 11.

### RUN-3. A hub program that a host runs (Call)

`SignalHubProgram` (JVM) is what a user of this port writes. It is in the package `signalrpeers`, outside `moonrockz.lander`, so it compiles only against public names:

```scala
val hub = HubHosting.service[Unit](name, loopback, ScenarioHub.hub(memory), options, drainLimit,
  started = server => say(ReportLine.render(ReportLine.Ready(port(server), port(server)))))
val run = plan(hub).run(app, (), signals = ProcessSignals.platform)(_ => ()) { ctx =>
  stopWithInput(ctx.control.callbacks).andThen(ctx.awaitStop)
}
java.lang.System.exit(outcome.status)
```

The end of the standard input asks for a stop through the callbacks of the run control, so the program does not outlive a runner that was killed. `HubProgram` is not changed: the pairs keep their program.

### RUN-4. The ASP.NET Core fixture hub (Call)

The fixture waits for the end of its standard input and then calls `StopAsync`. It now waits for the first of two tasks: the read of the input, on a pool thread through `Task.Run`, and `ApplicationStopping`. Then it calls `StopAsync` and returns. The review measured this shape (see the table), and it measured that a read on a foreground thread keeps the process alive after `StopAsync`.

### RUN-5. The holding client (Call)

`signalr-peers/js/hold.mjs <library> <hub URL>` loads `@microsoft/signalr` 11.x in Node.js, as `client.mjs` does, and builds a connection with `withAutomaticReconnect([60000])`. It writes `pass signal-connected` after `invoke('add', 1, 1)` gave 2, as the source does. `onreconnecting` writes `pass signal-reconnect-after-close` when a Close message arrived on the socket and `pass signal-reconnect-after-loss` when none did, stops the connection and lets the process end with 0. The error of the callback does not decide it: the package reconnects with no error after a clean close of the socket with the code 1000 too (`WebSocketTransport.js` line 140), so a hub that lost its Close message would still pass. The client therefore gives the builder a subclass of the `ws` socket that the package loads, and the subclass notes a record of type 7 in a text frame. `onclose` before that writes a `fail` line for both reconnect checks and sets the exit code 1. In the package, a `stop` inside `onreconnecting` ends the reconnect with no `onclose` (`HubConnection.js` lines 763 to 771 of 11.0.0). The delay of 60 seconds keeps the client from a second connect before it ends.

### RUN-6. A host that is not Linux (Call)

A signal run that cannot run has no verdict. The result of each run of the suite is one of two cases, and only a signal run can be the second:

```scala
enum SuiteResult derives CanEqual:
  case Ran(asked: Asked, verdict: Verdict)
  case SignalNotRun(asked: Asked.Signal, reason: NotRunReason)

enum NotRunReason(val text: String) derives CanEqual:
  case NeedsLinux extends NotRunReason("the suite sends signals on Linux only")

/** Whether a not-run signal run is a failure of the task. */
enum SignalRuns derives CanEqual:
  case WhereSupported, Required
```

- The runner reads the system one time (`SignalHost.named` of `os.name`) and `Runner.result` makes `SignalNotRun` before it starts a process.
- The report writes `not run signal-term-ours: <reason>`, and the summary says `6 signal runs not run` where it would say `6 of 6 signal runs passed`.
- The exit code is 0 only when at least one run ran and none failed. So a request for signal runs alone on Windows ends with 1.
- `--require-signal-runs` (`SignalRuns.Required`) makes each `SignalNotRun` a failure. `mise-tasks/check/signalr` passes it when `uname -s` is `Linux`, which is a second reading of the system by another program: a runner that wrongly skips on Linux fails the CI job.

### CI-1. Inputs of the SignalR job (Call)

`Policy.signalrInput` gets `modules/hosting/`, because the hub program of the signal runs ends with the status of its host.

### DOC-1. Parity records (Call)

- `PORTING.md` gets a section for this change: the probe table, the evidence, the owner decision of SIG-1 with the list of the scenarios whose result differs from the source, and the differences from ASP.NET Core that stay (no SIGQUIT on the JVM, a hosted JVM program that inherits an ignored signal refuses to start, a Close message where ASP.NET Core drops the socket). It also lists the scenario names of `signalr-client` and `signalr-compatibility` that differ from the source, with the source name of each.
- `openspec/port.yaml`: `signalr-compatibility` stays `partial`. Its note says what is left: sixteen pairs with one server where the source has 24 with two, the signal leg on Linux only, and one scenario name. The note of `signalr-client` drops "no automatic reconnect" (the source has none) and says that the silent runs prove the server timeout of R141 over sockets. `host-lifecycle` and `enclosing-host-controls` stay `partial` and name SIG-1.

## Evidence

| Requirement | Tests | Where it runs |
| --- | --- | --- |
| R37, R42 status order | `ServiceContract`, and a law in `LifecycleLaws`: the status of an outcome does not depend on its signal | JVM, Scala.js, Scala Native |
| R41 exit code and escalation | `WorkerProcessTest` (real signals) | Linux: WSL locally, the JVM job of CI |
| R43, R45 to R48, R362 to R370 | `EnclosingContract`, the tests of #74 for the pinned scenarios, `ConfiguredHostTest`, the signal children of the three targets | JVM, Scala.js, Scala Native |
| R48 a consuming reader keeps a late signal | A new leaf of `EnclosingContract`: the reader gives Terminate during `complete`, and the next read of the owner still gets it | JVM, Scala.js, Scala Native |
| R159 run model and report | `CompatLaws`, `ReportTest`, `RunnerTest` with small Java programs (a server that ends with 143, one that ignores the signal, one that drops its client and does not end, a client that reports the other reconnect, a client that closes), the feature | JVM everywhere. The fixtures "send" the signal with a file, so no unit test runs `kill` or `env --default-signal`; only the six real runs do |
| R159 real signals | The six signal runs | Linux: WSL locally, the `signalr` job of CI |

Mutations to try: the signal first in `Outcome.status` again, a read of the probe after the outcome, `halt` with 0, a signal sent before `signal-connected`, a closed input before the exit code is read, `SignalNotRun` counted as passed, the reconnect checks swapped.

Names that the code has and this design did not plan: `ProcessId` (the number of a `Child`), `SignalLimits`, `Held` (what the client did before the signal), `SendFault` (why `kill` did not send), `StartReason` (the one-line text of a program that did not start), `Step.ClientConnect` and `Runner.result`. The runner also checks the package line of the holding client against version 11.

## Performance and ergonomics

- `Reporting.finish` loses three reads of the run state for each run. Nothing else is on a path that runs more than once for a process.
- A program that hosts a hub gets signals with one argument, `signals = ProcessSignals.platform`.
- The six signal runs add about 20 seconds to the suite on Linux.

## Risks / Trade-offs

- [A supervisor or script reads 143 as "stopped by a signal"] → It gets 0 now. `PORTING.md`, the guides and the commit say so, and `Outcome.signal` still names the signal.
- [A parent that reads the code of a child to learn of a signal] → It reads `RunResult.outcome.signal`. The guide of the parent says so.
- [Thirty scenarios of two capabilities now differ from the pinned source] → Each is listed in `PORTING.md` under the owner decision, and both capabilities stay `partial`.
- [The reference runs break when ASP.NET Core changes] → That is their purpose. The report names the hub and what differed.
- [`env --default-signal` needs coreutils 8.32] → Ubuntu of CI and of WSL have it. A system without it fails the run with the text of `env`.
- [This change is built on #74, which is open] → The pull request opens when #74 has merged, and the branch is rebased onto `main` then.

## Open Questions

For the owner, and not needed to finish this change:

- Does `signalr-compatibility` become `ported` with sixteen pairs and one server, or only after a second server of ours exists (the Scala Native listener)?
- Is a signal leg that runs on Linux only enough for `ported`?
