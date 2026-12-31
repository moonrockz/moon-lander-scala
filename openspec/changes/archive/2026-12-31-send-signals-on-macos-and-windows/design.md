# Design: Run the Signal Runs on macOS and Windows (J3.5)

## Context

### What was measured

A probe of 2026-12-31 ran on Windows 11 on ARM64 with the fixtures of the repository: the ASP.NET Core hub (`signalr-peers/dotnet/Hub`, runtimes 10.0.16 and 11.0.1), the hub program of this port (`signalrpeers.SignalHubProgram` on a JVM 25.0.5), and the holding client (`hold.mjs` with `@microsoft/signalr` 10.0.11 and 11.0.0 in Node.js 24.14.1). A prototype of the console program of WIN-1 started each server in a hidden console of its own and sent it one event after the client completed its invocation. The driver of the probe is not in the repository. The signal runs of this change repeat the Ctrl+C rows on each run of the suite.

| Event | ASP.NET Core 10.0.16 and 11.0.1 | Hub program of this port, JVM |
| --- | --- | --- |
| Ctrl+C | Exit code 0 after 120 to 200 ms, and the client reports a lost connection | Exit code 0 after 460 to 490 ms, and the client reports a Close message |
| Ctrl+Break | Exit code 0 after 120 to 170 ms, and the client reports a lost connection | No stop in 20 seconds |
| The close of the console | `0xC000013A` after 110 to 180 ms, and the client reports a lost connection | `0xC000013A` after 113 ms, and the client reports a lost connection |
| The end of the standard input | Exit code 0 | Exit code 0, and the client reports a Close message |
| Ctrl+C, the process inherited "ignore Ctrl+C" | No stop in 20 seconds | No stop in 20 seconds |

Each row of ASP.NET Core ran for both runtimes, and the Ctrl+C rows ran four times more. `0xC000013A` is the status that Windows gives a process that a console event ended.

Three facts about Windows shaped the prototype:

- A console event goes to each process of a console. So a server gets one only in a console that it shares with nothing but the sender.
- A process inherits "ignore Ctrl+C" from its parent. The tool that ran the probe starts its processes that way, and so does any parent that starts a process in a new process group. A server that inherited it ignores Ctrl+C.
- A process that left the console before its own handler took the event was ended with `0xC000013A` in 2 of 6 runs. So the sender waits for its handler.
- A wrapper that Node.js started has two children: its own console host and the server. And 17 live processes of the machine named a parent that had ended. So "the child of this process ID" does not name one process.

The adversarial review of this design repeated each row, and measured one more way. A probe that starts a thread in the server process on the routine `CtrlRoutine` of `kernel32` hands the process any console event, with no console and no system behind it:

| Injected event | ASP.NET Core 10.0.16 and 11.0.1 | Hub program of this port, JVM |
| --- | --- | --- |
| The shutdown of the system, which .NET takes as SIGTERM | Exit code 0, and the client reports a lost connection | Not measured |
| The close of the console | `0xC000013A`, as for a real close | Exit code 0, where a real close gives `0xC000013A` |

The second row shows the limit of this way: after a real close Windows ends the process when its handler returns, and the injected call leaves that step out. So an injected event shows what the handler of a program does, and not what becomes of the process.

Not measured: macOS. No machine with macOS was at hand, so CI gives the first macOS result. A real shutdown of the system was not measured either.

### What the source does

`run_signal` of `scripts/check-signalr.mbtx` sends `kill -INT` and `kill -TERM`. It has no branch for a system, so its leg runs where `kill` sends a signal: Linux and macOS. It has no Windows leg.

### What this port does today (#78)

`Launches.withDefaultSignals` starts each server of a signal run through `env --default-signal=INT,TERM`, and `Launches.signalSender` runs `kill`. `SignalHost` is `Linux` or `Other`, and `Other` reports each of the six runs as not run. `--require-signal-runs` fails the task for a run that did not run, and the task adds the argument on Linux.

## Goals / Non-Goals

**Goals**

