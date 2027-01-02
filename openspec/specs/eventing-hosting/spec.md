# eventing-hosting Specification

## Purpose

Own projection and reactor services through readiness, graceful shutdown and timeout.

## Requirements

### Requirement: R109 Scoped projection services

When a service plan runs, the host SHALL own projection resources across hooks, support background or catch-up-before-ready startup, isolate or escalate terminal failures and stop between batches within the shutdown budget.

#### Scenario: J2.4.drain R109 Start failure

- **WHEN** the factory or initial catch-up fails
- **THEN** the host reports a start fault without entering the command

#### Scenario: J2.4.drain R109 Graceful drain

- **WHEN** shutdown begins during a batch
- **THEN** the handler and checkpoint complete before normal return and no further batch starts

#### Scenario: J2.4.drain R109 StopHost

- **WHEN** a worker exhausts retries in StopHost mode
- **THEN** the host records a worker fault even after a selected success code while StopServiceOnly leaves the host running

#### Scenario: J2.4.drain R109 Timeout

- **WHEN** a batch stalls past the host budget
- **THEN** the host reports timeout and the worker is cancelled

#### Scenario: J2.4.drain R109 Stop during readiness

- **WHEN** shutdown interrupts a wait for initial catch-up
- **THEN** the host applies the shutdown budget to the active batch and skips the command

### Requirement: R676 Projection workers that the host owns

When a host runs a plan with a projection service, the worker SHALL run after the start hook returns and SHALL end before the run of the host returns.

#### Scenario: @j217.host @R676 Scope outlives start hook and releases workers on exit
- **WHEN** a host runs a plan with a registered projection service
- **THEN** the worker processes an event that comes after the start hook, and is stopped when the run returns

### Requirement: R677 Runtime clock adapter

When an event store or a snapshot configuration uses the runtime clock, its timestamps SHALL equal the clock of the running Kyo program, and a time before the epoch SHALL give zero.

#### Scenario: @j217.host @R677 Virtual clock on wasm-gc and wall clock on event-loop targets
- **WHEN** a memory store and a snapshot configuration use the runtime clock, under a virtual clock and under the clock of the system
- **THEN** each timestamp equals the virtual clock, or is zero before the epoch, or is between two readings of the system clock around it, on JVM, Scala.js and Scala Native

### Requirement: R678 Hosted catch-up projection service

When a projection service starts, its start hook SHALL build the runner from the context, follow the startup mode, give a handle to the caller and report a failed build or a failed first catch-up with the name of the service.

#### Scenario: @j217.host @R678 Background startup and coalesced wake signals
- **WHEN** a service starts in the background and a caller wakes it some times during a batch and between batches
- **THEN** the start hook returns before the first batch ends, the calls do not block and become one more pass, and that pass does not wait for the poll interval

#### Scenario: @j217.host @R678 Startup catch-up before host ready
- **WHEN** a service starts with `CatchUpBeforeReady`
- **THEN** all pages are processed before the caller gets the handle
- **AND** a failed first catch-up fails the start, and the caller gets the name and the error

#### Scenario: @j217.host @R678 Runner factory failure aborts service start
- **WHEN** the factory of a projection fails with an event store error
- **THEN** the start fails, and the caller gets the name of the service and the cause

### Requirement: R679 Graceful drain on host shutdown

When the host stops, the service SHALL wake a worker that waits, let a running batch finish and save its checkpoint, and start no other batch, within the shutdown limit of the host.

#### Scenario: @j217.host @R679 Idle worker exits immediately on stop
- **WHEN** a worker waits for a long poll interval or a long backoff and the host stops
- **THEN** the worker ends and the virtual clock did not move

#### Scenario: @j217.host @R679 In-flight batch drains and saves checkpoint
- **WHEN** the host stops while a batch runs and more events wait, and the batch succeeds within the shutdown limit
- **THEN** the batch finishes, its checkpoint is saved, no other batch starts, and the run ends without a timeout

### Requirement: R680 Terminal failure policy in hosted workers

When a hosted worker uses up its failure policy, the service SHALL log the error with the service and the projection, report the stop, and follow its terminal failure mode.

#### Scenario: @j217.host @R680 Terminal failure stops host under StopHost
- **WHEN** a worker with `StopHost` reaches its failure limit
- **THEN** it logs an Error, the observer gets the stop, and the host ends with a failure exit code

#### Scenario: @j217.host @R680 Terminal failure isolates worker under StopServiceOnly
- **WHEN** a worker with `StopServiceOnly` reaches its failure limit
- **THEN** its handle shows the stop and its reason, and the host continues and ends with success

#### Scenario: @j217.host @R680 A first catch-up that fails after the host began to stop
- **WHEN** a service with `CatchUpBeforeReady` gets a stop during its first catch-up, and that catch-up then reaches a terminal failure
- **THEN** the host gets the failure under `StopHost` and ends with a failure exit code, the host ends with success under `StopServiceOnly`, and the log has no record of a start

#### Scenario: @j217.host @R680 The records of a hosted worker
- **WHEN** a worker starts, retries, fails, stops or is cancelled, or its first catch-up fails
- **THEN** each log record has the template, the level, the service and the projection of the pinned source, and a failure has the safe properties of its error

#### Scenario: @j217.host @R680 The shutdown limit ends a batch
- **WHEN** a batch waits without an end and the host reaches its shutdown limit
- **THEN** the run has a timeout fault, the worker is cancelled, and the observer gets one stop with that reason

### Requirement: R681 Hosted reactor service

When a host runs a reactor service, the service SHALL dispatch each command with the correlation ID and the causation ID of its event, save checkpoints and stop as a projection service does.

#### Scenario: @j217.host @R681 Hosted reactor processes events and stops cleanly
- **WHEN** a host runs a reactor over a store that has events and then stops
- **THEN** each command has the correlation ID and the ID of its event, the checkpoint is at the last event, and the worker ends gracefully

#### Scenario: @j217.host @R681 Old and mixed streams
- **WHEN** a reactor service has an upcaster and a stream type
- **THEN** it reacts to events of the old shape and to no event of another stream type

#### Scenario: @j217.host @R681 A reactor that fails at its start
- **WHEN** a reactor service with `CatchUpBeforeReady` fails its first catch-up
- **THEN** the start fails, and the caller gets the name of the service and the error
