# Design

## Context

`LoggingSettings.bind` in `moon-lander-logging` reads one `ConfigNode` into console, file,
filter and queue settings. It is pure and runs on JVM, Scala.js and Scala Native. A comparison
with the pinned upstream package `pkgs/hosting/logging/config` and its tests found the
differences below. See [proposal.md](proposal.md) for the motivation.

| Topic | Pinned upstream | Scala before this change |
| --- | --- | --- |
| Section path | A key path argument, also with a quoted name | Fixed text `logging` |
| Caller defaults | Merged key by key | None; the standard settings only |
| Rules-only binding | `bind_filter_rules` | None |
| Unknown keys | `Allow`, `Reject`, `RejectExcept` | Always rejected |
| Option text | Trimmed, ASCII case ignored | Not trimmed, platform case rules |
| Relative directory | Portable rule below an absolute base | A function of the caller |
| Duplicate file set | Equal directory text, stem and format | Equal handle of the caller, stem and format |
| Queue limit conflict | Each configured key of the two | The record key always |
| Failure value | `Decode` with path and blame | `Control` with a path text |
| Evidence | 4 requirements, 9 scenarios, 13 tests | 2 scenarios asserted |

## Goals / Non-Goals

**Goals:**

- Every pinned scenario and every row of a pinned test has a Scala test with the upstream
  fixture values on three targets, or is listed with the reason it has no Scala equivalent.
- The observable differences in the table go away, or stay as a listed Scala rule.
- The API stays idiomatic Scala 3 and Kyo: values that cannot change, typed errors as
  `Result`, checked types for paths.

**Non-Goals:**

- No change to `Session`, the rolling writer or the file formats.
- No typed rolling policy or retention in `FileSettings`.
- No general unknown-key check in `moon-lander-config`.

## Decisions

The worked example is an operator with `base.toml`, `prod.toml` and the environment variable
`ACME_LOGGING__LEVEL`, and an application that binds the result below the base `/srv/acme`.

### KEY-1. The section path is a `DecodePath`

```scala
object LoggingSettings:
  val defaultPath: DecodePath = DecodePath.field("logging")
  def standard[P]: LoggingSettings[P]
  def bind[P](
      section: Option[ConfigNode],
      base: AbsolutePath,
      path: DecodePath = defaultPath,
      defaults: LoggingSettings[P] = standard[P],
      unknown: UnknownKeys = UnknownKeys.Reject
  )(locate: LogDirectory => Option[P]): Result[ConfigError, LoggingSettings[P]]
  def bindRules(
      section: Option[ConfigNode],
      path: DecodePath = defaultPath,
      defaultLevel: LevelFilter = LevelFilter.default
  ): Result[ConfigError, FilterRules]
```

The caller gives the node and the path of the node. The path is only the start of each failure
path. `KeyPath` cannot hold the name `worker.a`, so the argument is a `DecodePath`, which can.
`ConfigNode.section(path)` finds the node: it follows field steps and gives `None` for an index
step. *Alternative:* take a `Config` and a key as upstream does. Rejected: the Scala binder
already takes a node, and three callers give one.

### DEF-1. A present section keeps the caller's defaults key by key

An absent section returns `defaults` unchanged. A present section follows the pinned rules:

| Setting | Value |
| --- | --- |
| Default level | `level`, or the default level of `defaults` |
| Category rules | The rules of `defaults`, then `categories`; a configured prefix replaces |
| Context default | `include_context`, or false. The defaults give no value here |
| Console | A `console` table is read with the standard values. With no table, the console of `defaults`, with the context default when `include_context` is set |
| Files | A `files` table is read. With no table, the files of `defaults` |
| Queue | Each limit of `defaults` unless its key is set |

`LoggingSettings` keeps its private constructor, so a caller builds defaults from `standard`
with `withRules`, `withLimits` and `withConsole`. Files in defaults come from an earlier
binding. No method sets files, so the rule against duplicate file sets holds for every value.

### UNK-1. `UnknownKeys` lives in the logging module

```scala
enum UnknownKeys:
  case Allow
  case Reject
  case RejectExcept(paths: Vector[DecodePath])
```