- The six signal runs run on macOS as on Linux.
- On Windows the suite sends the one event that the reference and this port both take as an interrupt, to the same three servers.
- A run that a system cannot run says why, and no report counts it as passed.
- CI runs the suite on the three systems, so each claim has a test behind it.

**Non-Goals**

- The items of "Out of Scope" in the proposal.

## Decisions

### SYS-1. The signal leg runs on Linux, macOS and Windows (Owner, 2026-12-31)

The owner answered "no" to the question whether a signal leg for Linux alone is enough.

### SYS-2. Each system names the way of each signal (Call)

A system either has a way to send a signal or the run does not run, and the value that says so names the run that it is about. The runner cannot start a signal run without the way, so a run that does not run starts no process.

```scala
/** A system where the suite sends signals. `word` names it for `--require-signal-runs`, and
  * `title` in a report. */
enum SignalSystem(val word: String, val title: String) derives CanEqual:
  case Linux extends SignalSystem("linux", "Linux")
  case MacOs extends SignalSystem("macos", "macOS")
  case Windows extends SignalSystem("windows", "Windows")

/** The system that runs the suite, as far as a signal run needs to know it. */
enum SignalHost derives CanEqual:
  case Known(system: SignalSystem)
  case Other

object SignalHost:
  /** The host whose system property `os.name` has the value `name`. */
  def named(name: String): SignalHost

/** The console event of Windows that stands for a stop signal. `word` names it for the console
  * program. Ctrl+C is the one that ASP.NET Core and a JVM both take as an interrupt.
  */
enum ConsoleEvent(val word: String) derives CanEqual:
  case CtrlC extends ConsoleEvent("ctrl-c")

/** How a system sends a stop signal to the server of a signal run. */
enum SignalWay derives CanEqual:
  /** The program `kill`, to a server that started with the signal at its default action. */
  case Kill(signal: StopSignal)

  /** The console program, to a server in a console of its own. */
  case Console(event: ConsoleEvent)

/** A signal run that started no process, and why. Each case names the runs that it can be about. */
enum NotRun derives CanEqual:
  /** The suite has no way to send a signal on the system of the runner. */
  case UnknownSystem(asked: Asked.Signal)

  /** A terminate run on Windows. The suite has no way to send the event of SIGTERM there. */
  case NoTerminateOnWindows(server: SignalServer)

  /** The task read `expected`, and the runner read `found`. This is a failure. */
  case OtherSystem(asked: Asked.Signal, expected: SignalSystem, found: SignalHost)

  def asked: Asked.Signal
  def text: String

/** Whether the task told the runner its system. */
enum SignalRuns derives CanEqual:
  /** The runner trusts what it reads. A system with no way reports each run as not run. */
  case WhereSupported

  /** The task read this system, and the runner has to read the same. */
  case Required(system: SignalSystem)

object SignalPlan:
  /** The way of the run `asked` on `host`, or why it starts no process. Pure. */
  def of(host: SignalHost, rule: SignalRuns, asked: Asked.Signal): Either[NotRun, SignalPlan]

/** A signal run that its system runs, with the way of its signal. Only `SignalPlan.of` makes one. */
final case class SignalPlan private (asked: Asked.Signal, way: SignalWay)
```

`SignalHost.named` gives `Known(Linux)` for `Linux`, `Known(MacOs)` for `Mac OS X`, `Known(Windows)` for a name that starts with `Windows`, and `Other` for each other name. These are the values that a JVM reports.

`SignalPlan.of` is the one place that decides, in this order:

1. Under `Required(expected)`, a host that is not `Known(expected)` gives `OtherSystem`.
2. `Other` gives `UnknownSystem`.
3. Linux and macOS give `Kill(signal)`.
4. Windows gives `Console(CtrlC)` for an interrupt, and `NoTerminateOnWindows(server)` for a terminate run.

`NoTerminateOnWindows` holds a server and no signal, so it cannot name an interrupt run. `Required` holds a `SignalSystem`, so it cannot require a system that has no way. `Launches.ofSignal(plan, layout)` takes a `SignalPlan`, which only `SignalPlan.of` makes, so a run and a way of two different decisions cannot meet in one launch. `Runner.result` hands the plan to `Runner.run`. `SuiteResult.notRunOn` goes away: `SignalPlan.of` replaces it.

