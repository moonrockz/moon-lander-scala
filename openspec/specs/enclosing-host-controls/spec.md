# enclosing-host-controls Specification

## Purpose

Let a parent application run and stop a child host, retain ownership of process signals and receive a result after teardown and bounded log close. These controls extend the hosted path on JVM, Scala.js and Scala Native. R360 to R371 hold the 12 requirements and 27 scenarios of the pinned specification. The configured JVM adapter also owns the selected logging session.

## Requirements

### Requirement: R43 Give the enclosing owner a run control

When a public hook or command exposes its run control, the owner SHALL be able to request shutdown synchronously with an optional checked exit code. The host SHALL preserve the first terminal reason, distinguish Embedder from Requested and Signal, and use the optional code of the first stop request, also when the work has ended before it. No other request SHALL supply or replace a code. Fault precedence from R42 SHALL still apply.

#### Scenario: @j1.attach @R43 Close a suspended child

- **WHEN** the owner captures a control through a public hook, waits for command admission and closes the child with code 7
- **THEN** the suspended command is cancelled, stop hooks and the immutable outcome observe Embedder, and the owner receives code 7 without exiting its process

#### Scenario: @j1.close @R43 No code is an intentional first choice

- **WHEN** the owner stops a successful child without a code and then repeats the request with code 9
- **THEN** with no other application code the result is Embedder and zero

#### Scenario: @j1.close @R43 Chronological application choice

- **WHEN** the enclosing entry sets application code 3 and the first stop request explicitly supplies 4
- **THEN** 4 is selected unless the application later sets another code
- **AND** a cleanup write of 5 selects 5 even if another stop request supplies 9

#### Scenario: @j1.close @R43 Older causes remain authoritative

- **WHEN** an application request or command failure precedes an owner stop during cleanup
- **THEN** the earlier Requested or Failed reason survives, a later request cannot replace the earlier request's code, and a failure still selects 1

### Requirement: R44 Release the child independently of its owner

When an embedder stops a run, the host SHALL follow the same startup admission, cancellation, release and deadline rules as R36–R40. Once shutdown begins, cancellation of the owner's wait SHALL NOT abandon work releases, reverse passes, Stopped, finalization or completion. The internal service deadline SHALL remain effective. A finished run SHALL reject further mutation through its controls and SHALL share no stop state with another run.

#### Scenario: @j1.close @R44 Owner closes during work

- **WHEN** A and B have started, the command and a sibling hold resources and the owner requests stop twice
- **THEN** both releases finish before Stopping and each of the three stop passes visits B then A exactly once

#### Scenario: @j1.close @R44 Enclosing cancellation during cleanup

- **WHEN** the owner cancels its wait during a gated work release or B's stop hook after requesting shutdown
- **THEN** the owning scope waits for release and the remaining passes, Stopped, finalization, completion and signal release in order
- **AND** if B's hook exceeds the service deadline, the host skips the remaining hooks, records timeout and still completes the final sequence once

#### Scenario: @j1.reuse @R44 Reuse the plan

- **WHEN** the owner starts a second child and sends a stop request through a handle retained from the first run
- **THEN** the second child continues until its own control is used and the first outcome remains unchanged

### Requirement: R45 Poll without a current task

When a parent supplies a reader, it SHALL expose a cheap synchronous non-raising read of Interrupt, Terminate or absence. The public context, lifetime control and read-only token SHALL expose the same synchronous stop-request observation, including current probe state, without yielding, requiring a current task or running teardown inline. Cancellation of an individual task SHALL NOT by itself fabricate a host stop.

#### Scenario: @j1.poll @R45 Real foreign callback

- **WHEN** a JavaScript timer callback polls an idle child, requests an ordinary application stop and polls again before yielding
- **THEN** all three views first return false and then true, without a current-task error, and the reason is Requested

#### Scenario: @j1.poll @R45 Synchronous parent signal

- **WHEN** a parent publishes Interrupt to a running Node worker whose synchronous command polls its token without yielding
- **THEN** the poll observes the signal, stop hooks observe Signal(Interrupt) and the public runner selects 0

#### Scenario: @j1.poll @R45 Independent task cancellation

- **WHEN** a single subordinate task is cancelled while the host has no stop request
- **THEN** cancellation still interrupts that task and its cancellation alone leaves the host token clear

### Requirement: R46 Retain signals under one owner

When an external reader is supplied, the enclosing owner SHALL retain exclusive responsibility for OS listeners and escalation. The host SHALL observe the reader before first admission, at cooperative checks, while work is suspended and until the outcome of the run is made. It SHALL retain the first observed signal per run across empty, repeated or changed reads, and a signal SHALL NOT change the selected code. In standalone mode the worker SHALL preserve R41, including second-signal escalation.

#### Scenario: @j1.probe @R46 Pending signal

