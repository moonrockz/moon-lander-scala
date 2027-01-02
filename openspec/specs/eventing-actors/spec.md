# eventing-actors Specification

## Purpose

Serialize stream decisions and run supervised catch-up with typed actor lifetimes.

## Requirements

### Requirement: R107 Warm stream ownership

When a decider actor starts, it SHALL hydrate state and version, serialize queries and execution, append against that version, and rehydrate on conflict before retrying within the configured attempt budget.

#### Scenario: J2.4.ship R107 Warm reads

- **WHEN** two commands succeed without a conflict
- **THEN** subsequent queries see evolved state without another stream read

#### Scenario: J2.4.ship R107 Conflict exhausted

- **WHEN** the last permitted append conflicts and refresh succeeds
- **THEN** the error reaches the caller and the cache reflects external writes

#### Scenario: J2.4.ship R107 Terminal

- **WHEN** a commit reaches terminal state under StopAfterReply
- **THEN** only committed events reach fan-out in order and the reply precedes termination

#### Scenario: J2.4.ship R107 Failure after append

- **WHEN** stored rows fail to decode or an optional recipient fails
- **THEN** a decode failure closes the actor after a typed reply, while recipient failure retains the commit and records telemetry

### Requirement: R108 Supervise checkpointed batches

While a projection is running, the actor SHALL coalesce pending wakes, poll on the Kyo clock, reset consecutive failures on success, expose status and apply retry or terminal policy.

#### Scenario: J2.4.project R108 Retry

- **WHEN** a transient failure backs off
- **THEN** neither wake nor automatic retry runs before its deadline and recovery saves the checkpoint

#### Scenario: J2.4.project R108 Terminal

- **WHEN** a failure reaches its limit or the codec policy stops immediately
- **THEN** the observer and failure callback see the stop and no new poll runs

### Requirement: R669 Single-writer event-sourced decider actor

When a decider actor starts, it SHALL read its state and version one time from the store, with an optional snapshot and upcaster, and then SHALL run commands and queries one at a time from memory.

#### Scenario: @j217.decide @R669 Sequential command execution and warm state query
- **WHEN** a caller sends two commands and then a query
- **THEN** both commits are in the store in order, the stream was read only at the start, and the query returns the evolved state

#### Scenario: @j217.decide @R669 Startup hydration from existing stream and snapshot
- **WHEN** an actor starts on a stream that has events, or a snapshot and later events
- **THEN** the first query returns the full state, and the next command appends with the exact version that was read

### Requirement: R670 Optimistic concurrency re-hydration in the decider actor

When an append finds a concurrency conflict, the actor SHALL read the stream again and decide again within its retry policy, and SHALL change its state only for events that the store has.

#### Scenario: @j217.decide @R670 External write resolved by re-hydration retry
- **WHEN** another writer appends before a command and the retry policy permits a retry
- **THEN** the actor reads the missed event, decides again, commits and replies with Accepted

#### Scenario: @j217.decide @R670 Retry ceiling exhausted
- **WHEN** each permitted append finds a conflict and the last read succeeds
- **THEN** the caller gets the conflict and the state of the actor equals the store

#### Scenario: @j217.decide @R670 The stream cannot be read after a conflict
- **WHEN** an append finds a conflict and the next read fails
- **THEN** the caller gets the error of the read and the actor completes

### Requirement: R671 Explicit terminal behavior and optional event fan-out

When a commit makes the state terminal, the actor SHALL follow its terminal behavior, and after each commit it SHALL send the stored events in order to an optional topic or destination.

#### Scenario: @j217.decide @R671 Stop after reaching terminal state
- **WHEN** an actor with `StopAfterReply` commits a command that makes the state terminal
- **THEN** the caller gets the reply first and then the actor completes

#### Scenario: @j217.decide @R671 Post-commit fan-out skips no-ops and rejections
- **WHEN** an actor with a topic or a destination gets commands that are accepted, without events and rejected
- **THEN** the target gets only the stored events of the accepted ones, in stream order, after the commit

### Requirement: R672 Pure receive program for decider actors

When a test takes the receive program of a decider actor, it SHALL be able to run commands, queries and a stop from a list of messages with no actor scope, and each run SHALL read the stream again.

#### Scenario: @j217.decide @R672 Deterministic Receive test with in-memory store
- **WHEN** a test runs the program with one list of messages against two new memory stores with the same contents, IDs and clock
- **THEN** the replies and the final states are equal, with no real clock and no sleep

