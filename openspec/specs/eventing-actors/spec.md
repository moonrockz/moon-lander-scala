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
