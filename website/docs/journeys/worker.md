---
sidebar_position: 5
---

# Run a hosted worker (J1.6)

The JVM worker opens a directory stream, selects the first `*.job` entry and
checks its size in a supervised fiber. It never writes to the job. Use a fresh
directory so the selected file is unambiguous. The example scans once at startup.

![The Moonrockz bunny scans a single envelope at the lunar base while the inbox sits empty.](./img/worker.webp)

## Run one job

From the repository root, with no `WORKER_` environment overrides, run

```bash
mise exec -- sbt "lander/prepareWorker"
worker="$PWD/target/worker.args"
java_bin="$(mise which java)"
cd "$(mktemp -d)"
cat >worker.toml <<'TOML'
[worker]
once = true

[server]
shutdown_timeout = "5s"

[logging.console]
enabled = false

[logging.files.audit]
directory = "."
format = "jsonl"
rolling = "size"
TOML
printf 'sample\n' >sample.job
"$java_bin" "@$worker"
cat audit.jsonl
```

Expect `Ready` on stdout and status 0. In the audit file, the six messages are
`Opened`, `Started`, `Processed`, `Stopping`, `Closed`, `Stopped`. The reader
requests shutdown once it has processed the item.

To see rollback, rename `sample.job` to `sample.done` and run the same command
again. Expect status 1, no readiness line and `consumer Start failed` on stderr.
The log appends `Opened`, `Stopping`, `Closed`, `Stopped` and the fault
`host.hook consumer Start failed`. Only the inbox qualified for cleanup.

The worker uses the [same selection options as check](check.md) and reads the
worker, shutdown and logging settings from one snapshot. Set
`MOON_LANDER_DIAGNOSTICS=jsonl` for machine diagnostics on stderr. An invalid
limit such as `0s` exits 2 before service startup or opening an audit file.

## Stop a running worker

Set `once = false` (the default) and run the command in the foreground.
It waits after its scan, even when no job was present. Wait for `Ready`,
then press Ctrl+C for SIGINT, or on Linux and macOS send SIGTERM from
another terminal. Both drain the log after `Stopped`, and the worker exits 0
when the stop met no fault. A program of ASP.NET Core does the same. The
outcome still records the signal as the stop reason.

On Windows the close of the console counts as SIGTERM, but it gives the JVM
no time to stop. Windows ends the process as soon as the JVM has taken the
event: a measured host ended with `0xC000013A` and its client lost the
connection. A program of ASP.NET Core ended the same way. Stop a worker on
Windows with Ctrl+C.

A second handled signal during shutdown immediately halts the JVM with 130
for SIGINT or 143 for SIGTERM. Buffered
records can be lost on that path.

Only this launcher installs process handlers. The worker fails with
`host.signals` if it cannot acquire both. That happens for an inherited
ignored signal and for a JVM with the option `-Xrs`. Some shells ignore
SIGINT for background jobs. With GNU coreutils, use
`env --default-signal=INT,TERM "$java_bin" "@$worker" &` in that case.

Your own program can take the signals of its process on each target. See
[Take the signals of your process](parent.md#take-the-signals-of-your-process).

## Register your own services

Use `ServicePlan.empty[S]` and retain the new plan returned by each successful
`add`. Every hook receives the same per-run state. For example, given a
checked `app: AppName` and a logger, a minimal plan looks like this.

```scala
import kyo.*
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.Logger

val registered = ServicePlan.empty[Logger].add("inbox", Map(
  Phase.Start -> (ctx => ctx.state.info("Opened")),
  Phase.Stop  -> (ctx => ctx.state.info("Closed"))
))

def run(plan: ServicePlan[Logger]): Outcome < Async =
  plan.run(app, logger)(event => logger.info(event.productPrefix)) { ctx =>
    ctx.requestStop
  }
```

Names use Unicode 18 XID_Start followed by XID_Continue, hyphens or dots.
The limit is 128 UTF-8 bytes. Invisible identifier characters, a trailing
dot and Windows device basenames such as `CON.log`, `LPT0` and `COM9` are
rejected. Registration compares each scalar after full uppercase then
lowercase mapping, preserving spelling without normalization. Thus
`Straße` conflicts with `STRASSE`. A refused name leaves the plan as it was.
The error has the input and the broken rule, or both names of a duplicate, and
its `message` is a text for people.

| Stage | Observable behavior |
| --- | --- |
| Startup | Sources precede the Starting, Start and Started passes in registration order. A service qualifies for cleanup after Start succeeds, or after its Starting step succeeds if Start is absent. |
| Readiness | `ctx.on(Lifetime.Started)` can request stop before command dispatch. Late subscribers run immediately. |
| Work | Use `ctx.fork(name)(work)` for a supervised worker and `Scope.ensure` for asynchronous releases. Normal worker return leaves the command running. A worker failure cancels its peers and the command. |
| Stop | `ctx.requestStop` is idempotent. Poll `ctx.cancelled`, use `ctx.check` for typed cancellation and read `ctx.reason` for the first cause. |
| Cleanup | After work releases, Stopping, Stop and Stopped hooks run in separate reverse passes. Faults accumulate. The final Stopped notification and reporting run outside the hook deadline. |

`Shutdown.bind` uses the selected key if present, otherwise the supplied
limit, otherwise 30 seconds. All stop passes share this budget. Cancellation
is cooperative. The budget excludes command unwinding and the log drain,
and cannot preempt blocking foreign code.

Set an application status with `ctx.exit` and `ExitCode.from(n)` for 0 through 255.
Usage or configuration faults take precedence (2), followed by a host or
cleanup failure (1), the last application code, and success (0). Delivery
failure changes only success to 1. A signal never changes the status: it is
the stop reason when it came first, and a late one leaves both the reason
and the status as they are.

Say why the work failed with a text that you choose for people.

```scala
def missing: Work =
  Abort.fail(HostedCommandError.Failed(Some(PublicText("the inbox folder is missing"))))
```

The default report then writes `Command failed: the inbox folder is missing`.
Without a text, and for each exception, it writes only `Command failed`,
because the message of an exception can hold a secret.

For a parent-owned process, see [Embed and control a host](parent.md).
The worker delegates configured execution to `ConfiguredHost.run` and
selects the installed signal adapter explicitly. For Node.js and Scala Native see
[Take the log settings from a file](parent.md#take-the-log-settings-from-a-file). A parent can keep its own
listeners, request a child stop and receive completion without exiting.