The check runs on the section, on `console`, on `queue` and on each `files.<name>` table, also
for a disabled console or file. Each check runs when the binder reads its table, so an invalid
`level` fails before an unknown key in `queue`. It does not run on `categories` or on `files`
itself, where each name is data. A listed path starts at the section. A key at or below a
listed path is accepted. A table above a listed path is checked against the listed paths
alone. An index step in a listed path matches no key. A listed path with no step accepts every
key; upstream cannot write such a path. `bindRules` runs no check, as upstream.

Upstream checks the keys of a table in the order of the source text. A `ConfigNode` holds its
fields in a map with no order, so the Scala binder checks shorter names first and then by
UTF-16 unit. With two unknown keys in one table the two implementations can name different
keys. This is a listed Scala rule (R332). *Alternative:* put the type in `moon-lander-config`.
Rejected for now: no other binder there uses it, and the type would claim a check that the
configuration module does not run.

### TOK-1. Option text is trimmed and compared in ASCII lower case

An option text loses tab, line feed, carriage return and space at both ends, and its ASCII
upper-case letters become lower case. These are the defaults of `String::trim` and
`String::to_lower` in the MoonBit core library. They were read from the core that the local
toolchain `1.0.0-rc1+3c0520448` installs, not from the toolchain that the pinned commit names. The accepted texts are those of upstream:

| Key | Texts |
| --- | --- |
| `level` | `trace`, `debug`, `information`, `warning`, `error`, `critical`, `off` |
| `stream` | `stderr`, `standarderror`, `standard_error`, `stdout`, `standardoutput`, `standard_output` |
| `color` | `auto`, `always`, `never` |
| `theme` | `literate`, `plain` |
| `format` | `text`, `jsonl`, `json_lines`, `jsonlines` |
| `json_properties` | `ordered_array`, `orderedarray`, `named_object`, `namedobject` |
| `rolling` | `daily`, `size`, `daily_and_size`, `dailyandsize` |
| `retain_files` | `all`, or a positive whole number |

### ERR-2. A failure is a decode error at the key, and a queue conflict is one validation (Owner)

Each failure is `ConfigError.Decode(key, DecodeError(rule), sources)` when the path is a
`KeyPath`, and `ConfigError.DecodeAt(path, DecodeError(rule), sources)` when it is not, for
example `logging.categories."a..b"`. This is the rule of `Binding.toConfigError`. A missing
`directory` follows the same rule: the failure is at the file table with
`DecodeError.MissingField("directory")`. Upstream fails at the path of the key with the
detail `no value`. This difference in shape is listed.

A record limit above the queue limit is a rule across two keys:

```scala
ConfigError.Validation(
  Violation(Located(recordKey, origin), Vector(Located(bytesKey, origin)), rule),
  Vector.empty
)
```

when the configuration sets both. With one key set, the failure is a decode error at that key.
`origin` is the winning origin of the key. A node made from values in code has no origin, and
then the origin is `Origin.Explicit`, whose label is `none`. A section path that is not a
`KeyPath` gives a decode error at the record key, because a `Violation` holds only `KeyPath`
values. This limit is listed in `PORTING.md`.

The rule text names the rule and the accepted texts. It does not hold the configured value,
by R31 and the rule of `DecodeError`. Upstream writes the value into its message. This is a
listed difference for the owner: the pinned tests assert paths and never message text.

The diagnostic code of a logging failure changes from `config.control` to `config.decode` or
`config.validation`. *Alternative:* keep `Control`. Rejected: `Control` holds one path text and
one source text, so it cannot name two keys, and its code says the failure is in a control
setting such as a profile.

### DIR-1. `AbsolutePath` in core and `LogDirectory` in logging

`AbsolutePath` is a port of `pkgs/core/absolute_path.mbt`: an opaque text that starts at `/`,
at a drive root or at a UNC share root. It changes `\` to `/` only for a drive or UNC form.
The upstream `host-lifecycle` specification uses the same type, so it lives in
`moon-lander-core`.

`LogDirectory` is an opaque `AbsolutePath` in the logging module with one constructor for the
binder:

```scala
object LogDirectory:
  def resolve(base: AbsolutePath, text: String): Result[LogDirectoryRule, LogDirectory]
  def fromAbsolute(path: AbsolutePath): Result[LogDirectoryRule, LogDirectory]
```

`resolve` is the pinned `decode_log_directory`:

1. A text that parses as an `AbsolutePath` is absolute. When it also reads as a portable tree
   path, empty names and `.` names go away. When it does not (a POSIX path with `\`), the text
   stays as written.
2. Any other text is relative. It must read as a portable tree path: not empty, no NUL, no
   `\`, a drive letter only with `/` after the colon, and `//` only with a server and a share.
   Its names go below the names of the base. The base must also read as a tree path.
