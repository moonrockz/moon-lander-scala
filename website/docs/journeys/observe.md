---
sidebar_position: 4
---

# Diagnose and observe a configured host

The JVM `check` command validates a server configuration without starting a server.
It stays quiet on success apart from its normal stdout line. Add a `[logging]`
table to opt into a logging session for the lifetime of one command.

## Find a rejected field (J1.4)

From the repository root, prepare the launcher with the pinned JDK and switch
to an empty directory with no `CHECK_` overrides.

```bash
mise exec -- sbt "lander/prepareCheck"
check="$PWD/target/check.args"
java_bin="$(mise which java)"
cd "$(mktemp -d)"
printf '[server]\nmin_workers = 8\n' > check.toml
MOON_LANDER_DIAGNOSTICS=jsonl CHECK_SERVER__MAX_WORKERS=4 \
  "$java_bin" "@$check" 2>diagnostics.jsonl || test "$?" = 2
cat diagnostics.jsonl
```

Expect one record with code `config.validation`, severity `error` and
`primary.path` equal to `["server","min_workers"]`. The first note identifies
the file. A secondary label identifies the maximum and its environment
variable. Neither configured number is included. Validation happens before
the command starts or a log file opens.

By default errors remain human readable. With `MOON_LANDER_DIAGNOSTICS=jsonl`,
the launcher reserves stderr for one canonical v1 diagnostic per line. It
suppresses trace and the stderr console sink. Files and explicit stdout
logging still work. The generated argument file includes the JDK 25
compatibility option for Scala lazy initialization in the Kyo scheduler.
If embedding the application, JVM or third-party warnings can still reach
the process streams.

In a library, use `Reports.configuration` for the application mapping,
`Render.compact` for a single line, `Render.blocks` for sections or
`Canonical.decodeLines` for typed results. The current codec supports
logical application locations and labels. It rejects unsupported fields
and location variants. JSONL carries retained diagnostics only. Inspect
`DiagnosticBag.complete`, `droppedCount` and `hasErrors` before export.

## Route host events (J1.5)

Keep the same file, append logging settings and retry with a valid maximum.

```bash
cat >>check.toml <<'TOML'
[logging]
level = "Warning"

[logging.files.audit]
directory = "logs"
format = "jsonl"
json_properties = "named_object"
level = "Information"
rolling = "size"
max_bytes = 10485760
retain_files = 5
TOML
CHECK_SERVER__MAX_WORKERS=12 "$java_bin" "@$check"
cat logs/audit.jsonl
```

The command prints `Server settings valid`. The console threshold is Warning.
The file gets Started, Stopping and Stopped with category `host` and
`properties.App` set to `check`. Set the file threshold to Debug to see source
paths and origins. A sink without explicit filtering inherits live session
rules. A sink with its own level or categories uses its own rules. For
example, `[logging.categories]` with `"db.query" = "Debug"` applies to
`db.query.plan` and leaves `db.query2` alone. The longest segment prefix wins.

