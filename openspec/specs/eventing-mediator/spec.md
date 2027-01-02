# eventing-mediator Specification

## Purpose

Execute order decisions and notify subscribers only after confirmed persistence.

## Requirements

### Requirement: R105 Commit before publication

When a typed sender executes a stream command, it SHALL pass selected metadata to the runner, preserve store errors and outcomes and publish only accepted events in order or as one batch.

#### Scenario: J2.4.place R105 Subscriber fails

- **WHEN** the second notification of three fails in propagate mode
- **THEN** the caller receives stream, count three, index one, last version and cause, with all three events stored

#### Scenario: J2.4.place R105 Continue

- **WHEN** publication fails under RecordAndContinue
- **THEN** telemetry records the failure, subsequent notifications run and the sender returns Accepted

#### Scenario: J2.4.place R105 No write

- **WHEN** a command is rejected or emits nothing
- **THEN** no publication occurs and optional middleware maps only rejection to a mediator error

#### Scenario: J2.4.place R105 Preview

- **WHEN** a pure step runs through sender middleware
- **THEN** it returns the decision or rejection without touching the store

### Requirement: R106 Propagate causation

When a topic or catch-up handler reacts to stored events, the bridge SHALL dispatch commands in event and emission order, carrying correlation and replacing causation with the triggering event ID.

#### Scenario: J2.4.route R106 No commands

- **WHEN** the reactor emits an empty chunk
- **THEN** no dispatcher runs

#### Scenario: J2.4.route R106 Dispatch fails

- **WHEN** a projection dispatch aborts
- **THEN** the batch retains its prior checkpoint for replay

### Requirement: R663 Typed stream command envelope

When a caller makes a stream command, the envelope SHALL hold a checked stream ID, the command and its metadata, and a change of the metadata SHALL give a new value.

#### Scenario: @j217.notify @R663 Construct and enrich a stream command
- **WHEN** a caller makes a stream command and gives it other metadata
- **THEN** the new value has the other metadata and the first value stays the same

### Requirement: R664 Command sender over a decider runner

When a caller sends a stream command, the sender SHALL run it against the stream of the command, return the typed outcome, keep each event store error and report the result to the observer.

#### Scenario: @j217.notify @R664 Accepted command returns stored events and records telemetry
- **WHEN** the decider emits events for a command
- **THEN** the store has the events, the sender returns Accepted with them, and the observer gets an accepted command with their number

#### Scenario: @j217.notify @R664 No-op and rejected commands do not publish events
- **WHEN** a command emits nothing or is rejected
- **THEN** the sender returns that outcome, no publication runs, and the observer gets the matching result

#### Scenario: @j217.notify @R664 Store failure propagates and records telemetry
- **WHEN** the runner fails with an event store error
- **THEN** the sender fails with the same error, no publication runs, and the observer gets the kind of the error

#### Scenario: @j217.notify @R664 Context metadata enrichment
- **WHEN** a caller supplies a function from the context and the command to the metadata
- **THEN** each stored event has the metadata that the function returned

### Requirement: R665 Post-commit domain event publication

When a command commits events and the sender has a publisher, the publisher SHALL run only after the commit, for each event in order or for the whole batch, and SHALL follow its explicit failure policy.

#### Scenario: @j217.notify @R665 Per-event sequential publication preserves stream order
- **WHEN** a command commits some events and the publisher is sequential for each event
- **THEN** the topic gets each stored event in the order of the stream versions, and the store has all of them before the first one

#### Scenario: @j217.notify @R665 Per-event concurrent dispatch and batch publication
- **WHEN** the publisher is concurrent for each event, or publishes the batch
- **THEN** the handlers of one event overlap, or one publication has the full batch, and both come after the commit

#### Scenario: @j217.notify @R665 Post-commit publish failure under PropagateError
- **WHEN** the commit succeeds and the topic fails under `PropagateError`
- **THEN** the sender fails with the stream ID, the number of events, the index of the failed event, the last version and the cause, and its text has no text of the cause

#### Scenario: @j217.notify @R665 Post-commit publish failure under RecordAndContinue
- **WHEN** the commit succeeds and the topic fails under `RecordAndContinue`
- **THEN** the observer gets the position of the failure and the sender returns Accepted with the state and the events

### Requirement: R666 Pure decision through a sender

When a caller sends a state and a command through the preview sender, the bridge SHALL evaluate the decider without a store, and a topic helper SHALL publish stored events in order.

#### Scenario: @j217.notify @R666 Pure decider step through sync mediator middleware
- **WHEN** a caller adds middleware to the preview sender and sends a state and a command
- **THEN** the middleware runs around the decider, and the result has the state before, the state after, the events and the terminal mark, or the rejection

#### Scenario: @j217.notify @R666 Publish stored events in order
- **WHEN** a caller publishes three stored events and the second publication fails
- **THEN** the topic got the first two events in order and the caller gets the failure

### Requirement: R667 Domain rejection middleware

When the rejection middleware is on a sender, it SHALL change a rejected outcome into a mediator rejection with the text of the caller, and SHALL leave the other outcomes as they are.

#### Scenario: @j217.notify @R667 Rejection mapped to MediatorError
- **WHEN** commands through the middleware are rejected, accepted and without events
- **THEN** the first fails with a mediator rejection that has the formatted reason, and the other two pass unchanged

### Requirement: R668 Reactor topic handler with causal metadata

When a topic with a reactor handler gets a stored event, the handler SHALL send each emitted command in order to its stream, keep the correlation ID and set the causation ID to the ID of the event.

#### Scenario: @j217.notify @R668 Reactor dispatches commands with causal lineage
- **WHEN** a stored event with an event ID and a correlation ID comes to the topic
- **THEN** the target gets each command in order with that correlation ID and with the event ID as the causation ID

#### Scenario: @j217.notify @R668 Reactor emits zero commands
- **WHEN** the reactor returns no command for an event
- **THEN** the target gets nothing