3. A `..` name stays. The parent of a symbolic link on a disk is not its lexical parent.
4. A path with a NUL character fails.

The tree path is a private value of `LogDirectory`. The other operations of the upstream
`FileTreePath` are not ported.

The JVM adapter parses `base.toAbsolutePath` as an `AbsolutePath` and maps each `LogDirectory`
with `Path.of`. A directory that is not absolute on the platform (a drive form on a POSIX
platform, a POSIX form with no drive on Windows), or that the platform cannot read as a path,
fails at its `directory` key. Upstream
accepts such a text and fails when the file opens. This is a listed Scala rule.
`JvmLogging.bind` takes the same section path, defaults and policy as the portable binder, so
`Hello` and `Worker` can pass them.

Before this change the JVM adapter asked `java.nio.file` to resolve and to normalize. These
inputs change on the JVM, and the proposal lists them: `/var/log/acme` and `\logs` on Windows
(they took the drive of the base) now fail; `C:/logs` on a POSIX platform (it was a relative
name) now fails; `x/../logs` keeps its `..`, so it is no longer a duplicate of `logs` at bind
time, and the writer makes `x` before it follows `..`.

*Alternative:* remove the type parameter of `LoggingSettings` and keep only `LogDirectory`.
Rejected for this change: the rolling writer and four tests use `LoggingSettings[Path]`, and
the platform check would move out of the binder, away from the path and sources of the key.

### DUP-1. Duplicates compare the resolved directory text

Two enabled files are one file set when their `LogDirectory` text, stem and format are equal.
Files are read shorter names first and then by UTF-16 unit, which is the order of
`String::compare` in the MoonBit core library. The later name in that order holds the failure,
so `web` is read before `trace`. The comparison does not
ask the platform, so `C:/Logs` and `c:/logs` are two sets at bind time on every target, as
upstream. The JVM marker lock still stops two writers at open time.

### ORD-1. Checks run in the pinned order, except among the keys of one table

Section table and unknown keys, `level`, `categories`, `include_context`, `console`, `files`
with the duplicate check after each file, `queue`, and last the record limit against the queue
limit. In a console: unknown keys, `enabled`, `stream`, `color`, `theme`, `include_context`,
`level`, `categories`. In a file: unknown keys, `enabled`, the Scala name rule, `directory`,
`stem`, `format`, `json_properties`, `max_bytes`, `rolling`, `retain_files`,
`include_context`, `level`, `categories`. In `queue`: unknown keys, `max_events`, `max_bytes`,
`max_record_bytes`, `drain_limit`. A disabled console or file is checked for unknown keys and
not for values.

Files are read in the upstream order (DUP-1). Unknown keys and category entries of one table
are read shorter names first, where upstream reads them in source order (UNK-1).

### SEC-1. A one-key `categories` table named `env` or `file` is a table

`MixedConfig.load` reads a table with the one key `env`, `file`, `command` or `keyring` in the
shape of a secret reference as that reference. A `categories` table with the one prefix `file`
is such a table. Upstream keeps the table, and its logging binder reads it as a table. The
Scala binder reads a secret reference at any table of the section as the table it was written
as: one field with no source of its own, whose failures take the sources of the table. So a
`categories` table with the one prefix `file` binds, and a console with the one key `file`
fails at `logging.console.file` as an unknown key. The binder never resolves the reference. A
layer replaces such a table as a whole in both implementations.

### QRY-1. Queries on the settings

`LoggingSettings.allows(filter, category, level)` asks the rules of a destination, or the
session rules when the destination has none. `consoleAllows(category, level)` is false with no
console. `ConsoleSettings.minimum` and `FileSettings.minimum` give the default level of the
destination rules, `Critical` for `Off`, and `Information` for a destination with no rules, as
upstream.

### SWT-1. Settings hold no filter switch (Owner)