#### Scenario: @j217.decide @R672 One program value, two runs
- **WHEN** a test runs the same program value two times
- **THEN** the second run starts from the events that the first run stored

#### Scenario: @j217.decide @R672 A stream that cannot be read
- **WHEN** the store fails at the start of a run
- **THEN** the program ends with that typed error and takes no message

### Requirement: R673 Supervised catch-up projection actor

While a projection runs, the actor SHALL poll on its timer, run at once when it is woken between polls, wait for the full backoff after a failure, stop at its limit, and report its end exactly one time.

#### Scenario: @j217.project @R673 Poll schedule and immediate Wake
- **WHEN** events come while the actor waits for its next poll and a caller wakes it
- **THEN** the actor processes them and the virtual clock did not move

#### Scenario: @j217.project @R673 Exponential backoff and recovery on transient store errors
- **WHEN** the store fails three times on a virtual clock and then succeeds
- **THEN** the retries run at the exact intervals of the policy, the status shows each attempt, and the next failure is attempt one again

#### Scenario: @j217.project @R673 Failure limit or non-retryable codec error stops projection actor
- **WHEN** the failures reach the limit, or a codec error comes under `StopImmediately`
- **THEN** the observer gets one stop with the kind of the error, the failure callback runs one time, and the actor completes

#### Scenario: @j217.project @R673 Graceful stop cancels timers and drains current batch
- **WHEN** a caller stops the actor while it polls, backs off or runs a batch
- **THEN** no timer remains, a batch that runs saves its checkpoint, and the stop returns after the end

#### Scenario: @j217.project @R673 A wake during a retry
- **WHEN** a caller wakes the projection while it tries a failed batch again
- **THEN** one more batch runs at once if that try succeeds, and the full backoff applies if it fails

#### Scenario: @j217.project @R673 A cancelled projection reports its end
- **WHEN** the owning scope closes during a batch
- **THEN** the status is stopped by cancellation and the observer gets one stop with that reason

#### Scenario: @j217.project @R673 One report when ends compete
- **WHEN** the caller of a stop is interrupted, two callers stop, or the scope closes just after a terminal failure
- **THEN** the observer gets one stop, a terminal failure keeps its reason, and its callback runs one time

### Requirement: R674 Reactor actor handler bridge

When a catch-up runner gives a batch to the reactor handler, the handler SHALL dispatch each command in the order of the events and of the emissions, with the correlation ID and the causation ID of its event.

#### Scenario: @j217.project @R674 Reactor handler dispatches commands per stored event
- **WHEN** a batch has events that emit some commands each, and the target is a function or an actor
- **THEN** the target gets all commands in order, each with the correlation ID and the ID of its own event

#### Scenario: @j217.project @R674 A closed target
- **WHEN** the target actor is closed during a batch
- **THEN** the runner gets a storage error and the checkpoint does not move

### Requirement: R675 Snapshots of a decider actor

When a decider actor has a snapshot configuration, it SHALL start from a usable snapshot, SHALL save one when its policy says so, and SHALL NOT change the reply of a committed command when a save fails.

#### Scenario: @j217.decide @R675 Read only the events after the snapshot
- **WHEN** an actor starts from a snapshot, and it reads in pages
- **THEN** it reads no event at or before the version of the snapshot

#### Scenario: @j217.decide @R675 A snapshot that cannot be used
- **WHEN** the snapshot has another schema version, another stream, a payload that does not decode or a version after the end of the stream, at the start or after a conflict
- **THEN** the actor reads the full stream

#### Scenario: @j217.decide @R675 Save by policy
- **WHEN** the policy is every three events and some commands commit
- **THEN** the store gets a snapshot only when three or more events are after the last one, and a read-only configuration saves none

#### Scenario: @j217.decide @R675 A failed save keeps the commit
- **WHEN** the commit succeeds and the snapshot does not encode, its save fails, or the clock, the codec or the snapshot store throws
- **THEN** the caller gets Accepted, the observer gets the failed save, and the next commit uses the state in memory and tries to save again

#### Scenario: @j217.decide @R675 A failed save of a terminal commit
- **WHEN** a terminal commit under `StopAfterReply` has a failed save
- **THEN** the fan-out target has the events, the caller gets Accepted and the actor completes
