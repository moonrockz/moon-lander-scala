# Spec Delta

## MODIFIED Requirements

### Requirement: R41 Handle process signals in the worker

When the opt-in JVM worker receives SIGINT or SIGTERM on Linux, macOS or Windows, it SHALL request graceful shutdown with the corresponding Interrupt or Terminate reason and return 130 or 143 respectively for a signal stop. A second handled signal during signal shutdown SHALL terminate immediately with its own status. Other commands SHALL keep their existing signal behavior.

#### Scenario: @j1.stop @R41 Graceful termination

- **WHEN** the operator sends SIGTERM after the worker announces readiness
- **THEN** cleanup sees Terminate, the final log contains Stopped and the process exits 143

#### Scenario: @j1.stop @R41 Escalation

- **WHEN** the operator sends SIGINT while a stop hook is waiting after SIGTERM
- **THEN** the process exits 130 without completing the remaining hooks
