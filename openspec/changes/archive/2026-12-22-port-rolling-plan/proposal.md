# Port the pure rolling plan

## Why

An operator keeps rolling log files in one directory. A record goes to one file. A new file
starts at a new UTC day or at a size limit. Old files are deleted, and files of another program
are not. These three decisions need no file system: the file name, the next file action and
the files to delete follow from the settings, the time, the size of the record and a list of
directory entries.

The pinned source has these decisions in one pure package, `pkgs/logging/rolling`, with 37
tests in 4 files and 4 checked examples in its README. Each file adapter of each target calls
it.

The Scala port has the same decisions inside `RollingWriter`, a private class of the JVM-only
module `moon-lander`, mixed with `java.nio` calls. No test can reach a decision without a
file, and a sink for Scala.js or Scala Native would have to write the rules a second time. The
file settings hold `rolling: Rolling`, `maxBytes: Long` and `retained: Option[Int]`: a size
limit with no policy that uses it, and a count where `None` means all files.

`logging-sinks` is the fifth capability of the Hosting & Core and Logging & Sinks parity
campaign. This change is its first slice. It follows the evidence rule for `ported` in
`PORTING.md`.

## User Journey

```mermaid
journey
    title J1.17 — Plan the next log file with a pure value
    section Name the files
      Refuse a stem that another file set could own: 5: Operator
      Tell an owned file name from a similar name: 5: Operator
      Build file settings in code with typed values: 4: Developer
    section Plan a record
      Roll at the size limit and at a new UTC day: 5: Operator
      Stay in the day of the open file when the clock moves back: 4: Operator
      Continue the files of an earlier run after a restart: 5: Operator
    section Keep the newest files
      Delete only old owned files: 5: Operator
      Never delete the active file: 5: Operator
    section Rely on parity
      Trace every pinned rolling test to a Scala test: 5: Maintainer
      Run the same plan on JVM, Scala.js and Scala Native: 4: Maintainer
```

Stable step keys: `@j1.roll-name`, `@j1.roll-plan`, `@j1.roll-retain`, `@j1.roll-parity`.

## What Changes

- **`moon-lander-logging`:** a new source `Rolling.scala` holds the pure rolling package:
  `StemRule`, `RollingError`, `Stem`, `ByteCount`, `FileByteLimit`, `RetainedFileCount`,
  `RollingPolicy`, `Retention`, `FileFormat`, `FileSet`, `LogFileName`, `ListedFile`,
  `FilePlan` and `RollingState`. It has no effect type, no `java.nio` and no `java.time`. It
  compiles for JVM, Scala.js and Scala Native.
- **`moon-lander-logging`:** `Stem.parse` gives `Result[RollingError.InvalidStem, Stem]` with
  the six pinned rules in the pinned order. `Stem.Invalid` goes away.
- **`moon-lander-logging`:** `RollingPolicy` replaces `enum Rolling`. `FileSettings` holds
  `files: FileSet` and `retention: Retention` in place of `stem`, `format`, `rolling`,
  `maxBytes` and `retained`. `stem` and `format` stay as methods. The constructor is public
  and has the pinned defaults.
- **`moon-lander-logging`:** the binder makes the typed values. The path, the text and the
  order of each binding failure do not change.
- **`moon-lander-logging`:** `UtcFormat` gains the UTC day of a time, the date digits of a
  day, the days of a month and the day of a date. They share the date arithmetic of the
  timestamp formatter.
- **`moon-lander`** (JVM): `RollingWriter` reads the policy, the limit and the retention from
  the new values. Its behavior does not change.
- **Evidence:** one portable suite asserts the 37 pinned tests and the 4 README examples with
  the pinned fixture values and expected texts. Property laws compare the code with models
  written apart from it. A Cucumber-Scala feature covers the operator's view on the JVM.
- **Records:** the local specification gains R338 to R343. `PORTING.md` lists the evidence,
  the Scala additions and each place where `RollingWriter` differs from the plan.
- **Status:** `openspec/port.yaml` keeps `logging-sinks` at `partial`.

## Out of Scope

- A writer on top of the plan. `RollingWriter` keeps its own copy of the rules until the next
  slice, and the differences between the two are listed and not removed.
- The pinned scenarios of "Combined time and size rolling", "Exclusive ownership and restart
  behavior" and "Retention touches only the owned file set". They assert written files. This
  change asserts the plan, and names its scenarios after the pinned tests of the package.
- A file destination for Scala.js or Scala Native.
- The ownership marker file, its lock and the stale marker rule.
- The console sink, the text formats and the failure type of a session.
- The other open capabilities of the campaign (`enclosing-host-controls`, `host-lifecycle`).
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `logging-sinks`: adds R338 to R343 for the pure rolling values, the owned file names, the
  file plan, the retention selection, the typed file settings and the run on each target.
  R32, R34, R76, R77 and R78 stay.

## Tracking

Source: the package `pkgs/logging/rolling` and the requirements "Typed sink settings",
"Combined time and size rolling" and "Retention touches only the owned file set" of
`openspec/specs/logging-sinks/spec.md` in `moonrockz/moon-lander` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in `PORTING.md`. Requirement
numbers continue the campaign range after R333 to R337 of `port-object-json-properties`.

## Impact

- **`moon-lander-logging`** (JVM, Scala.js, Scala Native): the new `Rolling.scala`, the file
  settings and the binder in `Settings.scala`, four functions in `TextEncoding.scala`, and
  tests. No new dependency.
- **`moon-lander`** (JVM): `RollingWriter` in `JvmLogging.scala` reads the new values.
- **`acceptance`** (JVM only, `cucumber-scala`): one new feature file, one steps class and a
  coverage check in the runner.
- **API changes:** `Rolling` is `RollingPolicy`, and the size limit is inside the policy.
  `FileSettings.rolling`, `maxBytes` and `retained` are `FileSettings.files.policy` and
  `FileSettings.retention`. `Stem.parse` fails with `RollingError.InvalidStem`.
- **Behavior changes:** none in a bound setting, a binding failure or a written file.
- **Docs:** `PORTING.md`, `openspec/port.yaml` (note only), `openspec/specs/logging-sinks/spec.md`
  (Purpose only), `website/docs/journeys/rolling-plan.md`,
  `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`,
  `website/docs/architecture/testing-and-tcks.md`, `website/sidebars.ts`.
