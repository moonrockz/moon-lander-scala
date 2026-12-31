# Inspect work across terminal panes

## Why

Developers building a keyboard-driven workspace need to navigate a list and a long preview, narrow results and invoke contextual actions without losing their place.

## What Changes

```mermaid
journey
  title Inspect a change
  section Browse
    JW.focus Jump between panes and tabs: 5: Operator
    JW.find Filter items and edit a query: 4: Operator
    JW.read Inspect a patch: 5: Operator
    JW.act Apply a simulated action and resume: 5: Operator
```

Add composable workspace controls and a simulated review screen. Git operations, process execution, mouse tracking, a full text editor and general Unicode width handling are outside this keyboard workflow.

## Capabilities

### New Capabilities

- `terminal-workspaces` supports keyboard review.

### Modified Capabilities

None. Existing controls remain usable independently.

## Impact

The pure library (tuiJVM, tuiJS, tuiNative) keeps immutable state. JVM tuiTerminal decodes navigation keys, tuiDemo supplies data and acceptance drives the example. No new dependencies, upstream port claim or contract adapter.
