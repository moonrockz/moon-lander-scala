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
