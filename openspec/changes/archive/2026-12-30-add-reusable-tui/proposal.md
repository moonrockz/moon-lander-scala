# Optional terminal progress UI

## Why

Someone running a build or resolving tools needs to see what is still running and inspect a failure without searching a stream of redraws in CI logs.

## What Changes

```mermaid
journey
    title Watch work from a terminal
    section Progress
      JT.watch Follow updates: 4: Operator
      JT.inspect Inspect a failure: 5: Operator
      JT.exit Return to the shell: 5: Operator
```

- Share typed progress, selection and views across tool and task workflows.
- Provide a JVM driver and a simulated toolchain example. Exclude provisioning, task scheduling and integration with external factories.

## Capabilities

### New Capabilities

- `terminal-progress` covers interactive inspection and unattended output.

### Modified Capabilities

None. This is a Scala addition outside the upstream port.

## Impact

Pure `tui` targets JVM, JS and Native. Only `tuiTerminal` adds JLine and Kyo core on JVM. The unpublished JVM `tuiDemo` and JVM `acceptance` exercise the library. Existing consumers gain no dependencies.
