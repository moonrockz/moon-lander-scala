# Complete the logging sinks scenarios

## Why

A person who reads the specification of the log could not find 40 of the 59 pinned scenarios of
`logging-sinks` by name. Some had no test, and others had one under a different name. So nobody could
tell from the record what was proven. Two scenarios also needed something that Scala did not have: an error that
names the refused value, and file destinations in settings that a program writes itself.

## User Journey

```mermaid
journey
    title J1.28 — Trust the log of a program
    section Set it up
      Get the value and the rule for a wrong limit or name: 5: Developer
      Put two files into the settings and hear of a shared file set: 5: Developer
    section Run it
      Keep the order and the time of each record behind a slow output: 5: Developer
      Lose one destination and keep the other ones: 5: Operator
    section Stop it
      Close two times and read one report: 5: Developer
```

Stable step keys: `@j1.log-settings`, `@j1.log-session`, `@j1.log-records` and `@j1.log-targets`.

## What Changes

- **`moon-lander-logging`**: each `LimitError` has the refused value, `SinkName.parse` fails with a
  `SinkNameError`, and `LoggingSettings.withFiles` takes file destinations.
- **Tests**: `SessionParityTest`, `SinkSettingsParityTest`, `RecordFormatParityTest` and `TargetParityTest`
  have the missing scenarios and the rows of the pinned tests.
- **Browser**: a scenario that formats events in a page and uses no console or file of a process.

## Out of Scope

- A split of `moon-lander-logging` into modules. The owner decides it.
- The cases of the shared kit.
