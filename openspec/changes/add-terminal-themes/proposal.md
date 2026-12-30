# Let callers theme terminal tables

## Why

A task plan and a toolchain report need consistent, customizable styling. Today the driver owns the palette and the table owns its spacing.

## What Changes

```mermaid
journey
  title Read a themed tool report
  section Report
    JT.choose Supply a custom theme: 4: Developer
    JT.read Inspect status and rows: 5: Operator
    JT.adjust Override a preset: 5: Operator
```

- Add typed styles, scoped themes, configurable table geometry and domain-based cell styling.
- Share presentation between standalone reports, interactive lists and editable grids. Let demo users load TOML overrides.

## Capabilities

### New Capabilities

- `terminal-themes` covers presentation and configuration of terminal reports.

### Modified Capabilities

None.

## Impact

Portable tui layout and tests, JVM terminal encoding, demo, acceptance and guides. Only the demo needs the config module. General Unicode text layout and terminal color negotiation are out of scope.

The `tuiJVM`, `tuiJS` and `tuiNative` targets remain free of I/O and new dependencies. The JVM modules `tuiTerminal`, `tuiDemo` and `acceptance` exercise the host. The demo reuses `configJVM`. No new Kyo dependencies or upstream port claim.