- **WHEN** the first read returns Terminate and all later reads return absence
- **THEN** no service hook or command runs, no Started event occurs, and the outcome records Signal(Terminate) with code 0

#### Scenario: @j1.probe @R46 No competing listeners

- **WHEN** a suspended command's external reader changes from absence to Interrupt, repeats Interrupt and then returns Terminate
- **THEN** the command is woken, the host performs one graceful shutdown with code 0 and it installs or removes no OS handler

#### Scenario: @j1.close @R46 A late signal changes only status

- **WHEN** an owner stop precedes the first observed Terminate during cleanup
- **THEN** Embedder remains the reason, the outcome records Terminate and the selected code is 0

#### Scenario: @j1.reuse @R46 Independent runs

- **WHEN** two runs use the same reader that returns Interrupt once to the first run and then remains empty
- **THEN** the second run inherits no signal or escalation state

### Requirement: R47 Complete after cleanup and delivery

When a run returns an outcome, the launcher SHALL invoke any supplied completion callback once after reports and finalization, before return or exit. It SHALL pass the actual outcome and typed code selected at entry. The finalizer SHALL receive the current code. The configured launcher SHALL stop log admission and await bounded close, including after timeout or earlier close. No application result format SHALL be required.

#### Scenario: @j1.complete @R47 Completion matrix

- **WHEN** a run ends by successful command, command usage or binding failure, failed startup, pending signal, owner stop or shutdown timeout
- **THEN** after the applicable cleanup and reports the owner sees one completion with the true reason, ordered faults and selected code, without forcing skipped work to run

#### Scenario: @j1.complete @R47 Session closed before reporting

- **WHEN** an earlier service already closed logging or delivery failed while draining an otherwise successful run
- **THEN** completion sees admission closed with no duplicate delivery, and a delivery failure selects 1

#### Scenario: @j1.complete @R47 Bounded log close

- **WHEN** an in-flight write with a queued record or the destination close itself remains blocked at the logging deadline
- **THEN** completion observes a timed-out close snapshot with confirmed writes, known losses and unsettled deliveries distinguished per selected destination
- **AND** a timeout turns success into 1 without claiming physical closure, retrying close, or changing the snapshot on later release

#### Scenario: @j1.complete @R47 Returned preflight outcomes

- **WHEN** the configured entry returns help, rejects invalid arguments or cannot bind its configuration
- **THEN** help produces Requested with code 0, usage and configuration errors produce StartFailed with code 2, and each reaches finalization and completion once without opening logs, invoking a service or forcing a command
- **AND** a pending external signal changes neither the code nor the preflight reason

#### Scenario: @j1.complete @R47 No hosted outcome

- **WHEN** a construction or installation exception escapes before the launcher obtains an outcome
- **THEN** acquired resources are released, the original return or error path is preserved and no callback is fabricated

### Requirement: R48 Protect final reporting and select the final code

While finalizing and reporting a returned outcome, the launcher SHALL protect both operations from enclosing cancellation and await them in order. If the callback fails, the launcher SHALL change only a successful status to 1 and SHALL NOT retry. A signal that becomes visible during either operation SHALL NOT be read, and SHALL NOT change the selected code, the returned outcome or a snapshot already supplied to a callback. Omitted callbacks SHALL preserve existing output and status.

#### Scenario: @j1.complete @R48 Custom finalizer

- **WHEN** a successful finalizer returns 7 after a successful run or an Interrupt
- **THEN** completion observes 7 in both cases and the original outcome remains unchanged
- **AND** if the finalizer raises instead, completion still runs and observes 1 in both cases

#### Scenario: @j1.complete @R48 Reporter failure

- **WHEN** the reporter fails with entry code 0, 2 or 7, or with entry code 0 after an Interrupt
- **THEN** the respective final codes are 1, 2, 7 and 1 and each reporter runs once

#### Scenario: @j1.complete @R48 Signal during finalization

- **WHEN** the owner cancels its wait during a gated drain on a successful run and Terminate becomes visible before completion begins
- **THEN** the drain and callback finish once, the callback receives 0, the final code is 0 and the next read of the owner still gives Terminate

#### Scenario: @j1.complete @R48 Signal during completion

- **WHEN** completion begins with 0, the owner cancels its wait and Terminate first becomes visible inside the gated callback
- **THEN** the callback finishes once with its original snapshot of 0 and the final code is 0

#### Scenario: @j1.reuse @R48 Unchanged consumers

- **WHEN** existing one-shot and standalone worker callers omit the new controls
- **THEN** their output, cleanup and default signal behavior remain unchanged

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

A signal probe SHALL give a `SignalKind` or no value in one synchronous read. A `SignalKind` SHALL be Interrupt, Terminate or Quit, and SHALL name the status of a process that a second signal ends at once: 130, 143 or 131. The read SHALL be cheap and SHALL NOT raise.

