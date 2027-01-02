# logging-configuration Specification

## Purpose

Logging configuration turns layered settings into typed logging settings before a host
opens an output. An operator sets levels, category rules, a console, named rolling files and
queue limits. A failure names the key and the source of the value and does not hold the
value.

R31 is the host rule. The change `port-logging-configuration` adds R327 to R332. R327 to
R330 port the 4 requirements of the upstream `logging-configuration` specification at the
revision pinned in `openspec/port.yaml`, and each of their 9 scenarios keeps the upstream
scenario name after its tags, except one that names the number of targets. R331 ports the
base directory type of the upstream core package. R332 holds the rules that the Scala port
adds, which `PORTING.md` lists.

## Requirements

### Requirement: R31 Bind logging settings

When a host opts into logging, the binder SHALL apply layered settings before opening outputs, default to Information on stderr, validate console, queue, category and named file settings and identify invalid paths and origins without values.

#### Scenario: @j1.configure @R31 Bind logging settings

- **WHEN** a layer misspells a console key
- **THEN** startup fails before writing files and identifies the key and layer

### Requirement: R327 Portable declarative logging binding

The logging module SHALL bind a configuration section into `LoggingSettings` and into `FilterRules` on JVM, Scala.js and Scala Native without file or console I/O. The default section path SHALL be `logging`, and a caller SHALL be able to give another path. WHEN the section is absent, the binder SHALL return the caller's defaults, or the standard settings when the caller gives none. WHEN the section is present, each key that it does not set SHALL keep the value of the defaults.

#### Scenario: @j1.settings-bind @R327 Absent logging section yields standard defaults

- **WHEN** no section is bound with the default path and the base directory `/srv/acme`
- **THEN** the settings have a console on standard error with the minimum `Information`, the color `Auto`, the theme `Literate` and no context, no file, 1024 events, 8388608 bytes, 1048576 record bytes and a drain limit of 5000 ms

#### Scenario: @j1.settings-parity @R327 Binding runs on all targets without I/O

- **WHEN** the logging configuration suite runs on JVM, Scala.js and Scala Native
- **THEN** each target passes the same binding, blame and path tests with the same leaf count, and the binder is a function whose type has no effect

#### Scenario: @j1.settings-bind @R327 Absent section returns the caller's defaults (pinned source)

- **WHEN** no section is bound with defaults that have a console on standard output, the default level `Debug` and 16 events
- **THEN** the settings are equal to the defaults

#### Scenario: @j1.settings-bind @R327 Present section keeps the defaults for keys it does not set (pinned source)

- **WHEN** defaults have the default level `Debug`, the rule `app.db` at `Trace`, a console on standard output and 16 events, and the section sets only `categories."app.http" = "Error"` and `include_context = true`
- **THEN** the default level is `Debug`, both rules hold, the console is on standard output with context, and the event limit is 16

#### Scenario: @j1.settings-bind @R327 Console table replaces the console of the defaults (pinned source)

- **WHEN** defaults have a console on standard output with the theme `Plain`, and the section has `console.color = "never"`
- **THEN** the console is on standard error with the theme `Literate` and the color `Never`

#### Scenario: @j1.settings-bind @R327 Files table replaces the files of the defaults (pinned source)

- **WHEN** defaults from an earlier binding have the file `main`, and the section has only `files.audit` with `directory = "logs"`, and then a section has no `files` table
- **THEN** the first settings have only the file `audit`, and the second have the file `main`

#### Scenario: @j1.settings-bind @R327 Section path with a quoted name (pinned test)

- **WHEN** the section at `services."worker.a".logging` sets `level = "Warning"`, `categories."morphir.worker" = "Debug"`, `console.enabled = false` and `files.worker.directory = "logs"`, bound with that path and the base `/srv/acme`
- **THEN** the settings rules allow `morphir.worker.job` at `Debug` and reject `Information` with no category, there is no console, and the one file is in `/srv/acme/logs`

#### Scenario: @j1.settings-bind @R327 Rules-only binding (pinned test)