A signal run keeps its name on each system: `signal-int-ours` is the Ctrl+C run on Windows. A reader of two reports can then compare them line by line.

Alternative: leave the terminate runs out of the list on Windows. Rejected: the report would hide that Windows proves less, and the two reports would have different lines.

### SYS-3. The task tells the runner its system (Call)

`--require-signal-runs` exists so that a runner in CI which takes its system for another one fails instead of skipping the leg. With one more system that runs signals, a plain flag no longer does that: a runner that took Linux for Windows would skip three runs and pass. So the argument now takes the system that the task read: `--require-signal-runs linux`, `macos` or `windows`.

`Judge.reportOf` and `Judge.exitOf` lose their `SignalRuns` argument, because the result itself says whether it is a failure: `OtherSystem` is one, and the other two are listed as not run. Both functions match on the three cases with no default case.

The rule "exit code 0 only when at least one run ran" stays. A task that is asked on Windows for one terminate run and nothing else ends with a nonzero code.

### POSIX-1. `perl` starts a server on Linux and macOS (Call)

The server of a signal run must start with SIGINT and SIGTERM at their default action, because a .NET program that inherits an ignored SIGINT ignores it (measured in J3.4), and a JVM host of this port refuses to start. GNU `env --default-signal` does that on Linux. The `env` of macOS has no such option.

```scala
/** `launch` with SIGINT and SIGTERM at their default action, on Linux and macOS. */
def withDefaultSignals(launch: Launch): Launch =
  Launch(Program("perl"), Vector("-e", DefaultSignals, "--") ++ launch.command, launch.directory, launch.environment)

/** Sets both actions, and then becomes the program that the arguments name. */
val DefaultSignals: String =
  """$SIG{INT} = $SIG{TERM} = 'DEFAULT'; exec { $ARGV[0] } @ARGV or die "exec $ARGV[0]: $!\n";"""
```

`exec` keeps the process ID, so `kill` still reaches the server. Perl is part of macOS and of each Ubuntu image (`perl-base` is an essential package).

Both systems use the same launch. So a run in WSL proves each line of the macOS path except the system itself, which CI adds.

Alternatives: keep `env` for Linux and add `perl` for macOS only. Rejected: the macOS branch would have no local run. A shell (`sh -c 'trap - INT; exec "$@"'`) cannot do it: POSIX forbids a shell that is not interactive to reset a signal that it inherited as ignored.

### WIN-1. A console program hosts the server and sends the event (Call)

Java cannot start a process in a new console, and the runner must not join the console of a server: a Ctrl+C there would reach the runner too. So a small program stands between the two. It is a .NET fixture (`signalr-peers/dotnet/ConsoleEvents`), because the suite already needs the two .NET SDKs, and it calls the Windows API directly.

```text
ConsoleEvents host <program> <argument>...
ConsoleEvents send ctrl-c <process ID of a host>
ConsoleEvents check
```

`host`:

1. Makes two named events of the session that hold its own process ID: one that asks for Ctrl+C and one that says that Ctrl+C was sent.
2. Turns Ctrl+C on for itself (`SetConsoleCtrlHandler(NULL, FALSE)`), so that its child does not inherit "ignore Ctrl+C". This is the Windows counterpart of POSIX-1.
3. Makes a job that ends its processes when the last handle closes.
4. Starts the program as a member of that job (`PROC_THREAD_ATTRIBUTE_JOB_LIST`), in a new console whose window is hidden (`CREATE_NEW_CONSOLE` with `SW_HIDE`), with its own three standard streams. The start and the job are one call, so no step can fail between them.
5. Waits for the end of the program or for a request. For a request it joins the console of the program, whose process ID it has from the start, adds a handler that takes each event, sends Ctrl+C to the console, waits until its own handler took the event, leaves the console, and sets the second event.
6. Ends with the exit code of the program.