#### Scenario: @j1.probe @R362 Read an enclosing flag

- **WHEN** the flag of the owner goes from no signal to Terminate and then to Interrupt
- **THEN** the reads of the public probe give no value, Terminate and Interrupt as typed values

### Requirement: R363 External console reader

A run SHALL accept a typed probe of its owner. It SHALL use the probe for its cancellation checks and for a late signal until its outcome is made, and SHALL NOT install a listener or a handler of its own.

#### Scenario: @j1.poll @R363 Synchronous worker cancellation

- **WHEN** a Node.js worker runs a command that only polls, and its parent gets SIGINT and publishes Interrupt through shared memory
- **THEN** the command stops, each stopping hook reads Signal(Interrupt) and the selected code is 0

#### Scenario: @j1.poll @R363 Parent termination signal

- **WHEN** the parent of the same worker gets SIGTERM and publishes Terminate
- **THEN** each stopping hook reads Signal(Terminate) and the selected code is 0

#### Scenario: @j1.probe @R363 External ownership is retained

- **WHEN** the worker raises an error for each listener on a signal, and the parent compares its own listeners after the run
- **THEN** the run raises no error and the parent has exactly its own listeners

#### Scenario: @j1.poll @R363 A parent that publishes Quit (pinned test)

- **WHEN** the probe gives Quit to a command that only polls
- **THEN** the reason is Signal(Quit) and the selected code is 0

### Requirement: R364 Explicit signal ownership

`ProcessSignals.platform` SHALL take the signals of the process for one run, or refuse. The first signal SHALL ask for a graceful stop with its kind. A second one SHALL end the process at once with its own code. The release SHALL give back what was there before and ignore a late signal. With an external probe the owner SHALL keep the signals and the escalation, and repeated reads of one signal SHALL NOT count as new signals.

#### Scenario: @j1.probe @R364 Repeated external reads

- **WHEN** a command and three stop hooks each read the same external Interrupt 100 times
- **THEN** there is one graceful stop, each stop hook runs once and the selected code is 0

#### Scenario: @j1.stop @R364 Existing default signal policy

- **WHEN** a process gets a second handled signal while a stop hook is slow
- **THEN** it ends at once with the code of the second signal, also when the two differ, and no later hook runs

#### Scenario: @j1.stop @R364 A first signal of the process (pinned test)

- **WHEN** a process with the services `a` and `b` gets one signal while its command waits
- **THEN** each stop hook runs once in reverse order with the reason of that signal, and the process ends with 0

#### Scenario: @j1.stop @R364 The signals of each platform (pinned test)

- **WHEN** a run takes the signals
- **THEN** Node.js has listeners for SIGINT, SIGTERM and SIGQUIT, or on Windows for SIGINT, SIGHUP and SIGBREAK, for Interrupt, Terminate and Quit in this order
- **AND** Scala Native has actions for SIGINT, SIGTERM and SIGQUIT, or on Windows a handler for Ctrl+C, the close of the console and Ctrl+Break in the same order
- **AND** the JVM has handlers for SIGINT and SIGTERM

#### Scenario: @j1.stop @R364 The close of a Windows console

- **WHEN** a Scala Native program on Windows has the signals and its console closes
- **THEN** the run gets Terminate, and its stop hooks run until the process ends or the time limit of Windows is over

#### Scenario: @j1.stop @R364 Other signals keep their action (pinned test)

- **WHEN** a Scala Native program has the signals and gets a hangup, or on Windows the event of a logoff or of a shutdown
- **THEN** the adapter leaves the action of that signal as it was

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
- **THEN** the reason is Signal(Interrupt), the outcome records Interrupt, the finalizer gets 0 and the selected code is 0

#### Scenario: @j1.reuse @R365 Each run keeps its own first signal (pinned test)

- **WHEN** a run observes Interrupt, the flag becomes empty, a second run starts and the flag becomes Terminate
- **THEN** the second run starts with no signal and ends with the reason Signal(Terminate) and the code 0, and the first keeps Interrupt

### Requirement: R366 Console finalization with external signals

A stop by an external signal SHALL keep the fault reports, the shutdown limit, the single finalizer, its protection from cancellation and the order of the exit codes. A signal SHALL NOT change the code that the finalizer gets or the code that it gives.

#### Scenario: @j1.complete @R366 Finalizer after worker stop

- **WHEN** an external Interrupt or Terminate stops a command, and the finalizer drains asynchronously and returns 7
- **THEN** the drain ends once after the cleanup of the services, the finalizer gets 0, and 7 is selected

#### Scenario: @j1.complete @R366 A finalizer gets the selected code and gives the final one (pinned test)

- **WHEN** the finalizer gets 2 and returns 7, gets 4 and returns it, gets 0 and fails, or gets 2 and raises
- **THEN** the selected codes are 7, 4, 1 and 2

