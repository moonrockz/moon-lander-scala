# Spec Delta

## Purpose

Let a parent application run and stop a child host, retain ownership of process signals and receive a result after resources have closed. These controls extend the hosted path on JVM, Scala.js and Scala Native. The configured JVM adapter also owns the selected logging session.

## ADDED Requirements

### Requirement: R43 Give the enclosing owner a run control

When a public hook or command exposes its run control, the owner SHALL be able to request shutdown synchronously with an optional checked exit code. The host SHALL preserve the first terminal reason, distinguish Embedder from Requested and Signal, and use the first stop request's optional code without allowing another request to supply or replace it. Signal and fault precedence from R42 SHALL still apply.

#### Scenario: @j1.attach @R43 Close a suspended child

- **WHEN** the owner captures a control through a public hook, waits for command admission and closes the child with code 7
- **THEN** the suspended command is cancelled, stop hooks and the immutable outcome observe Embedder, and the owner receives code 7 without exiting its process

#### Scenario: @j1.close @R43 No code is an intentional first choice

- **WHEN** the owner stops a successful child without a code and then repeats the request with code 9
- **THEN** with no other application code the result is Embedder and zero

#### Scenario: @j1.close @R43 Older causes remain authoritative

- **WHEN** an application request or command failure precedes an owner stop during cleanup
- **THEN** the earlier Requested or Failed reason survives, a later request cannot replace the earlier request's code, and a failure still selects 1

### Requirement: R44 Release the child independently of its owner

When an embedder stops a run, the host SHALL follow the same startup admission, cancellation, release and deadline rules as R36–R40. A finished run SHALL reject further mutation through its controls and SHALL share no stop state with another run.

#### Scenario: @j1.close @R44 Owner closes during work

- **WHEN** A and B have started, the command and a sibling hold resources and the owner requests stop twice
- **THEN** both releases finish before Stopping and each of the three stop passes visits B then A exactly once

#### Scenario: @j1.reuse @R44 Reuse the plan

- **WHEN** the owner closes a second child using a handle retained from the first run
- **THEN** the second child continues until its own control is used and the first outcome remains unchanged

### Requirement: R45 Poll without a current task

When a parent supplies a reader, it SHALL expose a cheap synchronous non-raising read of Interrupt, Terminate or absence. The public context, lifetime control and read-only token SHALL expose the same synchronous stop-request observation, including current probe state, without yielding, requiring a current task or running teardown inline. Cancellation of an individual task SHALL NOT by itself fabricate a host stop.

#### Scenario: @j1.poll @R45 Real foreign callback

- **WHEN** a JavaScript timer callback polls an idle child, requests an ordinary application stop and polls again before yielding
- **THEN** all three views first return false and then true, without a current-task error, and the reason is Requested

#### Scenario: @j1.poll @R45 Synchronous parent signal

- **WHEN** a parent publishes Interrupt to a running Node worker whose synchronous command polls its token without yielding
- **THEN** the poll observes the signal, stop hooks observe Signal(Interrupt) and the public runner selects 130

#### Scenario: @j1.poll @R45 Independent task cancellation

- **WHEN** a single subordinate task is cancelled while the host has no stop request
- **THEN** cancellation still interrupts that task and its cancellation alone leaves the host token clear

### Requirement: R46 Retain signals under one owner

When an external reader is supplied, the enclosing owner SHALL retain exclusive responsibility for OS listeners and escalation. The host SHALL observe the reader before first admission, at cooperative checks, while work is suspended and through final reporting. It SHALL retain the first observed signal per run across empty, repeated or changed reads. In standalone mode the worker SHALL preserve R41, including second-signal escalation.

#### Scenario: @j1.probe @R46 Pending signal

- **WHEN** the first read returns Terminate and all later reads return absence
- **THEN** no service hook or command runs, no Started event occurs, and the outcome records Signal(Terminate) with code 143

#### Scenario: @j1.probe @R46 No competing listeners

- **WHEN** a suspended command's external reader changes from absence to Interrupt, repeats Interrupt and then returns Terminate
- **THEN** the command is woken, the host performs one graceful shutdown with code 130 and it installs or removes no OS handler

#### Scenario: @j1.close @R46 A late signal changes only status

- **WHEN** an owner stop precedes the first observed Terminate during cleanup
- **THEN** Embedder remains the reason and the selected code is 143

#### Scenario: @j1.reuse @R46 Independent runs

- **WHEN** two runs use the same reader that returns Interrupt once to the first run and then remains empty
- **THEN** the second run inherits no signal or escalation state

### Requirement: R47 Complete after cleanup and delivery

When a hosted outcome exists and the caller supplied a completion callback, the returning launcher SHALL invoke it once after fault reporting and finalization and before returning or exiting. It SHALL pass the actual immutable outcome and the typed selected code at callback entry. The finalizer SHALL receive the then-selected code and the configured launcher SHALL close and account for logging even on timeout or prior close. No application result format SHALL be required.

#### Scenario: @j1.complete @R47 Completion matrix

- **WHEN** a run ends by successful command, command usage or binding failure, failed startup, pending signal, owner stop or shutdown timeout
- **THEN** after the applicable cleanup and reports the owner sees one completion with the true reason, ordered faults and selected code, without forcing skipped work to run

#### Scenario: @j1.complete @R47 Session closed before reporting

- **WHEN** an earlier service already closed logging or delivery failed while draining an otherwise successful run
- **THEN** completion sees a closed session with accepted events accounted for, with no duplicate delivery, and a delivery failure selects 1

#### Scenario: @j1.complete @R47 No hosted outcome

- **WHEN** help, invalid options, preflight binding failure or a construction or installation exception ends the launch before a hosted outcome exists
- **THEN** acquired resources are released, the original return or error path is preserved and no callback is fabricated

### Requirement: R48 Protect final reporting and select the final code

While finalizing and reporting a returned outcome, the launcher SHALL protect both operations from enclosing cancellation and await them in order. If the callback fails, the launcher SHALL change only a successful status to 1 and SHALL NOT retry. A signal first observed during either operation SHALL take precedence at return without modifying a snapshot already supplied to a callback. Omitted callbacks SHALL preserve existing output and status.

#### Scenario: @j1.complete @R48 Reporter failure

- **WHEN** the reporter fails with entry code 0, 2, 7 or 130
- **THEN** the respective final codes are 1, 2, 7 and 130 and each reporter runs once

#### Scenario: @j1.complete @R48 Late signal during a gated drain or callback

- **WHEN** the owner cancels its waiting task during a gated drain or callback and Terminate becomes visible while reporting a successful run
- **THEN** finalization and reporting both finish once, the callback's entry code remains 0 and the process boundary selects 143

#### Scenario: @j1.reuse @R48 Unchanged consumers

- **WHEN** existing one-shot and standalone worker callers omit the new controls
- **THEN** their output, cleanup and default signal behavior remain unchanged
