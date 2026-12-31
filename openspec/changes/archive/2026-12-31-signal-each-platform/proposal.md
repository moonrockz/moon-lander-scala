# Signal each platform

## Why

An operator stops a service with Ctrl-C or `SIGTERM` and wants the same result from a program
on Node.js, a Scala Native program and a JVM on any system: a clean stop with the code of the
signal, and a second signal that ends the process at once.

Before this change only the JVM worker on Linux took the signals of its process. A program on
Scala.js or Scala Native had to write its own listeners, and a JVM on macOS or Windows ended
with the default action. The pinned console drivers do this on native and JavaScript, and
they know a third signal, Quit.

`enclosing-host-controls` has 12 pinned requirements and 27 scenarios. The local tests
asserted 22 of them under other names, some on one target only. This change is the eighth
slice (J1.20) of the parity campaign and follows the rule for `ported` in `PORTING.md`.

## User Journey

```mermaid
journey
    title J1.20 — Stop a service with a signal on each platform
    section Stop a service
      Press Ctrl-C and read each stop hook in the log: 5: Operator
      Get 130, 143 or 131 as the exit code: 5: Operator
      Send a second signal when a stop hook hangs: 5: Operator
    section Own the signals
      Take the signals of the process with one value: 5: Developer
      Keep the listeners of the program and of a parent: 5: Developer
      Poll a stop from a callback with no Kyo task: 4: Developer
    section Rely on parity
      Run each pinned scenario on the JVM, Scala.js and Scala Native: 5: Maintainer
```

Stable step keys: `@j1.stop`, `@j1.probe`, `@j1.poll`, `@j1.close`, `@j1.reuse`,
`@j1.complete`.

## What Changes

- **`moon-lander-hosting`** (shared): `SignalKind.Quit` with the code 131. `SignalHold` is the
  one state of a hold on the signals.
- **`moon-lander-hosting`** (each target): `ProcessSignals.platform` is a `Signals` for the
  process. The JVM source moves from `moon-lander`, where it was private and named
  `WorkerSignals`. The Scala.js source uses the `process` of Node.js or Bun. The Scala Native
  source has one C file.
- **`moon-lander`**: the worker takes `ProcessSignals.platform`, so it handles signals on
  macOS and Windows too.
- **`moon-lander-hosting-tck`**: `EnclosingParityContract` has the scenarios that need no
  process and no log session. `CompletionTest` has the completion scenarios with a real log
  session, and `PublicControlsTest` is a consumer in a package of its own.
- **Tests**: child processes get real signals on Node.js, on Scala Native and on the JVM.
- **Records**: R360 to R371, the J1.20 section of `PORTING.md`, the note in
  `openspec/port.yaml`, and the guides. The status stays `partial` until Scala Native takes the
  console events of Windows.

## Out of Scope

- Scala Native on Windows. The adapter refuses the signals there.
- A configured launcher for Scala.js and Scala Native. It belongs to `host-lifecycle`.
- The Moonrun driver and its `Unidentified` signal, which exist only for MoonBit on Wasm.