So the runner still reads the lines and the exit code of the server and holds its standard input, and it sees one process ID: the one of `host`. The job ends the server when the runner ends `host`.

`send` opens the two events of the host with the given process ID. With no such events it ends with 4. It sets the first, waits at most 3 seconds for the second, and ends with 0, or with 7 when the second did not come. The runner gives a sender 5 seconds, so it sees the code 7 and not its own time limit. It already turns a sender that ends with another code than 0 into `Failure.SignalNotSent`.

`host` knows its child from the start of the process, so no step looks a process up by the ID of its parent. The runner holds the handle of `host`, so Windows cannot give its process ID to another process while the run lasts.

One host takes one sender at a time. Two senders at once give the server two events, and a JVM host of this port halts for the second. The runner starts one sender for each run.

`check` is the test of the program itself, because no test of sbt can build a .NET fixture. It turns "ignore Ctrl+C" on for itself, starts `host` with a child of its own kind that waits for Ctrl+C, calls `send`, and expects the exit code that this child gives for Ctrl+C. It also expects `send` to end with 4 for a process ID that is no host. It writes one line for each check and ends with 1 when one failed. The task runs it on Windows before the suite.

On a system that is not Windows each verb ends with 2 and says so. The program builds on each system, so a compile error shows in each job.

Alternatives: the Foreign Function API of Java 25 in the runner. Rejected: the sender needs a process of its own in any case, and a hand-written `CreateProcessW` with pipes would replace `ProcessBuilder`. `CREATE_NEW_PROCESS_GROUP` and Ctrl+Break. Rejected: a new process group turns Ctrl+C off, and the JVM keeps Ctrl+Break. A sender that finds the server as "the child of the host". Rejected after the review: see the last measured fact.

### WIN-2. Three runs on Windows (Call)

Windows runs `signal-int-ours`, `signal-int-aspnet10` and `signal-int-aspnet11`. Each asks what its Linux run asks: the client reconnects after a Close message from our program and after a lost connection from ASP.NET Core, and the server ends with the exit code 0.

The three terminate runs do not run. SIGTERM of .NET is the shutdown of the system on Windows, and Windows has no documented call that sends this event to one process. The close of the console is not a counterpart: ASP.NET Core does not stop for it, it is ended with `0xC000013A`, and so is a JVM host of this port.

The injected call of the measurement could send the shutdown event. This design does not use it. It rests on a routine that Windows does not document, it starts a thread in a foreign process, which security software can stop, and it leaves out the step that follows a real event, so a run through it would show less than its name says. The owner can decide otherwise (see "Open Questions").

Ctrl+Break is out of scope until the suite has a server of ours that takes it (see the proposal).

### CI-1. The job `SignalR peers` runs on three systems (Call)

The job gets a matrix of `ubuntu-latest`, `macos-latest` and `windows-latest` with `fail-fast: false`, so a failure on one system does not cancel the result of the other two. Each entry runs `mise run check:signalr` in `bash`. The slice `signalr` stays one slice: it passes when the three entries pass. A test of `scripts/ci` reads the workflow and fails when the matrix loses one of the three.

The task reads the system with `uname -s` and passes it on: `Linux` as `linux`, `Darwin` as `macos`, and a name that starts with `MINGW` or `MSYS` (the shell of Git for Windows) as `windows`. On another system it passes nothing, as before. On Windows it runs `ConsoleEvents check` first.

The whole suite runs on each system, not only the signal runs. The pairs and the silent runs already pass on Windows on a developer machine, and macOS gets its first run of them.

Alternative: a second slice with a label. Rejected: the owner wants the three systems proven, and a slice that needs a label is not run by default.

### DOC-1. Records (Call)

`PORTING.md` gets a section J3.5 with the measurement, the runs of each system and what is not proven. The compatibility guide gets the table of the systems. The guides of the worker and of the parent, and the comment of `ProcessSignals.platform` of the JVM, say what the measurement shows: a console close gives a JVM host the kind `Terminate`, and Windows ends the process before the stop completes. `openspec/port.yaml` keeps `signalr-compatibility` at `partial`: the second server and the native client are still missing.

