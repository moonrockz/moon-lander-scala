# Spec Delta

## ADDED Requirements

### Requirement: R360 Public embedder stop

A run control SHALL give the owner a synchronous stop request with an optional checked exit code. The request SHALL have the reason Embedder, cancel the active command and keep the first reason that ended the run. The outcome SHALL give its actual reason through a public typed value. The ordinary stop request SHALL stay compatible.

#### Scenario: @j1.close @R360 Embedder stops an active command

- **WHEN** the services `a` and `b` have started, the command waits, and the owner calls `stopFromEmbedder()` on a control from a public hook, then `requestStop` with 9 and `stopFromEmbedder()` again
- **THEN** the command is cancelled, both stopping hooks and the outcome have Embedder, there is no fault and the selected code is 0

#### Scenario: @j1.close @R360 Explicit embedder exit code

- **WHEN** the first request of the same run is `stopFromEmbedder` with 7
- **THEN** the selected code is 7 and the reason stays Embedder

#### Scenario: @j1.close @R360 First reason remains authoritative

- **WHEN** a command calls `requestStop()` and then `stopFromEmbedder()`, and a second run has a command that fails and an owner that calls `stopFromEmbedder()` in a stopping hook
- **THEN** the first run has Requested and 0, the second has Failed, one fault and 1, and its stop hooks run once each

### Requirement: R361 Embedder shutdown cleanup

A stop request of the owner SHALL use the ordered stop phases, their protection from cancellation and the shutdown limit. The started services SHALL stop once in reverse order. The request SHALL NOT make a signal reason and SHALL NOT change an outcome after the shutdown.

#### Scenario: @j1.close @R361 Reverse-order cleanup

- **WHEN** `a` and `b` have started, the owner stops the active command, and a finalizer of the command needs several turns
- **THEN** the finalizer ends first, and then `b.stopping`, `a.stopping`, `b.stop`, `a.stop`, `b.stopped` and `a.stopped` run once in this order

### Requirement: R362 Public typed signal read

A signal probe SHALL give a `SignalKind` or no value in one synchronous read. A `SignalKind` SHALL be Interrupt (130), Terminate (143) or Quit (131). The read SHALL be cheap and SHALL NOT raise.

#### Scenario: @j1.probe @R362 Read an enclosing flag

- **WHEN** the flag of the owner goes from no signal to Terminate and then to Interrupt
- **THEN** the reads of the public probe give no value, Terminate and Interrupt as typed values

### Requirement: R363 External console reader

A run SHALL accept a typed probe of its owner. It SHALL use the probe for its cancellation checks, for a late signal and for the code after finalization, and SHALL NOT install a listener or a handler of its own.

#### Scenario: @j1.poll @R363 Synchronous worker cancellation

- **WHEN** a Node.js worker runs a command that only polls, and its parent gets SIGINT and publishes Interrupt through shared memory
- **THEN** the command stops, each stopping hook reads Signal(Interrupt) and the selected code is 130

#### Scenario: @j1.poll @R363 Parent termination signal

- **WHEN** the parent of the same worker gets SIGTERM and publishes Terminate
- **THEN** each stopping hook reads Signal(Terminate) and the selected code is 143

#### Scenario: @j1.probe @R363 External ownership is retained

- **WHEN** the worker raises an error for each listener on a signal, and the parent compares its own listeners after the run
- **THEN** the run raises no error and the parent has exactly its own listeners

#### Scenario: @j1.poll @R363 A parent that publishes Quit (pinned test)

- **WHEN** the probe gives Quit to a command that only polls
- **THEN** the reason is Signal(Quit) and the selected code is 131

### Requirement: R364 Explicit signal ownership

`ProcessSignals.platform` SHALL take the signals of the process for one run, or refuse. The first signal SHALL ask for a graceful stop with its kind. A second one SHALL end the process at once with its own code. The release SHALL give back what was there before and ignore a late signal. With an external probe the owner SHALL keep the signals and the escalation, and repeated reads of one signal SHALL NOT count as new signals.

#### Scenario: @j1.probe @R364 Repeated external reads

- **WHEN** a command and three stop hooks each read the same external Interrupt 100 times
- **THEN** there is one graceful stop, each stop hook runs once and the selected code is 130

#### Scenario: @j1.stop @R364 Existing default signal policy

