# Port the file writer

## Why

An operator keeps rolling log files in one directory. One writer owns a file set. It rolls the
set at a new UTC day or at a size limit, deletes old files of the set, and reports a failure
with the operation and the file.

The pinned source has one writer for this, `FileOutput` in
`pkgs/logging-hosting-async/runtime/destinations.mbt`. It follows the pure plan of
`pkgs/logging/rolling` and reaches the file system through a small port, so each target has
the same writer and only the port differs. Its tests are the 17 tests of
`runtime/files_wbtest.mbt`, on an in-memory file system with failures on request.

The Scala port has `RollingWriter`, a private class of the JVM-only module `moon-lander`. It
has its own copy of the rolling rules, mixed with `java.nio` calls. J1.17 ported the pure plan
and listed eight places where `RollingWriter` differs from it. No test can reach the writer
without a real file, and no test can make an open, a write or a close fail. A destination for
Scala.js or Scala Native would have to write the writer a second time.

`logging-sinks` is the fifth capability of the Hosting & Core and Logging & Sinks parity
campaign. This change is its second slice. It follows the evidence rule for `ported` in
`PORTING.md`.

## User Journey

```mermaid
journey
    title J1.18 — Write rolled files through one portable writer
    section Own the file set
      Create nothing before the first event: 5: Operator
      Refuse a second writer of the same file set: 5: Operator
      Start again after a crash that left the marker: 4: Operator
    section Roll the files
      Roll at the size limit and at a new UTC day: 5: Operator
      Continue the newest file after a restart: 5: Operator
      Leave a JSON Lines file with a broken last line as it is: 4: Operator
    section Keep the newest files
      Delete old owned files after each open: 5: Operator
      Keep the record when a deletion fails: 4: Operator
    section Read a failure
      Read the operation and the file of a failure: 5: Operator
      Lose no earlier file when an open fails: 5: Operator
    section Rely on parity
      Trace every pinned file test to a Scala test: 5: Maintainer
      Run the same writer on JVM, Scala.js and Scala Native: 4: Maintainer
```

Stable step keys: `@j1.file-own`, `@j1.file-roll`, `@j1.file-retain`, `@j1.file-fail`,
`@j1.file-parity`.

## What Changes

- **`moon-lander-logging`:** a new source `FileWriter.scala` holds `SinkOperation`,
  `FileFault`, the port `FileIo[P]` with `OpenFile`, `Ownership` and `OpenedFile`, the writer
  `FileOutput[P]` and `FileFaultException`. It has no `java.nio` and no `java.io`. It compiles
  for JVM, Scala.js and Scala Native.
- **`moon-lander-logging`:** `FileSet.after(name)` gives the next name of a period. The writer
  uses it for a JSON Lines file with a broken last line.
- **`moon-lander`** (JVM): `RollingWriter` goes away. `JvmLogging.file` is
  `FileOutput.destination` over a `FileIo[Path]` adapter that keeps the checks of
  `RollingWriter`. `JvmLogging.fileIo()` gives a new adapter.
- **`moon-lander-logging-tck`:** `FileIoContract` is a reusable contract for an adapter whose
  ownership is a lock of the operating system. `moon-lander` runs it for the JVM adapter.
- **Behavior:** the JVM file destination follows the plan in seven of the eight places that
  `PORTING.md` listed for J1.17. In the eighth, the Scala rule stays: a JSON Lines file with
  a broken last line is not continued.
- **Evidence:** one portable suite asserts the 17 pinned tests with the pinned fixture values
  on an in-memory file system. A property law compares the writer with a model directory. A
  Cucumber-Scala feature covers the operator's view on the JVM with real directories.
- **Records:** the local specification gains R344 to R349. `PORTING.md` lists the evidence,
  the removed differences, the Scala additions and the pinned rows that are not ported yet.
- **Status:** `openspec/port.yaml` keeps `logging-sinks` and `object-json-properties` at
  `partial`.

## Out of Scope

- A file system adapter for Scala.js or Scala Native. The port and the writer run there on the
  in-memory file system of the tests.
- The pinned session report with a typed failure for each destination. The session keeps
  `SinkFailure`, `Operation`, `Delivery` and `LogClose`. A fault reaches the session as a
  failed write, close or maintenance step, with the fault text in the exception message.
- The three pinned tests of `runtime/ownership_wbtest.mbt` on each target. This change asserts
  adapted forms of them on the JVM adapter only.
- The console sink and the text formats.
- The other open capabilities of the campaign (`enclosing-host-controls`, `host-lifecycle`).
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `logging-sinks`: adds R344 to R349 for the file system port and the typed fault, the
  ownership of a file set, the rolls through the plan, the retention at each open, the
  failures of a file set and the run on each target. R32, R34, R76, R77, R78 and R338 to R343
  stay. No sentence of R32 or R34 states a rule that this change breaks, so the delta has no
  modified requirement.

## Tracking

Source: `FileOutput`, `FileIo`, `SinkOperation` and `SinkFailure` of
`pkgs/logging-hosting-async/runtime/destinations.mbt`, `pkgs/logging-hosting-async/report.mbt`
and the tests of `runtime/files_wbtest.mbt` and `runtime/ownership_wbtest.mbt`, and the
requirements "Combined time and size rolling", "Exclusive ownership and restart behavior" and
"Retention touches only the owned file set" of `openspec/specs/logging-sinks/spec.md` in
`moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in
`PORTING.md`. Requirement numbers continue the campaign range after R338 to R343 of
`port-rolling-plan`.

## Impact

- **`moon-lander-logging`** (JVM, Scala.js, Scala Native): the new `FileWriter.scala`, one
  method in `Rolling.scala`, and tests with an in-memory file system. No new dependency.
- **`moon-lander-logging-tck`**: the new `FileIoContract.scala`.
- **`moon-lander`** (JVM): `JvmLogging.scala` has the adapter in place of `RollingWriter`.
  The test configuration depends on `moon-lander-logging-tck`.
- **`acceptance`** (JVM only, `cucumber-scala`): one new feature file, one steps class and a
  coverage check in the runner.
- **API changes:** `JvmLogging.fileIo()` is new. `RollingPolicy.dated` and
  `RollingPolicy.byteLimit` are private to the logging package, because the JVM writer does
  not read them.
- **Behavior changes** on the JVM file destination: the eight differences of the J1.17
  record. The design lists each one.
- **Docs:** `PORTING.md`, `openspec/port.yaml` (note only),
  `website/docs/journeys/file-writer.md`, `website/docs/journeys/rolling-plan.md`,
  `website/docs/journeys/observe.md`,
  `website/docs/journeys/roadmap.md`, `website/docs/architecture/testing-and-tcks.md`,
  `website/sidebars.ts`.
