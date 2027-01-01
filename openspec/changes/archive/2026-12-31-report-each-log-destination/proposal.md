# Report each log destination

## Why

An operator whose log stopped needs to know which destination failed, at which step and why. The
report of a session had only the name of the destination and `Write`, `Close` or `Retention`. The
file name and the error text were in an exception that only the failure observer could read. A failed
deletion of an old file also made the delivery fail, so a program that wrote each record ended with
exit code 1. Moon-Lander for MoonBit keeps the two apart.

## User Journey

```mermaid
journey
    title J1.24 — Find out why a log stopped
    section Read the report
      See the destination, the step, the file and the error text: 5: Operator
      Count the written and the lost records of each destination: 5: Operator
    section Keep a good exit code
      Write each record although an old file cannot be deleted: 5: Operator
      See the failed deletion as a warning: 5: Operator
    section Write a destination
      Give a typed fault or a warning from a step: 5: Developer
```

Stable step key: `@j1.report`.

## What Changes

- **`moon-lander-logging`**: `Delivery` has a `SessionPhase` and one `DestinationReport` for each
  destination. `SinkFault` and `SinkFailure` have the operation, the subject and the error text.
- **Breaking**: `Destination` takes a `SinkTarget`. A step of it is an effect that can abort with a
  `SinkFault` or emit one as a warning, and `maintain` is gone. `Session.close` gives the final
  `Delivery`; `LogClose`, `closeSnapshot`, `Operation`, `FileFault`, `FileFaultException` and
  `ConsoleFaultException` are gone. The complete function of a configured host gets
  `Option[Delivery]`.
- **Breaking**: a failed retention step is a warning. It does not give exit code 1 any more.
- **`moon-lander`**: a host tells `Log maintenance failed` (`logging.maintenance`) for a warning.
- **Tests**: `DeliveryContract` has the report of a session.

## Out of Scope

- The pinned acceptance programs, which are the next part of `logging-sinks`.
- The error texts in the output of a host. They can hold values of the program.
