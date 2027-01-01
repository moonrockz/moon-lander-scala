# Design

## REP-1. One phase and not a set of flags

Upstream has `closed` and `drain_timed_out`, and a check that refuses a timeout of an open session.
`SessionPhase` has one case for each state that can be, so no check is necessary. `Overdue` is for the
result of a `drain` only: the session itself goes on.

## REP-2. Abort stops, Emit warns

A step of a destination has the type `Unit < (Async & Abort[SinkFault] & Emit[SinkFault])`. The
effect says what a fault does, so a destination has no second function for maintenance, and a fault
cannot be given twice. The text of a warning stays with its operation and its file.

**Rejected:** a result with a list of warnings. A custom destination would build it for each record,
and a raised exception would lose the warnings before it.

## REP-3. The first failure stays

A destination stops one time. A later fault, such as a close after a failed write, is the latest
warning. Upstream puts the release of the ownership in the same place.

An abort ends a step, and the release comes after a failed close of the file. So a close gives each
fault with `Emit` in its order, and `CloseFile` stops the destination there, as upstream.

## REP-4. Counts stay in three parts

Upstream adds the abandoned records to `undelivered`. Scala keeps `lost` and `unsettled` apart,
because nobody knows whether an abandoned write came to its end.

## REP-5. A host does not print error texts

An error text can hold a value of the program. A host prints a fixed text and a code, and gives the
report to the complete function of the program.
