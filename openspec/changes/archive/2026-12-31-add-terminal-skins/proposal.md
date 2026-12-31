# Skin an interactive terminal application

## Why

An operator needs to see which pane owns the keyboard and which rows are marked, even when the cursor moves or a dialog covers the pane.

## What Changes

```mermaid
journey
  title Review marked entries
  section Browse
    JSkin.paint Choose a skin: 5: Operator
    JSkin.mark Mark an entry and switch panes: 5: Operator
    JSkin.inspect Inspect a dialog and return: 5: Operator
```

Expose configurable semantic roles, frame glyphs, filled rectangles, keyboard hints and list states. Add a two-pane, in-memory demo and a user skin. File management, importing external skin formats, exact emulation and new terminal protocols are outside scope.

## Capabilities

### New Capabilities

- terminal-skins

## Impact

Pure tuiJVM, tuiJS and tuiNative, plus JVM tuiDemo and acceptance. Reuse the Kyo terminal and TOML reader. No new dependency or port parity claim.
