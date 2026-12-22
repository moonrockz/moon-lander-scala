# Configure logging settings

An operator writes logging settings in layered files and environment
variables. The application binds them to typed settings before it opens an
output. This is journey J1.15. For each scenario of the Moon-Lander
`logging-configuration` specification, the settings and the path of each
failure are the same as Moon-Lander for MoonBit gives.
[Parity with Moon-Lander](#parity-with-moon-lander) lists the rules that the
Scala port adds.

[Diagnose and observe a configured host](observe.md) shows a host that binds
these settings at startup. [Write and route a log event](log-events.md)
covers levels, categories and filter rules.

## Bind a section

`LoggingSettings.bind` reads one configuration node. It is a pure function on
the JVM, Scala.js and Scala Native: it opens no file and makes no directory.

```scala
import kyo.Result
import moonrockz.lander.config.{ConfigError, MixedConfig, RawLayer}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*

def settings(
    layers: Vector[RawLayer],
    base: AbsolutePath
): Result[ConfigError, LoggingSettings[LogDirectory]] =
  MixedConfig.load(layers).flatMap { config =>
    val section = config.root.section(LoggingSettings.defaultPath)
    LoggingSettings.bind(section, base)(directory => Some(directory))
  }
```

The last argument gives your handle for each resolved log directory. Return
`None` when the platform cannot use the directory, and binding fails at the
`directory` key. On the JVM, `JvmLogging.bind(section, basePath)` gives
`LoggingSettings[java.nio.file.Path]` and does this check for you.

With no section, binding returns the defaults: a console on stderr from
Information, no file, and a queue of 1024 events, 8388608 bytes, 1048576
bytes for one record and a drain limit of 5 seconds.

`LoggingSettings.bindRules(section)` reads only `level` and `categories` and
returns `FilterRules`. Use it for a tool that filters events and has no
output of its own. It does not check the other keys.

## The keys

| Key | Values | Default |
| --- | --- | --- |
| `level` | `Trace`, `Debug`, `Information`, `Warning`, `Error`, `Critical`, `Off` | `Information` |
| `include_context` | `true`, `false` | `false` |
| `categories."<prefix>"` | a level | none |
| `console.enabled` | `true`, `false` | `true` |
| `console.stream` | `stderr`, `stdout` | `stderr` |
| `console.color` | `auto`, `always`, `never` | `auto` |
| `console.theme` | `literate`, `plain` | `literate` |
| `files.<name>.enabled` | `true`, `false` | `true` |
| `files.<name>.directory` | a directory, required | |
| `files.<name>.stem` | a file stem | the name |
| `files.<name>.format` | `text`, `jsonl` | `text` |
| `files.<name>.json_properties` | `ordered_array`, `named_object` | `ordered_array` |
| `files.<name>.rolling` | `daily`, `size`, `daily_and_size` | `daily_and_size` |
| `files.<name>.max_bytes` | a whole number above zero | 10485760 |
| `files.<name>.retain_files` | a whole number above zero, or `all` | 31 |
| `queue.max_events` | a whole number above zero | 1024 |
| `queue.max_bytes` | a whole number above zero | 8388608 |
| `queue.max_record_bytes` | a whole number above zero, at most `queue.max_bytes` | 1048576 |
| `queue.drain_limit` | a [time limit](time-limits.md) such as `12s` | `5s` |

The console and each file also take `level`, `categories` and
`include_context`. A destination that sets `level` or `categories` uses its
own rules, and the session category rules are not part of them. A
destination that sets neither uses the session rules. `include_context` of
the section is the default of each destination.

An option text ignores ASCII case and the tab, line feed, carriage return
and space characters at its ends, so an environment variable with
`" WARNING"` reads as `Warning`. The binder also reads `standard_error`,
`standard_output`, `json_lines`, and each name with no `_`.

A disabled console or file is checked for unknown keys only. Its other
values are not read.

## Layers and environment variables

The binder reads the merged node, so a later layer changes one key and keeps
the rest.

```toml
# base.toml
[logging]
level = "Information"

[logging.files.main]
directory = "logs"
format = "jsonl"
```

```toml
# prod.toml
[logging.files.main]
level = "Warning"
```

With the prefix `ACME`, the variable `ACME_LOGGING__LEVEL=Warning` sets
`logging.level`, and `ACME_LOGGING__FILES__MAIN__LEVEL=Error` sets the level
of the file `main`.

## Defaults and a section path from code

A caller can give its own defaults and the path of the section. A present
section keeps the value of the defaults for each key that it does not set.
A `console` table replaces the console of the defaults, and a `files` table
replaces the files of the defaults.

```scala
import moonrockz.lander.config.DecodePath

val path = DecodePath.field("services").field("worker.a").field("logging")
val defaults = LoggingSettings
  .standard[LogDirectory]
  .withRules(FilterRules.fromLevel(Level.Debug))

LoggingSettings.bind(config.root.section(path), base, path, defaults)(Some(_))
```

Each failure path starts with the section path, here
`services."worker.a".logging`.

`settings.consoleAllows(category, level)` says whether the console accepts
an event, and `settings.allows(file.filter, category, level)` says the same
for a file. `minimum` of a console or a file is the default level of its
rules: `Information` when it uses the session rules, and `Critical` for
`Off`.

## Log directories

The base directory is an `AbsolutePath`: a text that starts at `/`, at a
drive root such as `C:\` or `C:/`, or at a share such as `\\server\share`.
`AbsolutePath.parse` returns a `kyo.Result` with the input and the broken
rule.

A `directory` resolves with the same rules on each target:

| Base | `directory` | Result |
| --- | --- | --- |
| `/srv/acme` | `logs` | `/srv/acme/logs` |
| `/srv/acme` | `./logs//diag/` | `/srv/acme/logs/diag` |
| `/srv/acme` | `/var/log/acme` | `/var/log/acme` |
| `C:\srv\acme` | `logs/diag` | `C:/srv/acme/logs/diag` |
| `/srv/acme` | `../logs` | `/srv/acme/../logs` |

Write a relative directory with `/`. A relative text with `\`, a drive
letter with no `/` after the colon (`C:logs`) and a share with no share name
(`//server`) fail at the `directory` key. Empty names and `.` names go away.
A `..` name stays, because the parent of a symbolic link on a disk is not
the parent in the text.

Two enabled files with the same directory text, stem and format are one file
set, and the second one fails with `duplicate log file set`. Files are read
shorter names first, and names of one length in the order of their text.

On the JVM a directory must also be absolute for the platform. `C:/logs`
fails on Linux and macOS, and `/var/log/acme` fails on Windows, where a path
needs a drive or a share.

## Read a failure

A failure is a `ConfigError` with the path of the key, the source of the
value and the broken rule. It does not hold the configured value, so a
secret in the wrong key does not reach a log or a terminal.

| Configuration | Path | Rule |
| --- | --- | --- |
| `console.colour = "always"` | `logging.console.colour` | `unknown key` |
| `level = "verbose"` | `logging.level` | `invalid log level: expected Trace, Debug, Information, Warning, Error, Critical, or Off` |
| `files.main.stem = "CON"` | `logging.files.main.stem` | `invalid log file stem: the text is a reserved Windows device name` |
| a file `main` with no `directory` | `logging.files.main` | `missing field directory` |
| `queue.max_bytes = 100` alone | `logging.queue.max_bytes` | `invalid record byte limit: it must not be more than the queue byte limit` |

When `queue.max_bytes = 100` and `queue.max_record_bytes = 200` are both
set, the failure is a `ConfigError.Validation` that names
`logging.queue.max_record_bytes` and then `logging.queue.max_bytes`, each
with its own source. An operator who set the two keys in two files sees both
files.

`Reports.configuration` gives the diagnostic `config.decode` for a failure
with one key and `config.validation` for the queue conflict.

## Allow an extra key

The default policy rejects a key that the logging schema does not name.
`UnknownKeys.RejectExcept` accepts the listed paths and the keys below them.
A path starts at the bound section.

```scala
val policy = UnknownKeys.RejectExcept(
  Vector(DecodePath.field("console").field("colour"))
)

LoggingSettings.bind(section, base, unknown = policy)(Some(_))
```

`console.colour` now binds, and `queue.colour` still fails at
`logging.queue.colour`. `UnknownKeys.Allow` turns the check off. The values
of known keys are checked under each policy.

## Parity with Moon-Lander

The [pinned specification](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/logging-configuration/spec.md)
has 4 requirements and 9 scenarios. `SettingsParityTest` names a test after
each scenario and uses the TOML texts of the upstream tests.
`AbsolutePathTest` holds the three upstream tests of the base directory
type. More tests assert rows of the 13 upstream binder tests and rules read
from the upstream source. `SettingsParityLaws` adds generated checks for
option text, directory text, unknown keys and queue limits. The suites are
portable sources for the JVM, Scala.js and Scala Native.

The Scala port adds these rules:

- A failure does not hold the configured value. Moon-Lander puts the value
  in some messages.
- A file name must be a valid sink name, because the name is part of the
  destination name `file.<name>`.
- Unknown keys and category prefixes are checked shorter names first. A
  Scala configuration table does not keep the order of its source, so the
  first failure can differ from Moon-Lander when a table has two invalid
  entries.
- A file with no `directory` fails at the file table with the field name.
- The JVM adapter rejects a directory that is not absolute on its platform,
  or that the platform cannot read as a path.

Settings hold rules and no live filter switch. A session makes its switch
from the rules when it opens. See
[PORTING.md](https://github.com/moonrockz/moon-lander-scala/blob/main/PORTING.md)
for the reasons, the differences in API shape and what `ported` means in
this repository. `logging-configuration` stays `partial` in
`openspec/port.yaml` until the Scala.js, Scala Native and Windows runs are
recorded there.
