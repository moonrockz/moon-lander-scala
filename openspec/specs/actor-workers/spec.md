# actor-workers Specification

## Purpose

Distribute independent jobs over fixed typed local destinations with isolated in-memory worker sessions.

## Requirements

### Requirement: R100 Fixed routing

When routing over one through 64 members, a router or fixed pool SHALL select in member order per attempt or by unsigned 64-bit hash modulo size. The router SHALL preserve the selected reference’s admission result without fallback.

#### Scenario: @j23.route @R100 Fixed routing
- **WHEN** a selected worker is full
- **THEN** the rejected attempt advances round robin without redirecting the message

### Requirement: R101 Priority and admission

When jobs wait on a slot, the pool SHALL select interactive before batch and FIFO within each tier, enforce a checked pending bound and remove cancelled waiting jobs without disturbing the active job.

#### Scenario: @j23.route @R101 Priority and admission
- **WHEN** two batches and an interactive call wait and the first batch is cancelled
- **THEN** the interactive call runs before the remaining batch

### Requirement: R102 Independent sessions

When a slot receives work, it SHALL initialize its own session on demand, run one invocation at a time and retire failed sessions without replay. Other slots SHALL remain usable. Shutdown SHALL reject new work, release pending callers and stop sessions.

#### Scenario: @j23.route @R102 Independent sessions
- **WHEN** one warm worker fails
- **THEN** another warm worker serves a call without restarting

### Requirement: R103 Worker deadlines

When a worker has a request deadline, the pool SHALL include queuing and initialization, release queued callers at expiry even on busy slots, give deadline expiry precedence over simultaneous replies, distinguish expiry before invocation from execution timeout and retire an interrupted session.

#### Scenario: @j23.stop @R103 Worker deadlines
- **WHEN** an active job waits past its deadline
- **THEN** its caller sees execution timeout and a later job uses a fresh session
