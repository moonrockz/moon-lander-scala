# Port the file system adapters

## Why

An operator runs a service on Node.js or as a Scala Native program and keeps its rolling log
files in one directory, as on the JVM.

The pinned source has one file writer and one file system port for each target. The port of
the native target is `pkgs/logging-hosting-async/runtime/files.native.mbt`. Its ownership is
a lock of the operating system on the marker file. The port of the JavaScript target is
`files.js.mbt` with `adapters/node/index.ts`. Its ownership is the marker file, which an
exclusive create makes and the release deletes. The pinned requirement "Public rolling sink
selection" of `object-json-properties` says that tests decode rolling files "on native and
JS".

J1.18 ported the writer and the port. The writer runs on each target, but only the JVM has an
adapter for a real file system. On Scala.js and Scala Native the writer runs on the in-memory
file system of the tests, so a service there can write no log file. `FileIoContract` knows
only the ownership rule of the JVM adapter, and the scenarios about written files run only on
the JVM.

`logging-sinks` is the fifth capability of the Hosting & Core and Logging & Sinks parity
campaign. This change is its third slice. It follows the evidence rule for `ported` in
`PORTING.md`.

## User Journey

```mermaid
journey
    title J1.19 — Write rolled files on Node.js and Scala Native
    section Write files on Node.js
      Get a file system port from one call: 5: Operator
      Refuse a second writer through the marker file: 5: Operator
      Read one error text in a runtime with no file system: 4: Operator
    section Write files on Scala Native
      Get a file system port from one call: 5: Operator
      Refuse a second writer through a lock of the operating system: 5: Operator
      Start again after a crash that left the marker: 5: Operator
    section Trust the adapter
      Follow no link for a log file: 5: Operator
      Read the bytes that a partial write left: 4: Operator
    section Rely on parity
      Run one contract for the two ownership rules: 5: Maintainer
      Run the rolling file scenarios on JVM, Node.js and Scala Native: 5: Maintainer
```

Stable step keys: `@j1.files-node`, `@j1.files-native`, `@j1.files-contract`,
`@j1.files-deliver`.

## What Changes

- **`moon-lander-logging`** (Scala.js): `NodeFiles.fileIo()` gives a `FileIo[LogDirectory]` on
  the module `fs` of Node.js. The source is in the platform directory `.js` of the module.
- **`moon-lander-logging`** (Scala Native): `NativeFiles.fileIo()` gives a
  `FileIo[LogDirectory]` on POSIX calls. The source is in the platform directory `.native`,
  with one C source for `O_NOFOLLOW`, `flock(2)` and `readdir(3)`.
- **`moon-lander-logging`** (shared): `Utf8.encode` writes UTF-8 with U+FFFD for half of a
  surrogate pair, for the two new adapters. A failed release leaves a handle for a close
  retry. It cannot authorize writes. These additions use no `java.io` or `java.nio`; the older shared `Session.scala` has
  a `java.nio.charset.StandardCharsets` call.
- **`moon-lander-logging-tck`:** `FileIoContract[P]` takes the ownership rule of its adapter,
  `OwnershipRule.Lock` or `OwnershipRule.Marker`. No leaf of the lock rule is weaker than
  before. `RealFiles[P]` holds the adapter and the second way to its directories.
- **`moon-lander-logging-tck`:** `FileDeliveryContract[P]` is a second reusable suite. It
  writes through `Session` and `FileOutput.destination` on a real directory with a controlled
  clock, and covers the written-file scenarios listed in `PORTING.md`. Other suites cover injected
  session failures. No test kills a process.
- **Tests:** the JVM adapter (`moon-lander`), the Node.js adapter and the Scala Native adapter
  each run the two suites in a temporary directory, and each has leaves for its own rules.
- **Records:** the local specification gains R350 to R353. `PORTING.md` lists each pinned
  function of the two pinned adapters, each check of the JVM adapter with its state in the
  two new adapters, the Scala additions and what no test covers.
- **Status:** `openspec/port.yaml` keeps `logging-sinks` at `partial`. It sets
  `object-json-properties` to `ported` when the rolling file scenarios have passed on each
  target, and the design states the check of each rule.

The JVM adapter releases each handle once, even after a close error. A second JVM probes
the lock in the regression test. The existing `file_writer.feature` covers the operator's view.
The view of an operator on Node.js or Scala Native is the two suites of the TCK, which run on
each target.

## Out of Scope

- A file destination that a host program on Node.js or Scala Native reads from a
  configuration file. A caller builds the destination with `FileOutput.destination` and the
  adapter of its target.
- Scala Native on Windows. The adapter refuses each step there with one error text.
- A file system port for a browser. A browser has no file system, and each step of the Node.js
  adapter fails there with one error text.
- Competing Node.js or Native processes and a writer that the operating system kills.
  The Native tests take the lock from a second open file of the test process.
- The typed failure of the session report, the console sink and the text formats.
- `scripts/qualification/`, which stays manual-only.

## Capabilities

### New Capabilities

- None.

### Modified Capabilities

- `logging-sinks`: adds R350 for the Node.js adapter, R351 for the Scala Native adapter, R352
  for the contract with the two ownership rules and R353 for the rolling file scenarios on
  each target. R348 clarifies retries after a release error.
- `object-json-properties`: R336 gains one scenario for the run of its file scenarios on each
  target.

## Tracking

Source: `pkgs/logging-hosting-async/runtime/files.native.mbt`, `files.js.mbt`,
`adapters/node/index.ts`, `ownership_wbtest.mbt`, `destinations.mbt` and `moon.pkg`, the
requirements "Combined time and size rolling", "Exclusive ownership and restart behavior",
"Retention touches only the owned file set" and "End of the ownership" of
`openspec/specs/logging-sinks/spec.md`, and the requirement "Public rolling sink selection"
of `openspec/specs/object-json-properties/spec.md`, in `moonrockz/moon-lander` at
`1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`, the revision pinned in `PORTING.md`. Requirement
numbers continue the campaign range after R344 to R349 of `port-file-writer`.

## Impact

- **`moon-lander-logging`** (Scala.js): the new `NodeFiles.scala` and its test. No new
  dependency, and no `import` of a Node.js module in the linked code.
- **`moon-lander-logging`** (Scala Native): the new `NativeFiles.scala`, the C source
  `moonrockz_lander_files.c` and their test. No new dependency, because the POSIX bindings are part of
  Scala Native.
- **`moon-lander-logging`** (shared): `Utf8` in `TextEncoding.scala` and `Refused` in
  `FileWriter.scala`, both private to the logging package.
- **`moon-lander-logging-tck`**: `RealFiles.scala`, `FileDeliveryContract.scala`, the changed
  `FileIoContract.scala`, and the test classes of Node.js and Scala Native. The module now
  names `ujson` as a dependency, for the JSON Lines records that the delivery suite decodes.
- **`moon-lander`** (JVM): `JvmFileIoTest` reads its second way from `JvmRealFiles`, and
  `JvmFileDeliveryContractTest` is new. `JvmLogging.scala` does not change.
- **API changes:** `NodeFiles.fileIo()`, `NodeFiles.unavailable`, `NativeFiles.fileIo()` and
  `NativeFiles.unsupported` are new. `FileIoContract` has the new abstract member `ownership`.
- **Docs:** `PORTING.md`, `openspec/port.yaml`, `website/docs/journeys/file-writer.md`,
  `website/docs/journeys/observe.md`, `website/docs/journeys/roadmap.md`,
  `website/docs/architecture/testing-and-tcks.md`.