- **WHEN** the rules of the layered fixture of R328 are bound, and the rules of the section at `services."worker.a".logging`
- **THEN** the first rules resolve no category to `Warning`, `morphir.build.ir` to `Debug` and `noisy.dep.worker` to `Off`, and the second rules have the default `Warning` and allow `morphir.worker.job` at `Debug`

#### Scenario: @j1.settings-bind @R327 Rules-only binding reads the level and the categories only (pinned source)

- **WHEN** the rules of no section are bound with the default level `Error`, and the rules of a section with `level = "Debug"`, an unknown key and a `console` that is a text
- **THEN** the first rules have the default `Error` and no rule, and the second have the default `Debug`

#### Scenario: @j1.settings-bind @R327 Default section path (pinned test)

- **WHEN** code reads the default section path
- **THEN** its text is `logging`

### Requirement: R328 Declarative level, category and console schema

The binder SHALL read `level`, `include_context` (default false) and `categories`, a table from category prefix to level. It SHALL read `console` with `enabled`, `stream`, `color`, `theme` and optional `level`, `categories` and `include_context`. An option text SHALL match after tab, line feed, carriage return and space are trimmed from both ends, without regard to the case of ASCII letters. WHEN `console.enabled` is false, the settings SHALL have no console.

#### Scenario: @j1.settings-bind @R328 Layered config and CLI overrides compose cleanly

- **WHEN** `base.toml` sets `level = "Information"`, `include_context = true`, `categories."morphir.build" = "debug"`, `categories."noisy.dep" = "OFF"` and a console with `stdout`, `always` and `plain`, and an override layer sets `logging.level = "Warning"`
- **THEN** the default is `Warning`, `morphir.build` stays at `Debug`, `noisy.dep` stays at `Off`, and the console is on standard output with `Always`, `Plain` and context

#### Scenario: @j1.settings-bind @R328 Console can be disabled declaratively

- **WHEN** the section sets `console.enabled = false`
- **THEN** the settings have no console

#### Scenario: @j1.settings-bind @R328 Console inherits the session rules (pinned test)

- **WHEN** the layered fixture above is bound
- **THEN** the console rejects `Information` with no category, accepts `Debug` for `morphir.build`, and rejects `Critical` for `noisy.dep`

#### Scenario: @j1.settings-bind @R328 Environment layer overrides the base file (pinned test)

- **WHEN** `base.toml` sets `level = "Information"` and `files.main` with `directory = "logs"` and `level = "Debug"`, and the environment sets `ACME_LOGGING__LEVEL=Warning` and `ACME_LOGGING__FILES__MAIN__LEVEL=Error`
- **THEN** the origin of `logging.level` is the environment variable, the console rejects `Information` and accepts `Warning`, and the minimum of the file is `Error`

#### Scenario: @j1.settings-bind @R328 Configured level replaces the level of the defaults (pinned test)

- **WHEN** defaults have a console and rules for `Debug`, and the section sets `level = "Off"`
- **THEN** the console rejects `Debug` and `Critical`, and the caller's defaults still allow `Debug`

#### Scenario: @j1.settings-bind @R328 Option text ignores ASCII case and outer white space (pinned source)

- **WHEN** the section sets `level` to `WARNING` with a space before and a tab after, `console.stream = "Standard_Output"`, `console.color` to `ALWAYS` with a space and a carriage return after, and `console.theme` to `Plain` with a line feed before
- **THEN** the default is `Warning` and the console is on standard output with `Always` and `Plain`

#### Scenario: @j1.settings-blame @R328 Option text outside the list fails at its key (pinned source)

- **WHEN** a section sets `level = "verbose"`, or `console.stream = "std out"`, or `console.stream` to `stdout` with U+017F in place of the first `s`, or `console.color = "sometimes"`, or `console.theme = "dark"`
- **THEN** each binding fails at the path of that key with a rule that lists the accepted texts

#### Scenario: @j1.settings-bind @R328 Destination rules replace the session rules (pinned source)

