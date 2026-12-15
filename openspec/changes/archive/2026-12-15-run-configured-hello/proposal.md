# Proposal

## Why

A developer can validate a name and a timeout in Scala today, but cannot run the
[upstream first app](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/docs/getting-started/first-app.md).
The first J1 slice should let them change a greeting without rebuilding, see which
source won and distinguish a bad configuration from a failed command.

## What Changes

- Ship a runnable JVM example and a reusable, single-command Kyo host. With no
  file, `hello` prints `Hello, world!`. A TOML file can change the name to Grace.
  An environment variable can change it to Ada.
- Keep structured source and lifetime events separate from command output.
  Provide a safe diagnostic on failure and a shell-visible exit status.
- Exercise the same portable cases through Cucumber-Scala and MoonSpec. Document
  how to reproduce the journey from a clean checkout.

```mermaid
journey
    title J1.1 Run a configured greeting
    section Developer
      Run with defaults: 5: Developer
      Set a project greeting: 4: Developer
    section Operator
      Override the greeting: 5: Operator
      Inspect the source and exit: 4: Operator
      Fix a bad input and retry: 4: Operator
```

Stable steps are `j1.start`, `j1.file`, `j1.override`, `j1.observe` and
`j1.recover`, in diagram order.

## Capabilities

### New Capabilities

These are partial ports of `openspec/specs/<capability>` in
`moonrockz/moon-lander` at `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`,
the [pinned source](../../../PORTING.md).

- `configuration-core` covers defaults, one primary TOML file, prefixed
  environment values and the winning origin for declared text fields.
- `configuration-binding` covers typed text lookup and safe binding errors.
- `host-lifecycle` covers the command boundary, arguments, lifetime events,
  failure reporting and exit status.

### Modified Capabilities

None. Use the existing `AppName` as the source of the file name and prefix.

## Tracking

J1.1 is the first runnable step in J1. The change tasks track delivery locally.

## Impact

- `core` stays unchanged. New `config` and `hosting` modules and their
  `config-tck` and `hosting-tck` suites target JVM, Scala.js and Scala Native.
  Domain functions use immutable values and no I/O. Add Kyo dependencies through
  `kyo(...)` only where needed.
- JVM-only `lander` owns TOML decoding, process I/O and the runnable example.
  The existing JVM `acceptance` module binds journey scenarios. The opt-in
  MoonBit comparison checks the shared subset.
- Defer profiles, workspace discovery, additional formats, arbitrary value trees,
  hosted services, signal handling, general logging sinks and the full diagnostic
  model. The single-command host exposes structured events in this slice.
