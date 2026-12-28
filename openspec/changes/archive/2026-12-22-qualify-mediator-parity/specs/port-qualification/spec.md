## ADDED Requirements

### Requirement: R254 Pin the shared suite

When a binding consumes the suite, it SHALL verify the digest of its portable feature files and required inventory against a suite revision lock separately from implementation and reference runner revisions.

#### Scenario: @j26.pin @R254 Detect drift

- **WHEN** one fixture changes without updating the suite lock
- **THEN** verification fails before accepting the report

#### Scenario: @j26.pin @R254 Wrong source

- **WHEN** the reviewed suite checkout and binding lock identify different revisions with identical case bytes
- **THEN** the suite rejects the binding snapshot

### Requirement: R255 Observe mediator composition

When a caller wraps a request or publishes immediately, both bindings SHALL observe outermost-first entry and reverse exit for a nested request and complete ordered delivery with one redacted aggregate for a failing topic.

#### Scenario: @j26.wrap @R255 Finish fan-out

- **WHEN** the first and third handlers fail
- **THEN** the middle handler also runs and middleware observes both positions without leaking event or cause text in the message

### Requirement: R256 Distinguish dispatch exits

When a subscriber times out, the binding SHALL retain its position and original limit and continue. When a deadline expires around the call or the caller interrupts a blocked send or publish, the binding SHALL preserve the distinct exit including any deadline limit, skip success hooks and execute cleanup once per entered scope.

#### Scenario: @j26.exit @R256 Interrupt a running call

- **WHEN** the first subscriber fails and the caller cancels after the second enters
- **THEN** the second stops, the third never starts, cleanup runs once and cancellation escapes without a successful reply or publish aggregate

### Requirement: R257 Trace mediator evidence

When qualifying dispatch, the comparison SHALL retain the initial 44 cases and require the six new cases in both runners. The guide SHALL map all 32 pinned requirements to evidence or explicit gaps.

#### Scenario: @j26.compare @R257 Incomplete binding

- **WHEN** a binding omits a required observation
- **THEN** comparison fails and the capability cannot graduate on this evidence