## State over time

This change adds no lifecycle to the Scala code. The steps of a signal run in the runner stay those of J3.4, and one fiber runs them in order.

The console program has two short lives, each in one process with no shared state:

| Program | States | Step | Owner |
| --- | --- | --- | --- |
| `host` | `Starting` (no child), `Running` (child in the job), `Sending` (child in the job, `host` in the console of the child), `Ended` (exit code) | `Starting` to `Running` when the one call that starts the child in the job returns; `Running` to `Sending` for a request; `Sending` to `Running` when its handler took the event or 3 seconds passed; `Running` to `Ended` when the child ends | The main thread. The handler only sets one event object |
| `send` | `Asked` (the request is set), `Answered` or `TimedOut` | One wait | The main thread |

A child that started and is not in the job does not exist: Windows makes it a member of the job when it makes the process. `host` is in the console of the child only between two steps of one thread, and a child that ends meanwhile is seen at the next wait.

## Evidence

| Rule | Evidence |
| --- | --- |
| `SignalPlan.of` for each system, rule and run, and `SignalHost.named` | `CompatLaws`: each combination, and each `os.name` of the three systems |
| The launches of a way | `RunnerTest`: the command of the server and of the sender for `Kill` and for `Console` |
| A run that does not run starts no process | `RunnerTest`, with a step that fails the test when it is looked at |
| The report and the exit code for the three cases of `NotRun` | `ReportTest` and the feature |
| `--require-signal-runs <system>` and its faults | `RunnerTest` (the arguments), `ReportTest`, the feature |
| `perl` gives a server the default actions | `RunnerTest` on Linux and macOS: a fixture program that a parent with ignored SIGINT and SIGTERM starts through `withDefaultSignals` ends for each of the two. It runs on Linux in the job `Linux`, and on macOS in the job `macOS`, which the label `ci:macos` selects |
| The six runs on Linux and on macOS, the three on Windows | The job `SignalR peers` on each system, each with its own `--require-signal-runs` |
| The matrix of the job | A test of `scripts/ci` that reads the workflow |
| The console program | `ConsoleEvents check` in the task on Windows, and the three runs. Mutations: `host` without step 2, `host` that sends to its own console, a handler that is not waited for, a job that does not end its processes |

## Performance and ergonomics

A signal run on Windows starts two more processes than on Linux, each a .NET program that starts in about 100 ms. The limits of a signal run do not change. The report keeps its lines, and a developer on Windows or macOS now gets signal runs from `mise run check:signalr` with no argument. The job runs three times, which costs one macOS and one Windows machine for about 15 minutes for each change of a SignalR input.

## Risks / Trade-offs

- **macOS has no local run.** The first result comes from CI. The `perl` path runs on Linux first, so a failure on macOS points at the system and not at the launch.
- **Perl is deprecated on macOS.** Apple still ships `/usr/bin/perl` and says that a later release may not. The run then fails at the start of the server and names `perl`, and does not pass by mistake. A minimal Linux image with no `perl-base` fails the same way.
- **The scenario names of R159 that name Linux.** OpenSpec does not let a changed requirement drop a scenario, so "Host that is not Linux" and "Only signal runs on a host that is not Linux" keep their names. Their texts now say which systems they mean.
- **The hidden console needs a window station.** A service with no desktop cannot make a console window. The machines of CI and a developer session have one.
- **A wrapper between the runner and the server.** A server that the wrapper fails to start reports through the exit code of `host` and a line on its standard error, which the runner already shows.
- **The pairs on macOS are new.** A failure there that has nothing to do with signals still fails the job. That is the purpose of the job.

## Open Questions

For the owner: should the suite send the shutdown event of Windows through the injected call, so that the two ASP.NET Core hubs and our program get a terminate run on Windows too? This design says no, for the reasons of WIN-2, and reports the three runs as not run. A yes adds one verb to the console program and changes `SignalPlan.of` for Windows.
