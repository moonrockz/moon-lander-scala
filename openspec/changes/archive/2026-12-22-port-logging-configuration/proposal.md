# Port the full logging configuration contract

## Why

An operator sets `logging.queue.max_bytes = 100` and `logging.queue.max_record_bytes = 200` in
two layers. MoonBit Moon-Lander names both keys in the failure. The Scala port names only the
record key, so the operator edits one file and starts again.

The same operator writes `level = " warning"` in an environment variable. MoonBit Moon-Lander
reads `Warning`. The Scala port fails. A relative directory `logs` under the base `/srv/acme`
is `/srv/acme/logs` in MoonBit Moon-Lander on every target. The Scala port has no path rule of
its own: the JVM adapter asks `java.nio.file`, and Scala.js and Scala Native have no rule.

The local `logging-configuration` specification has 1 requirement and 1 scenario. The pinned
source has 4 requirements, 9 scenarios and 13 tests. A reading of the Scala tests found 2 of
the 9 scenarios asserted. The binder also has no caller defaults, no policy for unknown keys,
no rules-only form, and a section path fixed to `logging`.

`logging-configuration` is the third slice of the Hosting & Core and Logging & Sinks parity
campaign. It follows the evidence rule for `ported` in `PORTING.md`.

## User Journey

```mermaid
journey
    title J1.15 — Configure logging with the same result in each implementation
    section Bind settings
      Layer a file, an environment variable and an override: 5: Operator
      Give defaults and a section path from application code: 5: Developer
      Resolve a relative log directory below an explicit base: 5: Operator
    section Read a failure
      Read the path and the source of an invalid key: 5: Operator
      Read both keys of a queue limit conflict: 4: Operator
      Allow one extra key without turning the check off: 4: Developer
    section Rely on parity
      Trace every pinned scenario to a Scala test: 5: Maintainer
      Mark the capability ported after all three targets pass: 4: Maintainer
```

Stable step keys: `@j1.settings-bind`, `@j1.settings-blame`, `@j1.settings-parity`.

## What Changes

- **Binder signature (`moon-lander-logging`, breaking):** `LoggingSettings.bind` takes the
  section, an absolute base directory, the section path (default `logging`), the caller's
  defaults (default `LoggingSettings.standard`) and an `UnknownKeys` policy (default `Reject`).
  The function that the caller gives now maps a resolved `LogDirectory` to the caller's own
  directory handle. Before, it resolved the configured text.
- **Rules-only binding:** `LoggingSettings.bindRules` reads `level` and `categories` and
  nothing else.
- **Caller defaults:** a present section keeps the defaults for each key that it does not set,
  by the pinned merge rules. `LoggingSettings` gains `standard`, `withRules`, `withLimits` and
  `withConsole`.
- **Unknown keys:** `UnknownKeys.Allow`, `Reject` and `RejectExcept(paths)`. A listed path
  starts at the bound section and accepts the key and the keys below it.
- **Option text (behavior change):** tab, line feed, carriage return and space are trimmed
  from both ends, and only ASCII letters match without regard to case. Before, no character
  was trimmed and the comparison used the case rules of the platform.