- **WHEN** the section sets `level = "Warning"`, `categories."app.db" = "Debug"`, `console.level = "Error"`, `console.categories."app.ui" = "Trace"`, and `files.audit` with `directory = "logs"` and `categories."app.http" = "Trace"`
- **THEN** the console has the minimum `Error`, accepts `Trace` for `app.ui` and rejects `Debug` for `app.db`, and the file has the default `Warning`, accepts `Trace` for `app.http` and rejects `Debug` for `app.db`

#### Scenario: @j1.settings-bind @R328 Minimum of a destination (pinned source)

- **WHEN** one console has no rules, one has `level = "Off"` and one has `level = "Trace"`
- **THEN** their minimum levels are `Information`, `Critical` and `Trace`

#### Scenario: @j1.settings-bind @R328 Category named as a secret key (pinned source)

- **WHEN** `base.toml` has a `categories` table with the one key `file` set to `Debug`, and another file has the one key `env` set to `Off`
- **THEN** the first rules have the rule `file` at `Debug`, and the second have the rule `env` at `Off`
- **AND** a `console` table with the one key `file` set to a text fails at `logging.console.file` as an unknown key

### Requirement: R329 Named rolling file sinks with explicit base directory

The binder SHALL read file destinations from the table `files.<name>`, shorter names first and then by UTF-16 unit, so a layer can change one field or set `enabled = false`. An enabled destination SHALL read `directory`, `stem` (default the name), `format`, `json_properties`, `rolling`, `max_bytes`, `retain_files` (a count or `all`) and optional `level`, `categories` and `include_context`. A relative `directory` SHALL resolve below the caller's absolute base directory, with `/` separators.

#### Scenario: @j1.settings-bind @R329 Named file sink merges across layers and resolves relative path

- **WHEN** `base.toml` defines `files.main` with `directory = "logs"`, `format = "jsonl"`, `json_properties = "named_object"`, `rolling = "daily_and_size"`, `max_bytes = 2048` and `retain_files = 7`, `prod.toml` sets `files.main.level = "Warning"`, and the base is `/srv/acme`
- **THEN** the file is in `/srv/acme/logs` with the stem `main`, `JsonLines`, `NamedObject`, daily and size rolling at 2048 bytes, the newest 7 files and the minimum `Warning`

#### Scenario: @j1.settings-bind @R329 Overlay disables one named file sink

- **WHEN** `base.toml` defines `files.main` and `files.trace`, and `prod.toml` sets `files.trace.enabled = false`
- **THEN** the settings have only the file `main`

#### Scenario: @j1.settings-bind @R329 Windows base directory resolves a relative directory (pinned test)

- **WHEN** `files.app` has `directory = "logs/diag"` and `retain_files = "all"`, and the base is `C:\srv\acme`
- **THEN** the directory is `C:/srv/acme/logs/diag` and the file keeps all files

#### Scenario: @j1.settings-bind @R329 File defaults (pinned source)

- **WHEN** `files.audit` has only `directory = "logs"`
- **THEN** the stem is `audit`, the format is `Text`, the properties are `OrderedArray`, the rolling is daily and size at 10485760 bytes, the newest 31 files stay, there is no context and the file has no rules of its own

#### Scenario: @j1.settings-bind @R329 Rolling, format and property texts (pinned source)

- **WHEN** files set `rolling` to `daily`, `size` and `DailyAndSize`, `format` to `text`, `json_lines` and `JSONLINES`, `json_properties` to `orderedarray` and `NamedObject`, and `retain_files` to `ALL` with a space on each side
- **THEN** each file has the named rolling, format and properties, and the last keeps all files

#### Scenario: @j1.settings-bind @R329 Files are read by length and then by text (pinned source)

- **WHEN** a section has `files.web` and `files.trace` with two directories, and another has both with one directory and one stem
- **THEN** the files of the first are `web` and then `trace`, and the second fails at `logging.files.trace`

#### Scenario: @j1.settings-bind @R329 Directory text rules (pinned source)

