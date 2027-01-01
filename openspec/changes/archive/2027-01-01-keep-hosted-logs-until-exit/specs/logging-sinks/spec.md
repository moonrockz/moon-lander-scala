# Spec Delta

## ADDED Requirements

### Requirement: R620 The log of a host stays open until its faults are reported

On the JVM, on Node.js and on Scala Native a host with a log session SHALL keep the session open through the command, the stop hooks, its last event and the reports of its faults, and SHALL then close it once within the drain limit of the session. Each fault SHALL go through the logger, and also to standard error when no console of the session wrote it there. A failed delivery SHALL go to standard error and SHALL change only the exit code 0, to 1.

#### Scenario: @j1.hosted-logs @R620 Shutdown hook and final report are logged

- **WHEN** a program logs from each hook of two services and from its command to a console on standard output and to a file, and its command succeeds or fails with a usage error
- **THEN** the two outputs have each hook in order and, after the last hook, the line `command.usage Invalid command usage` of the failed one, the exit code is 0 or 2, and no writer owns the files

#### Scenario: @j1.hosted-logs @R620 Drain failure preserves the primary exit reason

- **WHEN** a destination fails, and the command succeeds or fails with a usage error
- **THEN** the exit code is 1 or 2, a healthy console has each event, and standard error ends with `Log delivery failed` and a line with the destination and the failed step, and has no error text of the destination

#### Scenario: @j1.hosted-logs @R620 Cancellation or timeout before service startup

- **WHEN** the configuration fails in the factory, a start hook fails, the stop hooks take longer than the shutdown limit, or the caller cancels the run
- **THEN** the session is closed once, its file has the events from before and the fault, if there is one, and the exit code of a run that was not cancelled is 2 for the configuration and 1 for the other faults

#### Scenario: @j1.hosted-logs @R620 a fault goes directly to standard error when the console there does not show it

- **WHEN** a command fails, and the session has no console, a console on standard output, a console whose filter refuses the event, a console that failed before, a console that fails for that line alone or beside one whose filter refuses it, or a hook closed the session
- **THEN** standard error has the fault one time, as it has with a healthy console on standard error

#### Scenario: @j1.hosted-logs @R620 standard error has JSON records only when a program asks for them

- **WHEN** a host with the direct format JSON Lines and a console on standard error has a command that fails
- **THEN** standard error has one JSON record and no line of the log

#### Scenario: @j1.hosted-logs @R620 a standard error that is stalled ends the wait of the host at its limit

- **WHEN** a command fails and a write to standard error does not end
- **THEN** the run ends after 1 second with the exit code 2

### Requirement: R621 The signals of a parent and the log of its child

A host with a log session SHALL take the signals that a parent reads and hands to it, and SHALL keep the first one as its stop reason through the close of the session, a failed delivery and the result. A fault after the close of the session SHALL go to standard error one time.

#### Scenario: @j1.hosted-logs @R621 Signal remains authoritative during finalization

- **WHEN** the reader of a parent gives Interrupt one time while the command reads the stop request without giving up its thread, and the log file can be made or not
- **THEN** the stop hook reads `Signal(Interrupt)`, and the exit code is 0 when each record is written and 1 when the file failed

#### Scenario: @j1.hosted-logs @R621 a fault after the close of the session goes to standard error

- **WHEN** a stop hook closes the session and a later stop hook fails
- **THEN** standard error has the fault one time, the file does not have it, and the exit code is 1

### Requirement: R622 A hook can close the log session of its host

A program SHALL be able to close the log session of its host in a hook, so that a later hook finds each accepted record written. Each close SHALL give the same report. An event after the close SHALL be rejected and counted. The host SHALL close the session also when that hook does not run, fails or runs out of time, and when the factory raises an exception or the caller cancels the run.

#### Scenario: @j1.hosted-logs @R622 Diagnostic drain precedes telemetry flush

- **WHEN** the stop hook of a diagnostic service closes the session two times, before the stop hook of the telemetry service that started first, after a normal end or after a signal
- **THEN** the two closes give one equal report, and the telemetry hook sees the phase `Closed` and each accepted record confirmed

#### Scenario: @j1.hosted-logs @R622 Records after hosted close

- **WHEN** a hook gives an event to the logger after the close
- **THEN** no output has the event, and the report counts one rejected event

#### Scenario: @j1.hosted-logs @R622 Cleanup cannot depend on a successful stop hook

- **WHEN** the start hook of the service that closes the session fails, a stop hook before it takes all the time, or its own stop hook runs out of time before the close
- **THEN** the host closes the session, the file has the events from before and the fault, the fault is one line on standard error, and the exit code is 1

#### Scenario: @j1.hosted-logs @R622 an exception of the factory closes the session and passes out without a result

- **WHEN** a factory writes an event and then raises an exception
- **THEN** the destination has the event and is closed, the caller gets the exception, and the completion function does not run

#### Scenario: @j1.hosted-logs @R622 a resource of the factory lives until the result is reported

- **WHEN** a factory opens a resource in the scope of the run
- **THEN** the resource is released after the close of the session and after the completion function

### Requirement: R623 The result of a hosted run comes after its log

A host with a log session SHALL give the outcome, the exit code and the final report of the session to a completion function one time, after the close of the session. This SHALL also happen for a signal before the start and for a start that failed. A completion function that fails SHALL change only the exit code 0, to 1. Without that function the host SHALL write nothing to standard output.

#### Scenario: @j1.hosted-logs @R623 completion reports a pending signal before any hook or command

- **WHEN** Interrupt or Terminate waits before the run starts
- **THEN** the completion function prints one record with the reason `signal`, the code 0, no hook and no command, after the file has the event of the factory

#### Scenario: @j1.hosted-logs @R623 completion retains real lifecycle outcomes and closes before reporting

- **WHEN** a run ends with a signal during its start or its command, with a clean end, with a failed command, with a failed configuration, with a shutdown that timed out or with a session that the command closed
- **THEN** the completion function prints one record with the reason, the code, and the number of started hooks and commands, and its report has the phase `Closed` and each accepted record confirmed

#### Scenario: @j1.hosted-logs @R623 a completion function that fails changes the code 0 to 1

- **WHEN** the completion function prints its record and then fails, after a clean end or after a signal
- **THEN** standard output has that one record and the exit code is 1

#### Scenario: @j1.hosted-logs @R623 omitting completion preserves empty stdout and final drain on early signals

- **WHEN** a program without a completion function gets a signal before its start
- **THEN** standard output is empty, the file has the event of the factory, and the exit code is 0

### Requirement: R624 An interrupted fiber does not stop the log

A session SHALL write each event that it accepted, also when the fiber that logged it is interrupted in the same moment, such as by a shutdown limit. Later events of other fibers SHALL be written too, and the close SHALL NOT wait for its time limit.

#### Scenario: @j1.hosted-logs @R624 a fiber that is interrupted while it logs does not stop the writer

- **WHEN** the writer of a session has no work, a fiber logs an event and is interrupted in the step that takes the event, and then another fiber logs an event and closes the session
- **THEN** the destination has the two events in order, and the phase of the report is `Closed`
