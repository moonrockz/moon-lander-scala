## ADDED Requirements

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
