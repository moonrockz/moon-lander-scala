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

### Requirement: R550 Dispatch to available sessions

When independent calls reach a fixed first-available pool, the pool SHALL initialize sessions on demand, assign each invocation once to the oldest ready session, and select interactive before batch in FIFO order within each tier. Only initialized idle sessions SHALL be eligible, once per idle period.

#### Scenario: @j28.claim @R550 Cold start and variable job duration
- **WHEN** two independent jobs reach a cold two-slot pool and a third arrives while both workers are busy
- **THEN** both sessions start on demand and the first one to finish takes the third job

#### Scenario: @j28.claim @R550 Shared queue priority
- **WHEN** two batches wait and an interactive job arrives before the next dispatch
- **THEN** the interactive job runs next and both batches retain their order

### Requirement: R551 Bounded admission

When a producer submits work, the first-available pool SHALL enforce separate positive pool-wide limits for pending calls and blocked producers. Each admitted call SHALL consume one place until dispatch or removal, including startup. At capacity the pool SHALL return Busy for Reject or excess producers and promote Suspend and WaitUntil producers in arrival order as places open.

#### Scenario: @j28.admit @R551 Bounded producers
- **WHEN** the queue is full and a suspended producer fills the last waiter place
- **THEN** a rejecting producer and another would-be waiter both receive Busy and the first waiter advances when a place opens

### Requirement: R552 Admission and request deadlines

When either cutoff is reached before admission, including both together, the first-available pool SHALL report AdmissionTimedOut. After admission only the original request deadline SHALL govern, with Expired before invocation and TimedOut during execution, including a simultaneous reply. Initialization SHALL remain available to subsequent work when its original caller expires. Expired work SHALL never start and timed-out work SHALL retire its session without replay.

#### Scenario: @j28.expire @R552 Admission expires first
- **WHEN** a producer reaches its WaitUntil limit while capacity remains full and the request deadline is later
- **THEN** the producer receives AdmissionTimedOut without entering the queue

### Requirement: R553 Cancellation and shutdown at capacity

When a caller cancels, the pool SHALL remove waiting work or detach from active work until it finishes. On failure the pool SHALL retire without replay and fail only the invoking caller or, for startup, the first live pending call in priority order if present. On shutdown it SHALL seal admission, settle outstanding calls with Stopping once, recover capacity and await cleanup.

#### Scenario: @j28.stop @R553 Shutdown at capacity
- **WHEN** a pool closes with active, pending and blocked callers
- **THEN** each receives Stopping, both waiting counts reach zero and no session is released twice