- **Directories (behavior change on the JVM):** a portable `LogDirectory` resolves the text
  below an `AbsolutePath` base with the pinned rules. `.` and empty names go away, `..` stays,
  a drive or UNC text takes `/` separators, and a relative text with `\` fails. Before, the JVM
  adapter removed `..` names and accepted `\` on Windows. Two destinations are duplicates when
  their resolved directory text, stem and format are equal.
- **File order (behavior change):** files are read shorter names first and then by UTF-16
  unit, as upstream. Before, they were read by text alone, so `trace` came before `web`.
- **Failures (behavior change):** a failure is `ConfigError.Decode` or `ConfigError.DecodeAt`
  with the path below the section path and the sources of the key. A record limit above the
  queue limit is one `ConfigError.Validation` that names each of the two keys that the
  configuration sets. Before, each failure was `ConfigError.Control` with a path that always
  started with `logging`. The diagnostic code changes from `config.control` to `config.decode`
  or `config.validation`. A failure still holds no configured value.
- **Queries:** `LoggingSettings.consoleAllows` and `allows`, and `minimum` on a console and on
  a file destination.
- **`moon-lander-core`:** `AbsolutePath` with `AbsolutePathRule` and `AbsolutePathError`, the
  pinned text rules and the pinned message.
- **`moon-lander-config`:** `ConfigNode.section(path: DecodePath)` reads a node below a node,
  also through a name that `KeyPath` cannot hold.
- **Evidence:** one portable suite asserts the 9 pinned scenarios and the rows of the 13 pinned
  tests and of the 3 pinned `AbsolutePath` tests with the upstream values on JVM, Scala.js and
  Scala Native. One row cannot be written in Scala: settings hold no filter switch. Property laws cover option text, directory text, unknown keys, queue limits and
  absolute paths. A Cucumber-Scala feature covers the operator's view on the JVM.
- **Records:** the local specification gains R327 to R332. `PORTING.md` lists the evidence, the
  pinned row with no Scala equivalent and the differences in API shape. `openspec/port.yaml`
  moves `logging-configuration` from `partial` to `ported` only after the Scala.js and Scala
  Native CI slices pass on the pull request.

## Out of Scope

- The other four capabilities of the campaign (`host-lifecycle`, `enclosing-host-controls`,
  `logging-sinks`, `object-json-properties`). The session, its filter switch, the rolling
  writer and the file formats belong to `logging-sinks`.
- The shape of `FileSettings` (a rolling kind, a byte limit and an optional count). The typed
  rolling policy and retention of upstream come with `logging-sinks`.
- A general unknown-key check for every binding of `moon-lander-config`. Upstream has one in
  its configuration package; this change adds the policy to the logging binder only.
- The other operations of the upstream file-tree path (`child`, `parent`, `common_dir` and
  others). This change ports the text rules that the logging binder uses.
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `logging-configuration`: adds R327 to R332, the 4 pinned requirements with their 9 scenarios,
  the rows of the pinned tests and of the pinned source, and the Scala rules. R31 stays.

## Tracking

Source capability: `openspec/specs/logging-configuration/spec.md` in `moonrockz/moon-lander` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in `PORTING.md`. Requirement
numbers continue the campaign range after R305 to R326 of `port-logging`.

## Impact

- **`moon-lander-logging`** (JVM, Scala.js, Scala Native): `Settings.scala`, `Event.scala`
  (a `reason` text on `FilterError`) and tests. No new dependency.
- **`moon-lander-core`:** a new `AbsolutePath.scala` and its tests.
- **`moon-lander-config`:** one read-only method on `ConfigNode`.
- **`moon-lander`** (JVM): `JvmLogging.bind` gives the base as an `AbsolutePath` and maps each
  `LogDirectory` to a `java.nio.file.Path`. It takes the section path, the defaults and the
  policy. It rejects a directory that is not absolute on its platform at the `directory` key.
- **`acceptance`** (JVM only, `cucumber-scala`): one new feature file, one steps class and a
  coverage check in the runner.
- **Behavior changes:** the binder signature, option text, directory text, file order, the
  failure cases and the diagnostic code, as listed above. No configuration key changes. A
  configuration that bound before still binds, with these exceptions:
  - A relative directory with `\` fails. This includes `\logs` on Windows.
  - On Windows, a directory with no drive such as `/var/log/acme` fails. Before, it took the
    drive of the base.
  - On a POSIX platform, a drive form such as `C:/logs` fails. Before, it was a relative name.
  - A drive letter with no `/` after the colon, such as `C:logs`, fails. Before, on Windows it
    was a path below the current directory of that drive.
  - A directory that starts with `//` and names no server and share, such as `//logs`, fails.
    Before, on a POSIX platform it was `/logs`.
  - An option text that matched only by a Unicode case rule fails, for example `stdout` with
    U+017F in place of the first `s`.
  - A directory with `..` keeps that name. It is no longer a duplicate of its lexical form at
    bind time: the marker lock stops the second writer when it opens. The writer makes each
    directory before a `..` name.
  - Two directories that differ only in a way that the platform ignores (letter case on
    Windows) are also stopped at open time and not at bind time.
- **Docs:** `PORTING.md`, `openspec/port.yaml`, `website/docs/journeys/log-settings.md`,
  `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`,
  `website/docs/architecture/testing-and-tcks.md`, `website/sidebars.ts`.
