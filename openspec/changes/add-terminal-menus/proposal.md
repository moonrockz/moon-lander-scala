# Choose a command from a terminal menu

## Why

Operators need to discover commands for the current pane without memorizing shortcuts or losing the active selection.

## What Changes

```mermaid
journey
  title Discover a command
  section Act
    JM.open Open the bar: 5: Operator
    JM.navigate Browse groups and submenus: 5: Operator
    JM.choose Run a command or return: 5: Operator
```

Provide a keyboard menu bar and anchored dropdowns. Mouse handling, real file operations and desktop menu integration are out of scope.

## Capabilities

### New Capabilities

- terminal-menus

## Impact

Pure tuiJVM, tuiJS and tuiNative. JVM tuiTerminal adds F9 decoding. JVM tuiDemo and acceptance exercise menus on the two-pane screen. No new Kyo dependencies, adapter or port claim.
