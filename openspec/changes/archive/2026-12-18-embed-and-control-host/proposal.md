# Proposal

## Why

A desktop application or parent CLI needs to stop its child host without exiting the parent or taking over its signal handlers. Today the Scala worker owns the process and the public runner cannot distinguish an owner closing a window from the application requesting its own shutdown.

## What Changes

- Give an owner a per-run control through a public hook. Preserve an embedder stop as a distinct first cause, with an optional checked exit code.
- Let the owner supply a synchronous typed signal reader. Support both an idle command waiting for work and a busy callback that cannot yield.
- Return the real outcome and report the selected exit code once after cleanup and bounded log close. Distinguish confirmed delivery from work still unsettled at timeout. Leave the decision to exit to the caller.
- **BREAKING** Adding `Embedder` to `StopReason` requires callers with exhaustive matches to cover it. Existing one-shot and standalone worker calls retain their defaults.

### J1.7 — Embed and control a host

```mermaid
journey
    title Close a hosted application from its owner
    section Attach
      j1.attach Capture a run control from a hook: 5: Developer
      j1.probe Supply a parent signal reader: 4: Developer
    section Operate
      j1.poll Check for cancellation in a callback: 5: Owner
      j1.close Close a running child: 5: Owner
    section Finish
      j1.complete Receive the result after logging closes: 5: Owner
      j1.reuse Launch a fresh child in the same process: 5: Owner
```

Out of scope are a GUI toolkit, browser integration (J1.8), a new OS signal backend, MoonBit Wasm drivers, a child-process manager and an application result schema. This journey exercises a real Node worker with a parent-owned flag. It makes no new native OS signal claim.

## Capabilities

### New Capabilities

- `enclosing-host-controls` covers the owner's control, typed polling, signal ownership, protected completion and per-run isolation.

### Modified Capabilities

None. The new capability builds on host-lifecycle R35–R42 and logging-sinks R32 and R34. It preserves their existing paths.

## Tracking

J1.7 follows the local J1.6 hosted runner. The source is [enclosing-host-controls](https://github.com/moonrockz/moon-lander/blob/1b9e87dd62a36c3e6bf9245c921b497106ef0ee7/openspec/specs/enclosing-host-controls/spec.md) at the PORTING.md pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Compare the corresponding host lifecycle and console fixtures independently.

## Impact

- `hosting` and `hostingTck` on JVM, Scala.js and Scala Native own the controls, execution and public contract suite. Use the existing Kyo core and test dependencies. Keep Node APIs in JS tests.
- `logging` and `loggingTck` on JVM, Scala.js and Scala Native supply and verify the bounded close snapshot used by the configured adapter. Preserve public session and sink contracts.
- `lander` and `acceptance` on JVM provide a returning configured launcher, the parent example, Cucumber-Scala scenarios and process regressions. Reuse current logging and configuration. Keep pure domain modules free of I/O. No new runtime dependency is planned. Use the build's `kyo(...)` helper for any necessary Kyo dependency.
- Update the Docusaurus guide, roadmap, terminology and port manifest with the evidence obtained. Keep the shared 33-case kit unchanged.