Upstream settings can hold a live `FilterSwitch`, and the binder drops it when the section
sets `level` or `categories`. Scala settings are values. The live switch belongs to the
session (`Session.filters`), which starts from the rules of the settings. This is a difference
in API shape, not a case with no Scala equivalent, and SHP-1 has its row. The pinned test
"configured level overrides a default FilterSwitch without mutating caller handle" has four
rows. Two are asserted with defaults that hold rules for `Debug`: the console rejects `Debug`
and `Critical` when the section sets `level = "Off"`. The row "the caller's switch still
allows `Debug`" is asserted on the caller's defaults value. The row "the settings hold no
switch" cannot be written in Scala, because no settings value holds one. The owner decides
whether `LoggingSettings` should hold a switch; `logging-sinks` owns the session.

### SHP-1. Differences in API shape

| Upstream | Scala | Reason |
| --- | --- | --- |
| `bind_session_settings(config, base_dir~, key~, defaults?, unknown~)` raises | `LoggingSettings.bind(section, base, path, defaults, unknown)(locate)` returns `Result` | The caller gives the node; errors are values |
| `SessionSettings` with typed limits | `LoggingSettings[P]` with `Limits` | Existing Scala types |
| `RollingPolicy`, `Retention` | `rolling`, `maxBytes`, `retained: Option[Int]` | `logging-sinks` |
| `SinkFilter::Inherit`, `Rules` | `Option[FilterRules]` | Idiomatic |
| `FileSink::directory(): LogDirectory` | `FileSettings.directory: P` | The handle of the adapter |
| `UnknownKeys` in the configuration package | `UnknownKeys` in the logging module | UNK-1 |
| `Decode(failure={at: [...]})` | `Decode`, `DecodeAt`, `Validation` | ERR-2 |
| `SessionSettings.filter_switch()` | No switch in settings; `Session.filters` | SWT-1 |
| `Decode` with the detail `no value` at the path of a missing `directory` | `Decode` at the file table with `MissingField` | ERR-2 |

The Scala port also adds rules for inputs that no pinned scenario or test row covers. R332
states each one and a test asserts it: a failure holds no configured value; a file table name
must be a `SinkName`, because reports name the destination `file.<name>`; unknown keys and
category entries of one table are checked shorter names first; a listed exception path with
no step accepts every key; and the JVM adapter rejects a directory that is not absolute on its
platform.

### EVD-3. Evidence

- `SettingsParityTest` (`loggingJVM`, `loggingJS`, `loggingNative`): one group for each of
  R327 to R330 and R332, one leaf for each scenario. Fixtures are the TOML texts of the pinned
  tests, loaded with `MixedConfig.load`.
- `SettingsParityLaws`: option text, directory text, unknown keys and queue limits, each with
  an expected value from a rule written apart from the code under test.
- `AbsolutePathTest` and one law in `coreJVM`, `coreJS` and `coreNative`: R331.
- `JvmLoggingBindTest` in `lander`: the platform rule and the adapter arguments of R332. The
  POSIX half runs in the Linux CI slice and the Windows half in the Windows slice, so the pull
  request also takes the `ci:windows` label.
- `logging_settings.feature` with `@j1.settings-bind` and `@j1.settings-blame`, and a coverage
  check in `CucumberAcceptanceTest`.
- Seeded faults in `Settings.scala`, `AbsolutePath.scala` and `JvmLogging.scala`, each of which must fail a test.

## Risks / Trade-offs

- [The binder signature breaks callers] → Three callers in this repository change in the same
  commit. The change is listed as breaking.
- [A Windows operator who wrote a relative directory with `\` now gets a failure] → The
  failure names the key and the rule. The guide says to use `/`.
- [The diagnostic code of a logging failure changes] → No test or document names
  `config.control` for logging. The roadmap notes the change.
- [The MoonBit trim set, case rule and string order were read from an installed core, not from
  the toolchain of the pinned commit] → Listed as not verified against the pinned toolchain in
  `PORTING.md`.
- [A directory with `..` is no longer a duplicate of its lexical form at bind time] → The JVM
  marker lock stops the second writer at open time, as a delivery failure.
- [Two keys of a queue conflict are named only for a `KeyPath` section path] → Listed limit.

## Migration Plan

`AbsolutePath` first, because the binder signature needs it. Then the tracer: the section
path, the directory rule, the failure cases, the JVM adapter and the acceptance feature in one
step, so every module compiles. Then defaults, unknown keys and option text. Then the laws,
the seeded faults and the records. The status change comes after the Scala.js and Scala
Native slices pass in CI.

## Open Questions

- None for the implementation. ERR-2 and SWT-1 are decisions for the owner to confirm.
