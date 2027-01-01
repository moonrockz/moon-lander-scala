# Design

## HLG-1. One order for each run

`LoggedHost` opens the session, builds the program, runs it, reports the faults, closes the session,
finalizes the code and gives the result to the completion function. `Reporting` already had these three
stages, so the host module did not change.

## HLG-2. The factory is an effect

A factory of the JVM launcher is a plain function. A plain function cannot write a log event without
unsafe code, and the pinned programs log in their factory. So the factory has the type
`Session => Child[S] < (Scope & Sync & Abort[Fault])`. It can log, open a resource for the run and refuse
to start. It cannot wait. Waiting belongs to a start hook, which a stop request can skip.

## HLG-3. Who shows a fault

The session gives a receipt for each report, which holds the destinations that took it. When a console on
standard error is one of them, the host waits for the close. If each such console lost a record, the host
writes the report itself. In each other case the host writes it at once. The receipt holds positions and not
only targets, because two consoles can write to standard error.

**Rejected:** the counts of the session before and after the report, as the pinned bridge has it. An event of another fiber at the same
time changes them too, and a report that a filter refused could then count as shown.

**Rejected:** writing each fault to standard error in any case. A program with the default console shows
each fault twice then, which the JVM launcher did.

## HLG-4. Safe texts

A report names the destination and the step, such as `file.host: create directory`. The error text
of a destination can hold a value of the program, so only the completion function gets it.

## HLG-5. A stalled standard error

One direct write has a limit of 1 second, as in the pinned bridge. Without it a pipe that nobody reads keeps the process.

## HLG-6. Taking an event and waking the writer are one step

The session takes the gate of its sleeping writer when it takes an event, and then opens the gate. These were two
steps of the fiber that logs. Kyo can interrupt a fiber between two steps, and then nobody had the gate any
more. Now one step does both.

**Rejected:** a mask against interrupts around the two steps. A log event is `Sync`, and the mask needs `Async`.