- **WHEN** a process gets a second handled signal while a stop hook is slow
- **THEN** it ends at once with the code of the second signal, also when the two differ, and no later hook runs

#### Scenario: @j1.stop @R364 A first signal of the process (pinned test)

- **WHEN** a process with the services `a` and `b` gets one signal while its command waits
- **THEN** each stop hook runs once in reverse order with the reason of that signal, and the process ends with 130, 143 or 131

#### Scenario: @j1.stop @R364 The signals of each platform (pinned test)

- **WHEN** a run takes the signals
- **THEN** Node.js has listeners for SIGINT, SIGTERM and SIGQUIT, or on Windows for SIGINT, SIGHUP and SIGBREAK, for Interrupt, Terminate and Quit in this order
- **AND** Scala Native has actions for SIGINT, SIGTERM and SIGQUIT, and the JVM has handlers for SIGINT and SIGTERM

#### Scenario: @j1.stop @R364 One owner

- **WHEN** a run asks for the signals while another run has them, or one of them is refused
- **THEN** it gets a refusal and changes nothing, and a run after the release can take them

#### Scenario: @j1.stop @R364 A signal at the edge of a hold

- **WHEN** a signal comes in the middle of an installation, or its handler starts in one run and goes on after the next run has the signals
- **THEN** the release still gives back everything that the installation took, and the late handler does nothing to the next run

#### Scenario: @j1.stop @R364 No process

- **WHEN** a Scala.js program in a runtime with no `process` asks for the signals
- **THEN** it gets a refusal

### Requirement: R365 Per-run signal retention

A run SHALL keep the first signal that it observed until its end, through shutdown and finalization. A later empty read SHALL NOT erase it, and a later change of the reader SHALL NOT make a second signal. Two runs SHALL have separate observations.

#### Scenario: @j1.probe @R365 Consumed signal stays authoritative

- **WHEN** the reader of the owner gives Interrupt once and then nothing
- **THEN** the reason is Signal(Interrupt), the finalizer gets 130 and the selected code is 130

#### Scenario: @j1.reuse @R365 Each run keeps its own first signal (pinned test)

- **WHEN** a run observes Interrupt, the flag becomes empty, a second run starts and the flag becomes Terminate
- **THEN** the second run starts with no signal and ends with 143, and the first keeps Interrupt

### Requirement: R366 Console finalization with external signals

A stop by an external signal SHALL keep the fault reports, the shutdown limit, the single finalizer, its protection from cancellation and the order of the exit codes. A signal that is visible during finalization SHALL take precedence over the code of the finalizer.

#### Scenario: @j1.complete @R366 Finalizer after worker stop

- **WHEN** an external Interrupt or Terminate stops a command, and the finalizer drains asynchronously and returns 7
- **THEN** the drain ends once after the cleanup of the services, the finalizer gets 130 or 143, and this code is selected

#### Scenario: @j1.complete @R366 A finalizer gets the selected code and gives the final one (pinned test)

- **WHEN** the finalizer gets 2 and returns 7, gets 4 and returns it, gets 0 and fails, or gets 2 and raises
- **THEN** the selected codes are 7, 4, 1 and 2

### Requirement: R367 Portable public controls and runtime acceptance

The owner's stop request and the read of the probe SHALL work on the JVM, Scala.js and Scala Native. The tests SHALL include a real Node.js worker, real signals of a process on each target and a consumer in a package that sees no private name.

#### Scenario: @j1.reuse @R367 Public consumer evidence

- **WHEN** a package outside the framework closes a waiting child with 7, and then runs a polling child whose probe publishes Interrupt
- **THEN** the hooks and the outcomes have Embedder with 7 and Signal(Interrupt) with 130

### Requirement: R368 Foreign callbacks poll the shared stop request

The run context, its control and the token SHALL each have a synchronous `stopRequestedNow()`. It SHALL read the probe and the retained request with no current Kyo task, keep the first reason and keep the exit code rules of signals. The cancellation of one task SHALL NOT make a stop request.

#### Scenario: @j1.poll @R368 A real JS callback reads an idle lifetime

- **WHEN** a callback with no Kyo task (a timer on Scala.js, a plain thread on the JVM and Scala Native) polls the three views before any request
- **THEN** each view gives false and the run completes with 0

#### Scenario: @j1.poll @R368 A foreign callback reads a retained request

- **WHEN** the callback requests a stop with 7 and then polls the three views
- **THEN** each view gives true, the reason is Requested and the selected code is 7