Console output defaults to stderr at Information. Set `logging.console.enabled`
to false to disable it. Use `include_context = true` for readable context.
Prefer a file if another process consumes stdout. [Read the console](#read-the-console)
shows the text and the colors.

[Configure logging settings](log-settings.md) lists each key, the directory
rules, the unknown key policy and the path of each failure.
[Plan the next log file](rolling-plan.md) gives the file names, the rule
for a new file and the rule for the files that `retain_files` deletes.
[Write rolled log files](file-writer.md) covers the writer: the ownership of
a file set, a restart, and the operation and the file of each failure. It
also shows how a Node.js or a Scala Native program writes the same files.

JSON Lines defaults to schema 1 with ordered name/value objects. The example
opts into schema 2. Each name's last value wins in `properties`, and
`duplicateProperties` retains every value for repeated names in order.
Context precedes template properties. Event metadata stays separate.
[Read named log properties](named-properties.md) lists the rules of both
schemas.

## Read the console

One event is one line, and each further line has an indent of four spaces:

```text
[14:23:07.024Z INF] workspace.loader: Loaded 3 files from src
[14:23:07.041Z ERR] build.compiler: Compilation failed for app.mbt {RequestId=req-42}
    CompilerError: Unknown identifier calculate_total
      at app.mbt:42
```

The time is UTC. A text log file has the same text after
`2026-10-27T14:23:07.024Z [INF] `. The part in braces is the context, which
appears only with `include_context = true`. A control character in a value is
visible text, for example `\x1b` for ESC, so a logged value cannot change your
terminal.

| `color` | Styles |
| --- | --- |
| `auto`, the default | On a terminal that shows colors, when `NO_COLOR` is empty and `TERM` is not `dumb` |
| `always` | Each time, in a file or a pipe too |
| `never` | None |

On the JVM, `auto` works for `stream = "stdout"` only, because Java does not
tell a program what its standard error is. Node.js and Scala Native can tell for
both streams.

A program on Node.js or Scala Native opens the same console and files from its
settings:

```scala
import kyo.{Async, Scope, <}
import moonrockz.lander.logging.*

// NodeLogging.outputs on Scala.js and NativeLogging.outputs on Scala Native.
def observed(settings: LoggingSettings[LogDirectory]): Delivery < (Async & Scope) =
  for
    session <- Session.open(NativeLogging.outputs(settings), settings.rules, settings.limits)
    _ <- session.logger.info("started")
    delivery <- session.close
  yield delivery
```

When the reader of a pipe ends, the console stops and the report names it. The
log files go on, and the program does too.

## Write library events

```scala
import kyo.{Env, Sync, <}
import moonrockz.lander.logging.*

def process(count: Int): Unit < (Env[Logger] & Sync) =
  Log.info("Loaded {Count} files", Arg(count))

def run(logger: Logger): Unit < Sync =
  Env.run(logger.category("db.query").withProperty("Tenant", "acme"))(
    process(3)
  )
```

Use `Arg` to delay evaluation until the level is enabled. Provide a
`LogEncoder[A]` with `contramap`, opt into Kyo schema encoding with
`LogEncoder.derived[A]`, or choose `LogEncoder.redacted[A]` for secrets.
Derived encoders serialize the fields you give them. Keep secrets out of
templates, error text and context. For a text bridge, `Logger.kyoBackend`
forwards Critical to Kyo error with the original level code.

[Write and route a log event](log-events.md) covers errors on an event,
nested categories, level switches, fan-out and the category prefix rules.

## Delivery and failure

Use `Session.open` under Kyo `Scope`. Give each output a distinct name with
`SinkName.parse`. It fails with a `SinkNameError` for a name that is blank or has a control
character, and `Limits.create` fails with a `LimitError` for a limit that cannot work. The
`message` of each names the value and the rule. `LoggingSettings.withFiles` puts file
destinations into the settings and refuses two that use one file set.
Pass an optional `observer: SinkFailure => Unit < Sync` to observe
each new failure and warning of a destination outside the
session lock without polling. A custom `Destination` has the target
`SinkTarget.Custom(name)`. It renders a
captured record synchronously and writes asynchronously. Its write stops the
destination with `Abort.fail(SinkFault(...))` or any raised exception, and gives a
fault that does not stop it with `Emit.value(SinkFault(...))`. Keep renderers
pure and fast. The session orders records, charges all selected UTF-8
payloads and includes the in-flight record. The defaults allow 1,024 events,
8 MiB total and 1 MiB per record. Configure these with `logging.queue.max_events`,
`max_bytes` and `max_record_bytes`. A full queue drops the newest event (`full`).
Oversize records (`oversized`), post-close direct receives (`rejected`), and
same-thread recursive log attempts from renderers, error formatters, or observers
(`reentrant`) have separate counts (`totalDropped` sums all four). A failed
destination stops receiving writes and stops consuming queue byte budget so healthy
siblings continue delivering in sequence order.

`drain` waits for the accepted prefix and returns immediately with `timedOut = true`
if `close` already timed out. `close` stops
admission, bounds waiting at `drain_limit` (default `5s`), and gives the final
`Delivery`. `status` gives one at any time.

### Read the report of a session

```scala
import moonrockz.lander.logging.Delivery

def summary(report: Delivery): Vector[String] =
  val sinks = report.destinations.map { sink =>
    s"${sink.target.text}: ${sink.counts.confirmed} written, ${sink.counts.lost} lost"
  }
  sinks ++ report.messages
```

Each `DestinationReport` has exact `SinkCounts(confirmed, lost, unsettled)`, the `failure` that
stopped the destination and its latest `warning`. A fault has the operation, the file name and the
error text, for example:

```text
logging: open file failed for files /var/log/acme/audit.log.lock (audit_001.log): not a regular log file
```

A warning, such as a failed deletion of an old file, does not make the delivery fail. A host tells
`Log delivery failed` or `Log maintenance failed`, and then a line for each destination with the
step that failed:

```text
Log delivery failed
  file.audit: open file
```

It does not show the error text, which can hold a value of the program. The completion function of
the host gets the whole report. [Log until the process ends](parent.md#log-until-the-process-ends)
shows a host with a log session on each target.

An OS write can outlive the caller's deadline. The JVM launcher exits 1 for failed
delivery after success and preserves an earlier error. Successful close does not
guarantee crash durability.

The JVM file adapter opens lazily, locks the file set and appends on restart.
A truncated JSONL tail starts a new file on restart. Use a trusted output directory. Default rotation combines UTC day and 10 MiB
with 31 retained files. The lock marker remains on disk. Browser output,
general hosted services and signal handling are separate journeys.
