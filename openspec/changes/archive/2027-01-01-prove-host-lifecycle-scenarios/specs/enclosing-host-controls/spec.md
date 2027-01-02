# Spec Delta

## MODIFIED Requirements

### Requirement: R43 Give the enclosing owner a run control

When a public hook or command exposes its run control, the owner SHALL be able to request shutdown synchronously with an optional checked exit code. The host SHALL preserve the first terminal reason, distinguish Embedder from Requested and Signal, and use the optional code of the first stop request, also when the work has ended before it. No other request SHALL supply or replace a code. Fault precedence from R42 SHALL still apply.

#### Scenario: @j1.attach @R43 Close a suspended child

- **WHEN** the owner captures a control through a public hook, waits for command admission and closes the child with code 7
- **THEN** the suspended command is cancelled, stop hooks and the immutable outcome observe Embedder, and the owner receives code 7 without exiting its process

#### Scenario: @j1.close @R43 No code is an intentional first choice

- **WHEN** the owner stops a successful child without a code and then repeats the request with code 9
- **THEN** with no other application code the result is Embedder and zero

#### Scenario: @j1.close @R43 Chronological application choice

- **WHEN** the enclosing entry sets application code 3 and the first stop request explicitly supplies 4
- **THEN** 4 is selected unless the application later sets another code
- **AND** a cleanup write of 5 selects 5 even if another stop request supplies 9

#### Scenario: @j1.close @R43 Older causes remain authoritative

- **WHEN** an application request or command failure precedes an owner stop during cleanup
- **THEN** the earlier Requested or Failed reason survives, a later request cannot replace the earlier request's code, and a failure still selects 1