- **WHEN** the base is `/srv/acme` and the directory text is `logs/diag/`, `./logs//app`, `../logs`, `/srv/acme/./logs/`, `C:\logs\app`, `\\server\share\logs` or `/var/log\x`
- **THEN** the directory is `/srv/acme/logs/diag`, `/srv/acme/logs/app`, `/srv/acme/../logs`, `/srv/acme/logs`, `C:/logs/app`, `//server/share/logs` or `/var/log\x`

#### Scenario: @j1.settings-blame @R329 Invalid directory text fails at the directory key (pinned source)

- **WHEN** the directory text is empty, `logs\app`, `C:logs`, `//server`, or a text with a NUL character
- **THEN** each binding fails at `logging.files.<name>.directory` with the rule of the text

#### Scenario: @j1.settings-bind @R329 Disabled destination is checked for unknown keys only (pinned source)

- **WHEN** `files.old` has `enabled = false` and `stem = "CON"`, and then also the key `colour`
- **THEN** the first binding succeeds with no file, and the second fails at `logging.files.old.colour`

#### Scenario: @j1.settings-bind @R329 Root context setting is the default of each destination (pinned source)

- **WHEN** a section sets `include_context = true`, a console with no context key, `files.a` with a directory and `files.b` with a directory and `include_context = false`, and another section sets `include_context = true` and `console.include_context = false`
- **THEN** the console and `a` of the first have context and `b` has none, and the console of the second has none

### Requirement: R330 Queue limits and strict validation with blame

The binder SHALL read `queue` with `max_events`, `max_bytes`, `max_record_bytes` and `drain_limit`, a time limit. It SHALL reject an unknown key unless the caller's policy accepts it. It SHALL report each invalid value, path, option text, category prefix and duplicate file set as a `ConfigError` with the path of the key and its sources. A record limit above the queue limit SHALL name each of the two keys that the configuration sets.

#### Scenario: @j1.settings-blame @R330 Unknown key fails with config path blame

- **WHEN** `acme.toml` contains `logging.console.colour = "always"`
- **THEN** binding fails at `logging.console.colour` with the source `acme.toml`

#### Scenario: @j1.settings-blame @R330 Invalid rolling or queue limit reports exact key blame

- **WHEN** `acme.toml` sets `queue.max_bytes = 100` and `queue.max_record_bytes = 200`, or sets `files.main` with `directory = "logs"` and `stem = "CON"`
- **THEN** the first failure names `logging.queue.max_record_bytes` first, the second names `logging.files.main.stem`, each holds the source `acme.toml`, and no file opens

#### Scenario: @j1.settings-blame @R330 Duplicate enabled file sets are rejected at bind time

- **WHEN** `files.a` has `directory = "logs"` and `stem = "shared"`, `files.b` has `directory = "/srv/acme/logs"` and `stem = "shared"`, and the base is `/srv/acme`
- **THEN** binding fails at `logging.files.b`

#### Scenario: @j1.settings-blame @R330 Two directories with one handle are one file set (Scala only)

- **WHEN** the caller gives one handle for `/srv/acme/logs` and `/srv/acme/Logs`, as a Windows `Path` does, or gives a new handle that equals no other one for each of two files in `/srv/acme/logs`
- **THEN** binding fails at the second file

#### Scenario: @j1.settings-bind @R330 Queue settings bind limits and a drain limit (pinned test)

- **WHEN** the section sets `queue.max_events = 256`, `queue.max_bytes = 65536`, `queue.max_record_bytes = 4096` and `queue.drain_limit = "12s"`
- **THEN** the limits are 256 events, 65536 bytes, 4096 record bytes and 12000 ms

#### Scenario: @j1.settings-blame @R330 Equivalent relative and absolute directories are duplicates (pinned test)

- **WHEN** `files.a` has `directory = "logs"`, `files.b` has `directory = "/srv/acme/./logs/"`, both have `stem = "shared"`, and the base is `/srv/acme`
- **THEN** binding fails at `logging.files.b`

#### Scenario: @j1.settings-blame @R330 Exception paths are relative to the section (pinned test)

- **WHEN** a section has `console.colour` and the policy accepts `console.colour`, then accepts only `colour`, and a section has `queue.colour` and the policy accepts `console.colour`
- **THEN** the first binding succeeds, the second fails at `logging.console.colour`, and the third fails at `logging.queue.colour`

