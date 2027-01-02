# Design

## HLC-1. The progress of a run is one value

The reason of a run, the choice of the first stop request and the end of the work were separate facts, with a flag
for the order of the exit codes. `Progress` is now `Running`, `Ended(reason)` or `Asked(reason)`. Only the step to
`Asked` takes a code from a request, and it can happen after `Ended`, where the older reason stays. A signal keeps
its reason and takes the place of the first request, so a later request gives no code.

**Rejected:** the flag `chronological`. It made two rules for one question, one for each entry.

## HLC-2. A text that a program chose to show

`HostedCommandError.Failed` and `Usage` take an `Option[PublicText]`. The type says that the program chose the text
for people. An exception gives none, because its message can hold a secret, and the fault says only what failed.

**Rejected:** the message of each exception, as in the source. The rule of this repository is that a failure shows
no source value and no raw exception.

## HLC-3. The kind of an error decides the code, and not its place

A usage or configuration error gives 2 from the command and from each hook. One function turns the failure of a step
into a `Fault`, so no caller can choose another code.

## HLC-4. An error has the input and a rule

`ServiceNameError` is a pair of the input and a `ServiceNameRule`, as `AppNameError` is. `RegistrationError` is either
such an error or a duplicate with both names. `Fault.Timeout` has the limit that ended. A rule about a character has a
`CodePoint` of the core and not a number, because a number outside Unicode has no text for the message.

## HLC-5. A test says what one step does

`Steps` makes services whose hooks write their names, and a test replies only to the steps that it is about. The
same suite runs against `ServicePlan.run` and the enclosed entry. Time passes when the test moves the clock. A
property test compares each run with a model that shares no code with the host.

## HLC-6. Signals give no code

The owner decided in J3.4 that a signal is a reason and never a code. The local scenarios keep the source names and
say what Scala does.