### Requirement: R367 Portable public controls and runtime acceptance

The owner's stop request and the read of the probe SHALL work on the JVM, Scala.js and Scala Native. The tests SHALL include a real Node.js worker, real signals of a process on each target and a consumer in a package that sees no private name.

#### Scenario: @j1.reuse @R367 Public consumer evidence

- **WHEN** a package outside the framework closes a waiting child with 7, and then runs a polling child whose probe publishes Interrupt
- **THEN** the hooks and the outcomes have Embedder with 7 and Signal(Interrupt) with 0

### Requirement: R368 Foreign callbacks poll the shared stop request

The run context, its control and the token SHALL each have a synchronous `stopRequestedNow()`. It SHALL read the probe and the retained request with no current Kyo task, keep the first reason and SHALL NOT let a signal change the exit code. The cancellation of one task SHALL NOT make a stop request.

#### Scenario: @j1.poll @R368 A real JS callback reads an idle lifetime

- **WHEN** a callback with no Kyo task (a timer on Scala.js, a plain thread on the JVM and Scala Native) polls the three views before any request
- **THEN** each view gives false and the run completes with 0

#### Scenario: @j1.poll @R368 A foreign callback reads a retained request

- **WHEN** the callback requests a stop with 7 and then polls the three views
- **THEN** each view gives true, the reason is Requested and the selected code is 7

#### Scenario: @j1.poll @R368 A callback polls a parent signal without yielding

- **WHEN** the callback publishes Terminate to the probe and polls the three views in the same step
- **THEN** each view gives true, the reason is Signal(Terminate) and the selected code is 0

#### Scenario: @j1.poll @R368 A later signal preserves the first reason

- **WHEN** the callback requests a stop with 7, publishes Interrupt and polls again
- **THEN** the reason stays Requested, the application code stays 7 and the selected code is 7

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
- **THEN** no service hook and no command runs, the session has written its one record and is closed, and the callback gets 0 with the reason Signal(Interrupt) or Signal(Terminate)

#### Scenario: @j1.complete @R369 Completed or failed run

- **WHEN** a run with the services `telemetry` and `diagnostic` completes, has a command failure, has a usage failure, gets Terminate in the first start hook, or gets Interrupt in the command
- **THEN** the callback runs once after the cleanup with 0, 1, 2, 0 and 0, the numbers of start hooks are 2, 2, 2, 1 and 2, and the session is closed with each accepted record written

#### Scenario: @j1.complete @R369 Shutdown deadline

- **WHEN** the limit is 20 ms and the stop hook of `diagnostic` never ends
- **THEN** the session is drained and closed before the callback, which gets 1 with the reason Completed and the fault Timeout

### Requirement: R370 Completion preserves finalization and exit precedence

The callback SHALL run protected from cancellation after the finalization, and SHALL see a closed log session, also when a service closed it before. A callback that fails SHALL change only the code 0, to 1, and SHALL NOT run again. A signal during the callback SHALL NOT change the final code. The code that the callback gets SHALL be the one at its entry.

#### Scenario: @j1.complete @R370 Reporter raises

- **WHEN** the callback fails after a successful run or after a pending Interrupt or Terminate
- **THEN** the finalization has ended once, the callback ran once, and the final code is 1 in each case

#### Scenario: @j1.complete @R370 A callback that fails keeps each nonzero code (pinned test)

- **WHEN** the callback raises with the selected codes 0, 2, 130 and 143
- **THEN** the final codes are 1, 2, 130 and 143 and each callback ran once

#### Scenario: @j1.complete @R370 Already closed diagnostics

- **WHEN** the command closes the log session, or a diagnostic service closes it before the telemetry service stops
- **THEN** the close of the finalizer changes nothing, the destination was closed once, and the callback sees each accepted record written

#### Scenario: @j1.complete @R370 Late signal and cancellation

- **WHEN** the callback has started with 0, the task that waits for the run is cancelled and Terminate becomes visible
- **THEN** the callback ends once with its snapshot 0, the reason stays Completed and the final code is 0

#### Scenario: @j1.reuse @R370 Default and embedded consumers

- **WHEN** a run has no callback, with no signal, a pending Interrupt or a pending Terminate, and a plain run uses none of the new controls
- **THEN** the log records and the cleanup are as before, each code is 0, and the plain run completes with no fault

### Requirement: R371 Completion preserves pre-run and embedded contracts

An exception of the construction or of the signal installation, before a run has an outcome, SHALL keep its error path and its cleanup. A command that never suspends SHALL behave as before.

#### Scenario: @j1.complete @R371 No outcome exists

- **WHEN** the construction of the services or the installation of the signals raises
- **THEN** the same exception comes out, the log session is closed once with its record written, and no callback runs