#### Scenario: @j1.settings-blame @R330 Queue limit failure names one key or both (pinned test)

- **WHEN** a section sets only `queue.max_bytes = 100`, and another sets `queue.max_bytes = 100` and `queue.max_record_bytes = 200`
- **THEN** the first failure names only `logging.queue.max_bytes`, and the second names `logging.queue.max_record_bytes` and then `logging.queue.max_bytes`

#### Scenario: @j1.settings-blame @R330 Queue conflict across two layers names each source (pinned source)

- **WHEN** `base.toml` sets `queue.max_bytes = 100` and `prod.toml` sets `queue.max_record_bytes = 200`
- **THEN** the failure names `logging.queue.max_record_bytes` with the source `prod.toml` and then `logging.queue.max_bytes` with the source `base.toml`

#### Scenario: @j1.settings-blame @R330 Only the record limit above the default queue limit (pinned source)

- **WHEN** a section sets only `queue.max_record_bytes = 16777216`
- **THEN** the failure names only `logging.queue.max_record_bytes`

#### Scenario: @j1.settings-blame @R330 Unknown key policy (pinned source)

- **WHEN** a section has the unknown keys `extra.depth.key` and `files.main.alias`, and `files.main.directory = "logs"`
- **THEN** the policy `Allow` binds it, the policy that accepts `extra` and `files.main.alias` binds it, the policy that accepts only `extra.depth` fails at `logging.files.main.alias`, and the policy that accepts only `files.main.alias` fails at `logging.extra`

#### Scenario: @j1.settings-blame @R330 Table above an exception path is checked against the paths (pinned source)

- **WHEN** a section has the unknown table `extra` with the keys `depth` and `other`, and the policy accepts `extra.depth`
- **THEN** binding fails at `logging.extra.other`

#### Scenario: @j1.settings-blame @R330 Each table must be a table (pinned source)

- **WHEN** the section, `console`, `queue`, `files`, `files.main` or `categories` is a text
- **THEN** each binding fails at the path of that key with the rule `expected table`

#### Scenario: @j1.settings-blame @R330 Invalid counts, limits and prefixes fail at their keys (pinned source)

- **WHEN** a section sets `queue.max_events = 0`, `queue.max_bytes = 0`, `queue.max_record_bytes = 0`, `queue.drain_limit = "soon"`, `categories."a..b" = "Debug"`, or in `files.main` with a directory sets `max_bytes = 0`, `retain_files = 0` or `retain_files = "some"`
- **THEN** each binding fails at the path of that key, and the path of the prefix is `logging.categories."a..b"`

#### Scenario: @j1.settings-blame @R330 First failure follows the order of the checks (pinned source)

- **WHEN** a section has `level = "bad"` and `queue.colour`, another has `console.colour` and a file `main` with a directory and `stem = "CON"`, another has `console.level = "bad"` and the console category `a..b`, and another has that file `main` and `queue.max_events = 0`
- **THEN** the failures are at `logging.level`, `logging.console.colour`, `logging.console.level` and `logging.files.main.stem`

#### Scenario: @j1.settings-blame @R330 Failure path starts with the section path (pinned test)

- **WHEN** the section at `services."worker.a".logging` has `console.colour`, bound with that path
- **THEN** the failure path is `services."worker.a".logging.console.colour`

### Requirement: R331 Absolute path of the base directory

The core module SHALL define `AbsolutePath`, a text that starts at `/`, at a drive root such as `C:/` or at a UNC share root. Parsing SHALL change `\` to `/` only in a text with a drive form or a text that starts with two `\`, and SHALL keep every other character. Parsing SHALL fail with the input and one of the rules `Empty`, `NotAbsolute` and `MissingUncServerOrShare`, and the failure SHALL have a message that quotes the input.

#### Scenario: @j1.settings-bind @R331 Absolute paths accept roots and normalize Windows separators (pinned test)

- **WHEN** code parses `/tmp/a\b`, `/\x`, `C:\w`, `C:/w\x`, `\\server\share\x`, `/w/`, `/a/./b`, `//s/h/`, `/`, `/w`, `/a/../b`, `C:/`, `z:/work`, `C:\work\repo` and `\\server\share`
- **THEN** the texts are `/tmp/a\b`, `/\x`, `C:/w`, `C:/w/x`, `//server/share/x`, `/w/`, `/a/./b`, `//s/h/`, `/`, `/w`, `/a/../b`, `C:/`, `z:/work`, `C:/work/repo` and `//server/share`, each text parses to an equal path, and the root path is `/`

