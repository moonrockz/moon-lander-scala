---
sidebar_position: 6
---

# Embed and control a host (J1.7)

A parent can shut down its child without exiting the process. Try the JVM
[Parent example](https://github.com/moonrockz/moon-lander-scala/blob/main/modules/lander/src/main/scala/moonrockz/lander/Parent.scala)
from the repository root.

```bash
mise exec -- sbt "lander/prepareParent"
mise exec -- java @target/parent.args
```

```text
Stopping Embedder
First Embedder 7
Stopping Completed
Second Completed 0
Parent alive
```

Call `plan.enclosing().start` inside a Kyo scope. In a Start hook, hand
`ctx.control` to the owner. Wait for a separate command-ready promise if
the command must run before shutdown. In the example, the first child waits
indefinitely until the parent calls `control.stopFromEmbedder(Some(seven))`,
where `seven` is a checked `ExitCode`. Await the execution for its immutable
outcome and selected code. Use `plan.enclosing().run` for a single wait.

## Who closed the host?

Add `StopReason.Embedder` to exhaustive matches. A request from application
code yields Requested. The first terminal reason survives cleanup, and so
does the selected status when a signal comes later. Only the first stop request can
supply a code. Omission consumes that opportunity and preserves any previous
application code. The first request can supply one also after completion or
failure, and the older reason stays.

The last code wins. `ctx.exit(three)` followed by a request for four selects
four. A cleanup write of five then wins, even if a second request supplies
nine. `ServicePlan.run` has the same rule.
Usage or configuration errors take precedence, then other failures, then
the application code (zero by default). A signal is a stop reason and never
a code: a run that a signal stopped with no fault selects zero.

Hand observers only `val token: StopToken = control.token`. In a Kyo
computation use `token.stopRequested`. A foreign callback can use
`token.stopRequestedNow()` synchronously. The owner can capture
`control.callbacks` for synchronous requests. Discard these handles when
the child returns. Their observations freeze and stale calls cannot affect
another run.

## Keep the parent's listeners

The default `SignalSource.Quiet` starts no watcher. Use
`SignalSource.Installed(owner)` for an exclusive handler lease or
`SignalSource.External(reader)` to keep listeners and escalation in the
parent. Implement `SignalProbe.read` as a cheap, thread-safe, non-throwing
read of an optional Interrupt, Terminate or Quit. Don't call back into the host.
Publish a persistent level. A pulse between samples can be missed.

The external path checks at lifecycle boundaries, on synchronous polls
and every 50 ms while suspended. The first observed kind sticks for that
run, including a consuming read. A repeat never escalates. On a busy JS
thread, poll the token directly and arrange for another thread to set
an atomic flag. Run the Node worker and timer tests with
`mise exec -- sbt "hostingJS/testFull"`. This covers Node workers with
shared memory. Browser isolation is outside this example.

## Take the signals of your process

A program that owns its process passes one value, on each target:

```scala
plan
  .enclosing()
  .run(app, state, SignalSource.Installed(ProcessSignals.platform))(observe)(command)
```

The first signal asks for a graceful stop. When that stop completes with no
fault, the run selects zero, as a program of ASP.NET Core exits 0 after
SIGTERM. A second signal ends the process at once with its own code, so an
operator can leave a stop hook that hangs. The end of the run gives back the
handlers or listeners from before.

| Stop | Code of a second signal | Linux and macOS | Windows |
| --- | --- | --- | --- |
| Interrupt | 130 | SIGINT | Ctrl-C |
| Terminate | 143 | SIGTERM | The close of the console |
| Quit | 131 | SIGQUIT on Node.js, Bun and Scala Native | Ctrl-Break on Node.js, Bun and Scala Native |

The JVM keeps SIGQUIT and Ctrl-Break for its thread dump. When the program
cannot have the signals, the run starts no service and ends with
`StartFailed(SignalOwnership)`. This happens while another run has them, in
a browser, and on the JVM for an inherited ignored signal or the option
`-Xrs`.

After the close of its console, Windows ends a Scala Native program when its
own time limit is over, which is 5 seconds by default. It sends no other
signal in that time. Keep stop hooks shorter than that on Windows.

The JVM gets no such time. Windows ends a JVM program as soon as the JVM has
taken the close of the console: a measured host ended with `0xC000013A`
before its stop completed, and so did a program of ASP.NET Core. Stop a JVM
host on Windows with Ctrl-C.

A listener of Node.js runs only between two turns. A command that loops with
no turn sees no signal there, not even the second one. Put such work into a
worker and use an external reader. On the JVM and Scala Native a loop can
poll `ctx.stopRequestedNow()`, and the second signal ends it in any case.

## Hand back the result

Supply `Reporting(report, finalizeRun, complete)` to the runner. Report
receives the outcome after Stopped. Finalization can choose a checked
replacement code. Completion receives that outcome and a code snapshot
exactly once. The parent can publish its own message or keep the values in
memory. A failed stage changes zero to one. The run reads the signal reader
of its parent only until its outcome is made. A signal during reporting,
finalization or completion changes neither `result.selected` nor the
outcome, and a reader that hands each signal out one time still has it for
the parent.

Cancelling a waiter requests normal shutdown. Keep the execution inside
its owning scope. That scope waits for command and sibling releases,
reverse cleanup, reporting and signal release. The service deadline can
still cut short the stop passes. It doesn't bound your completion function,
so make sure that function can finish without the cancelled waiter.

## Log until the process ends

`moon-lander-hosting-logging` runs a host with a log session on the JVM, on
Node.js and on Scala Native. The log stays open through the stop hooks, the last
host event and the report of the fault. Then the host closes it and returns, so
the records are written before your program ends the process.

```scala
import kyo.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.*
import moonrockz.lander.logging.*

def serve(
    app: AppName,
    plan: ServicePlan[Logger],
    settings: LoggingSettings[LogDirectory]
): RunResult < Async =
  // On Node.js: NodeConsole.consoleIo and NodeFiles.fileIo().
  val log = HostLog.of(settings, NativeConsole.consoleIo, () => NativeFiles.fileIo())
  LoggedHost.run(app, log, SignalSource.Installed(ProcessSignals.platform)) { session =>
    session.logger.info("ready").andThen(
      Child(session.logger, plan, ctx => ctx.state.info("working"))
    )
  }
```

On the JVM the settings have the type `LoggingSettings[java.nio.file.Path]`, and the
last two arguments are `JvmConsole.consoleIo` and `() => JvmFiles.fileIo()`.
The next section reads the settings from a file.

- The factory can log, open a resource that lives as long as the run, and refuse
  to start with `Abort.fail(fault)`. Put work that waits into a start hook.
- Each fault goes to the log. It also goes to standard error when no console of
  the session wrote it there, so a program that logs only to files still shows
  why it stopped.
- A failed log output changes only the exit code 0, to 1. Standard error then
  names the output and the step that failed.
- A hook can call `session.close`. A hook after it, such as one that sends
  telemetry, finds each record written. The host gets the same report from its
  own close. Events after the close are rejected and counted.
- `complete` receives the outcome, the exit code and the report of the log one
  time, after the close.

`HostLog` takes `DirectFormat.JsonLines` for a program that keeps standard
error for JSON diagnostics. Then no log text goes to standard error.

## Take the log settings from a file

`ConfiguredHost` of `moon-lander-hosting-logging` reads the arguments and the
configuration first, and then opens the log that they describe. It runs on the
JVM, on Node.js and on Scala Native. `LoggingConfig` is in
`moon-lander-logging-config`.

```scala
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.{AbsolutePath, AppName}
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.*
import moonrockz.lander.logging.*

def serve(
    app: AppName,
    args: Vector[String],
    root: AbsolutePath,
    env: Map[String, String],
    line: CommandLine
): RunResult < Async =
  // On Node.js: NodeConsole.consoleIo and NodeFiles.fileIo().
  val console = NativeConsole.consoleIo
  ConfiguredHost.run(app, Invocation(args, env), DiscoveryOptions(), console, line) {
    options =>
      for
        files <- ConfigFiles.discover(root, app, options, env)
        section = files.root.section(LoggingConfig.defaultPath)
        logging <- Abort.get(LoggingConfig.bind(section, root)(Some(_)))
      yield Configured(Bound((), Map.empty), Shutdown.default, logging)
  }(HostLog.of(_, console, () => NativeFiles.fileIo())) { startup =>
    Child((), ServicePlan.empty[Unit], _ => startup.session.logger.debug("working"))
  }
```

`line` describes the options of the program. This one has an option that sets the
key `logging.level`:

```scala
val line = for
  option <- OverrideOption.parse("log-level")
  key <- KeyPath.parse("logging.level")
  line <- CommandLine.of(
    CommandSpec(options = Vector(CliOption.Single(Reader.text, Target.key(option, key))))
  )
yield line
```

With `acme.toml` in the directory `root`, the program `acme` now answers:

| Arguments | Result |
| --- | --- |
| none | The log has the levels and outputs of `acme.toml` |
| `--log-level Debug` | As before, with debug events. The option wins over the file and the variables |
| `--config other.toml` | The settings of that file, which must exist |
| `--help` | The help with `--log-level`, and exit code 0. No file is read |
| `--log-level` | `error: a value is required for '--log-level' but none was supplied` and the help on standard error, and exit code 2 |

A file that cannot be used, or a wrong key in it, ends the run with exit code 2 and
one line on standard error that names the file or the key. Such a run makes no log
file. The completion function then gets no report of a log session.

### Describe options and commands

Each option is a case of `CliOption`:

| Case | Arguments | Value |
| --- | --- | --- |
| `Flag` | `--cache`, and `--no-cache` when it has `Negation.Allowed` | `Boolean` |
| `Count` | `-vvv` | `Occurrences`, whose `value` is never below zero |
| `Single` | `--port 8080` or `--port=8080`, at most one time | what its `Reader` makes |
| `Repeated` | `--item a --item b` | a `Vector`, also with one item |

- `Target.key(option, key)` sets a configuration key. It wins over the files and the
  variables. `Target.Program(name)` gives the value only to your program.
- The reader decides the type. `Reader.text` keeps `8080` as a text, and `Reader.whole`
  makes a number. Write your own reader to check a value, and fail with a
  `PublicText` that names the rule. Never repeat the value in it.
- `Details` has the text for the help, a short name and an environment variable. An
  argument wins over that variable.
- A default goes only to your program. It never hides a value of a file.
- Write `--port=-1` for a value that starts with a hyphen.

`CommandSpec` also has `subcommands`, the options that are `shared` with them, and a
`version` for `--version`. The factory gets the result in `startup.arguments`:
`arguments.value(port)` has the type of the option, and `arguments.path` has the words
of the selected command.

`CommandLine.of` fails when two options of one command have the same name. The host
adds `--config`, `--environment`, `--profiles` and `--no-profiles`. To use one of these
names yourself, give `StandardFlags.all.without(StandardFlag.Environment)` as the
second argument. Such an option cannot set a configuration key.

`ConfigFiles` reads TOML. It also reads the files of an environment and of profiles
when the discovery options turn them on.

## Launch a configured JVM child

On the JVM `moonrockz.lander.ConfiguredHost.run` takes the directory and the
environment itself. Use it with the app, arguments, directory and discovery
options, and with `line` for options of your own. Supply a binding function that returns `Configured[A]` with
settings, their origins, a shutdown limit and JVM logging settings.
The factory receives a `Startup` with the bound value, the session and the arguments, and returns a
`Child[S]` with initial state, service plan and command, or a typed fault.
[Worker](https://github.com/moonrockz/moon-lander-scala/blob/main/modules/lander/src/main/scala/moonrockz/lander/Worker.scala)
shows the adapter in use. Only the standalone main exits.

The configured completion function receives `(outcome, code, delivery)`.
Help returns Requested. Rejected arguments or configuration return
StartFailed. These preflight paths have no session, so `delivery` is `None`, and skip the
factory. A returned factory fault or signal lease refusal also reaches
completion. A thrown construction or installation error propagates after
resource release without manufacturing a result.

On the session path the launcher reports faults and calls
`session.close` before custom finalization. This seals admission.
The first close owns the logging drain limit (five seconds by default),
including when application code closes early. Later closes return the same
report. Its phase is `Closed` or `TimedOut`, and it has the counts and faults
of each sink. Confirmed writes, known losses and unsettled work partition the
deliveries selected at admission for each sink. A destination can block
during close even when every write is confirmed. Timeout changes an otherwise
successful code to 1 and gives no guarantee of physical closure.
