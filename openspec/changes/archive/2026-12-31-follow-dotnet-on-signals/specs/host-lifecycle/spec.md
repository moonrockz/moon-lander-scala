## MODIFIED Requirements

### Requirement: R37 Clean up after partial startup

If startup fails or a request is pending before or during startup, the host SHALL finish any current hook, skip remaining startup, Started and the command, then publish Stopping and Stopped around cleanup. A service SHALL qualify for cleanup after its start succeeds or, if it has no start hook, after its starting step succeeds or is reached and absent. A failed start SHALL produce a failure outcome.

#### Scenario: @j1.stop @R37 Pending stop before the first service

- **WHEN** Terminate is pending before the first step and A has only cleanup hooks
- **THEN** no service becomes eligible, no hook or command runs, the outcome records Terminate and the status is 0

#### Scenario: @j1.rollback @R37 Failure before and after eligibility

- **WHEN** A has no start hook, B.start fails and C has a start hook that has not run
- **THEN** only A receives cleanup and a fresh run can retry without inheriting state

#### Scenario: @j1.rollback @R37 Failure during the last startup pass

- **WHEN** B.started fails after A and B have started
- **THEN** both receive cleanup with B first in each pass and the command never runs

#### Scenario: @j1.stop @R37 Stop during startup

- **WHEN** A requests a stop in its successful start hook and B has an explicit start hook
- **THEN** B.start never runs, A receives cleanup and the outcome records a requested stop

### Requirement: R41 Handle process signals in the worker

When the opt-in JVM worker receives SIGINT or SIGTERM on Linux, macOS or Windows, it SHALL request graceful shutdown with the corresponding Interrupt or Terminate reason and return the status that R42 selects, which is 0 for a stop with no fault. A second handled signal during signal shutdown SHALL terminate immediately with 130 for SIGINT or 143 for SIGTERM. Other commands SHALL keep their existing signal behavior.

#### Scenario: @j1.stop @R41 Graceful termination

- **WHEN** the operator sends SIGTERM after the worker announces readiness
- **THEN** cleanup sees Terminate, the final log contains Stopped and the process exits 0

#### Scenario: @j1.stop @R41 Escalation

- **WHEN** the operator sends SIGINT while a stop hook is waiting after SIGTERM
- **THEN** the process exits 130 without completing the remaining hooks

### Requirement: R42 Report the outcome after cleanup

When a hosted run finishes normally or with a recoverable failure, the launcher SHALL finalize its logging session once after the final event and fault reports. It SHALL choose the first applicable status in this order: usage or configuration (2), host or cleanup failure including timeout (1), application status in 0–255, success (0). Delivery failure SHALL change only success to 1. A signal SHALL NOT change the status. Machine diagnostics SHALL remain value-free JSONL on stderr.

#### Scenario: @j1.outcome @R42 Classify faults after startup

- **WHEN** the running command reports usage or configuration failure and a stop hook also fails
- **THEN** cleanup continues, both faults are reported in order and the final status is 2

#### Scenario: @j1.outcome @R42 Late signal

- **WHEN** a service receives SIGTERM during cleanup after a command failure
- **THEN** the stop reason remains Failed, the outcome records Terminate and the process status stays 1

#### Scenario: @j1.outcome @R42 Preserve signal status

- **WHEN** a termination stop also encounters a timeout and delivery failure
- **THEN** the process reports both faults, the outcome keeps Terminate, the process exits 1 and it emits no human traces on machine stderr

#### Scenario: @j1.outcome @R42 Complete all stop passes

- **WHEN** a command sets status 3 and B.stop fails
- **THEN** A.stop, B.stopped and A.stopped still run in order and the process exits 1
