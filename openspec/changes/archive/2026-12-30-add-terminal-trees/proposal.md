# Render a terminal tree

## Why

Callers need to explain nested work in a report or a selectable control. The existing control only indents labels.

## What Changes

```mermaid
journey
  title Read a build plan
  section Inspect
    JR.plan Construct a finite tree: 5: Developer
    JR.read Follow prerequisites: 4: Operator
    JR.output Print or suppress the report: 5: Operator
```

Share typed nodes, optional styled details and themeable connectors between reports and interactive controls. Include a simulated plan. Graph traversal, identity, counting, provisioning and execution stay with callers.

## Capabilities

### New Capabilities

- `terminal-trees` describes the report and control.

### Modified Capabilities

None.

## Impact

The portable `tuiJVM`, `tuiJS` and `tuiNative` projects stay pure. The JVM `tuiDemo` uses the existing `tuiTerminal` driver and `acceptance` covers the CLI. No new dependencies or port claim.