#### Scenario: @j1.settings-blame @R331 Absolute path rules reject empty and relative paths (pinned test)

- **WHEN** code parses the empty text, `w`, `.`, `../w`, `C:`, `C:w`, `1:/w`, `@:/w`, `[:/w`, a grave accent with `:/w`, `{:/w` and `\work`
- **THEN** the empty text fails with `Empty`, each other text fails with `NotAbsolute`, and each failure holds the input and a message with the quoted input

#### Scenario: @j1.settings-blame @R331 UNC roots need a server and share (pinned test)

- **WHEN** code parses `//`, `\\`, `//server`, `//server/`, `//server//x`, `///share` and `\\server`, and then `//s/h`, `//server/share` and `\\s\h`
- **THEN** each of the first seven fails with `MissingUncServerOrShare`, holds the input and has a message with the quoted input, and each of the last three parses

### Requirement: R332 Safe failures and Scala rules

A binding failure SHALL NOT hold a configured value. A file destination name SHALL be a valid sink name. Unknown keys and categories SHALL be checked shorter names first, then by UTF-16 unit. A missing `directory` SHALL fail at the file table with the field name. An exception path with no step SHALL accept every key. A value with no source SHALL have the source `none` in a queue conflict. The JVM adapter SHALL reject a directory that is not absolute on its platform, at the `directory` key.

#### Scenario: @j1.settings-blame @R332 Failure text holds no configured value (Scala only)

- **WHEN** a section sets an invalid level, stream, stem, directory, queue limit or drain limit to a text or number that holds a marker
- **THEN** the failure message and each field of the failure do not hold the marker

#### Scenario: @j1.settings-blame @R332 File name must be a sink name (Scala only)

- **WHEN** the table `files` has a name that is one space, with a valid directory and stem
- **THEN** binding fails at the path of that table

#### Scenario: @j1.settings-blame @R332 Sibling keys are checked shorter names first (Scala only)

- **WHEN** a console has the unknown keys `zeta` and `alphabet`, and a `categories` table has the invalid prefixes `z..` and `a...b`
- **THEN** the failures are at `logging.console.zeta` and at the path of `z..`

#### Scenario: @j1.settings-blame @R332 Missing directory names the file table and the field (Scala only)

- **WHEN** an enabled file `main` has no `directory`
- **THEN** binding fails at `logging.files.main` with the rule `missing field directory`

#### Scenario: @j1.settings-blame @R332 Empty exception path accepts every key (Scala only)

- **WHEN** a section has `console.colour` and the policy accepts the path with no step
- **THEN** binding succeeds

#### Scenario: @j1.settings-blame @R332 Queue conflict of values with no source (Scala only)

- **WHEN** a section made from values in code sets `queue.max_bytes = 10` and `queue.max_record_bytes = 11`
- **THEN** the failure names both keys, each with the source `none`

#### Scenario: @j1.settings-blame @R332 JVM adapter rejects a directory that is not absolute on its platform (Scala only)

- **WHEN** the JVM adapter binds a drive form on a POSIX platform, or a POSIX form with no drive on Windows
- **THEN** binding fails at `logging.files.<name>.directory`, and no directory is made

#### Scenario: @j1.settings-bind @R332 JVM adapter takes the section path, the defaults and the policy (Scala only)

- **WHEN** the JVM adapter binds the section at `services.worker.logging` with that path, with defaults and with a policy that accepts `console.colour`
- **THEN** the settings keep the defaults for unset keys, the listed key binds, and a failure path starts with `services.worker.logging`
