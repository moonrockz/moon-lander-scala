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
