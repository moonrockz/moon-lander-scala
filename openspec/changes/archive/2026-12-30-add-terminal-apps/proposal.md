# Compose terminal applications

## Why

A dashboard that combines a task list, logs and actions should share input, layout and testing with the toolchain fixture. The progress driver currently owns the application model and clears the screen on every change.

## What Changes

```mermaid
journey
  title Inspect a running batch
  section Work
    JA.watch Follow changes: 4: Operator
    JA.focus Navigate controls: 5: Operator
    JA.act Run a command: 5: Operator
    JA.grid Review and annotate tasks: 5: Operator
```

- Add typed apps and composable views, responsive layout, incremental rendering, a widget kit and headless interaction tests.
- Support dashboard grids and an editable data grid with sorting, selection, column sizing and pinned columns. Task edits stay in memory.
- Keep the existing progress entry point. Leave mouse input, Unicode width, external task orchestration and new host backends out of scope.

## Capabilities

### New Capabilities

- `terminal-apps` covers reusable message-driven terminal applications.

### Modified Capabilities

None. This builds on the local terminal-progress slice and has no upstream port claim.

## Impact

Pure Scala `tui` on JVM, JS and Native. JVM `tuiTerminal` retains JLine and Kyo. JVM `tuiDemo` and `acceptance` exercise the public API. No new dependencies.