#### Scenario: @j1.poll @R368 A callback polls a parent signal without yielding

- **WHEN** the callback publishes Terminate to the probe and polls the three views in the same step
- **THEN** each view gives true, the reason is Signal(Terminate) and the selected code is 143

#### Scenario: @j1.poll @R368 A later signal preserves the first reason

- **WHEN** the callback requests a stop with 7, publishes Interrupt and polls again
- **THEN** the reason stays Requested, the application code stays 7 and the selected code is 130

#### Scenario: @j1.poll @R368 An embedded caller uses the same check

- **WHEN** a command that never suspends polls the three views, requests a stop with 7 and polls them again
- **THEN** the views give false three times and then true three times, with Requested and 7

#### Scenario: @j1.poll @R368 Task cancellation remains distinct

- **WHEN** one task of a command is cancelled and its finalizer polls the three views
- **THEN** the finalizer gets the cause of the cancellation, each view gives false and the run completes

### Requirement: R369 Optional application completion reporting

A run SHALL accept an optional asynchronous completion callback. For each returned outcome it SHALL call it once, after the fault reports and the finalization, with the actual outcome and the typed selected code. Without the callback nothing SHALL change. The framework SHALL NOT define a format for an application result and SHALL NOT force skipped work to run.

#### Scenario: @j1.complete @R369 Pending enclosing signal

- **WHEN** Interrupt or Terminate is pending before the first hook, and a log session has accepted `factory.accepted`
- **THEN** no service hook and no command runs, the session has written its one record and is closed, and the callback gets 130 or 143

#### Scenario: @j1.complete @R369 Completed or failed run

- **WHEN** a run with the services `telemetry` and `diagnostic` completes, has a command failure, has a usage failure, gets Terminate in the first start hook, or gets Interrupt in the command
- **THEN** the callback runs once after the cleanup with 0, 1, 2, 143 and 130, the numbers of start hooks are 2, 2, 2, 1 and 2, and the session is closed with each accepted record written

#### Scenario: @j1.complete @R369 Shutdown deadline

- **WHEN** the limit is 20 ms and the stop hook of `diagnostic` never ends
- **THEN** the session is drained and closed before the callback, which gets 1 with the reason Completed and the fault Timeout

### Requirement: R370 Completion preserves finalization and exit precedence

The callback SHALL run protected from cancellation after the finalization, and SHALL see a closed log session, also when a service closed it before. A callback that fails SHALL change only the code 0, to 1, and SHALL NOT run again. A signal during the callback SHALL take precedence at the end. The code that the callback gets SHALL be the one at its entry.

#### Scenario: @j1.complete @R370 Reporter raises

- **WHEN** the callback fails after a successful run or after a pending Interrupt or Terminate
- **THEN** the finalization has ended once, the callback ran once, and the final codes are 1, 130 and 143

#### Scenario: @j1.complete @R370 A callback that fails keeps each nonzero code (pinned test)

- **WHEN** the callback raises with the selected codes 0, 2, 130 and 143
- **THEN** the final codes are 1, 2, 130 and 143 and each callback ran once

#### Scenario: @j1.complete @R370 Already closed diagnostics

- **WHEN** the command closes the log session, or a diagnostic service closes it before the telemetry service stops
- **THEN** the close of the finalizer changes nothing, the destination was closed once, and the callback sees each accepted record written

#### Scenario: @j1.complete @R370 Late signal and cancellation

- **WHEN** the callback has started with 0, the task that waits for the run is cancelled and Terminate becomes visible
- **THEN** the callback ends once with its snapshot 0, the reason stays Completed and the final code is 143

#### Scenario: @j1.reuse @R370 Default and embedded consumers

- **WHEN** a run has no callback, with no signal, a pending Interrupt or a pending Terminate, and a plain run uses none of the new controls
- **THEN** the log records, the cleanup and the codes 0, 130 and 143 are as before, and the plain run completes with no fault

### Requirement: R371 Completion preserves pre-run and embedded contracts

An exception of the construction or of the signal installation, before a run has an outcome, SHALL keep its error path and its cleanup. A command that never suspends SHALL behave as before.

#### Scenario: @j1.complete @R371 No outcome exists

- **WHEN** the construction of the services or the installation of the signals raises
- **THEN** the same exception comes out, the log session is closed once with its record written, and no callback runs
