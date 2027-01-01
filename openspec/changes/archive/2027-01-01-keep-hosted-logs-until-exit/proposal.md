# Keep hosted logs until the process ends

## Why

An operator reads the log of a service to see why it stopped. The last lines matter most: the events of
the stop hooks and the fault of the run. On the JVM the configured host already kept its log session open
for them. A host on Node.js or Scala Native had no connection to a log session, so each program had to
write its own order of reports and close. Moon-Lander for MoonBit has a bridge for this
(`hosting/logging`) and acceptance programs that run it.

The programs showed a defect that `main` has today. When a shutdown limit interrupted a fiber in the moment
of a log event, the writer of the session never woke up again. Every later event was lost, and the close
waited for its whole time limit.

## User Journey

```mermaid
journey
    title J1.26 — Read why a hosted program stopped
    section Stop a program
      See the events of each stop hook in the log: 5: Operator
      See the fault of the run in the log and on standard error: 5: Operator
    section Lose a log file
      See on standard error which output failed and at which step: 5: Operator
      Get exit code 1 after a run that was fine otherwise: 5: Operator
    section Connect telemetry
      Close the log in a hook before the last telemetry goes out: 4: Developer
```

Stable step key: `@j1.hosted-logs`.

## What Changes

- **`moon-lander-hosting-logging`**, a new published module for the JVM, Scala.js and Scala Native:
  `LoggedHost` runs a host with a log session, `HostLog` holds the destinations and standard error, and
  `HostReports` has the texts for faults and deliveries.
- **`moon-lander`**: `ConfiguredHost` runs on `LoggedHost`. A failed delivery now also names the
  destination and the step on standard error. A fault that the host logs to a healthy console on
  standard error comes there one time and not two times.
- **`moon-lander-logging`**: an interrupted fiber no longer stops the writer of its session (R624).
  The session can also tell the host which destinations took a report. This is not public.
- **`modules/log-programs`**: 28 programs with a host, and tests that start them as processes.

## Out of Scope

- The six pinned tests that send a real signal to the process or load a configuration file. The
  configuration file needs a loader for Node.js and Scala Native.
