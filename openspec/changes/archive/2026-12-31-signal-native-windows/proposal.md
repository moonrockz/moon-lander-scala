# Signal Scala Native on Windows

## Why

An operator who stops a Scala Native service on Windows with Ctrl+C wants the result that the
other targets give: the stop hooks run, and the process ends with the code of the signal.

J1.20 left this open. The adapter refused the signals on Windows, because no Scala Native program
of this repository had been linked there. The pinned native driver handles three console events of
Windows. The owner chose to close the gap and not to accept it.

## User Journey

```mermaid
journey
    title J1.21 — Stop a Scala Native service on Windows
    section Stop a service
      Press Ctrl+C and read each stop hook in the log: 5: Operator
      Close the console and keep the work of the stop hooks: 4: Operator
      Press Ctrl+C again when a stop hook hangs: 5: Operator
    section Rely on parity
      Run the Scala Native tests on Windows: 5: Contributor
      Run them for a pull request with one label: 5: Maintainer
```

Stable step key: `@j1.stop`.

## What Changes

- **`moon-lander-hosting`** (Scala Native): `ProcessSignals.platform` takes Ctrl+C as Interrupt,
  the close of the console as Terminate and Ctrl+Break as Quit. The C file has one state for both
  platforms.
- **Build**: Scala Native programs link on Windows as x64 programs. A small C file gives Kyo the
  one POSIX function that its scheduler calls there.
- **CI**: the label `ci:windows-native` runs the Scala Native projects that link on Windows.
- **Records**: two scenarios of R364, the J1.21 section of `PORTING.md`, `ported` for
  `enclosing-host-controls` in `openspec/port.yaml`, and the guides.

## Out of Scope

- `NativeFiles` on Windows. `loggingNative` and `loggingTckNative` need POSIX file calls.
- Scala Native programs for Windows on ARM64. The pinned Scala Native 0.5.12 has no support for
  them. They run there as x64 programs.
