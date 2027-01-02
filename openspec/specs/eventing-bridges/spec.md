# eventing-bridges Specification

## Purpose

Give application authors safe diagnostics, clocks and deterministic retry decisions.

## Requirements

### Requirement: R104 Safe observation and bounded retry

When processing event store operations, the bridge SHALL classify all five typed store failures, expose only safe identifiers and kinds in logs, clamp negative clock readings to zero and apply validated, saturating retry policies.

#### Scenario: J2.4.configure R104 Confidentiality

- **WHEN** two observers receive a failure containing a secret
- **THEN** they run in order and logger output excludes reasons, custom metadata and payloads

#### Scenario: J2.4.configure R104 Limits

- **WHEN** an attempt reaches a positive stop limit
- **THEN** the decision is Stop, while earlier retries grow up to the cap without overflow

#### Scenario: J2.4.configure R104 Invalid settings

- **WHEN** counts or multipliers are non-positive or the cap is below the initial delay
- **THEN** construction returns a typed error

### Requirement: R655 Independent eventing parts

When a program takes one part of the eventing bridges, the build SHALL give it only the parts that it needs: the base needs no mediator, actor or host, and the mediator part needs no actor or host.

#### Scenario: @j217.modules @R655 Take only the base
- **WHEN** a module depends only on the base
- **THEN** classification, policies, telemetry, a pure decision and a reactor fold compile, and the names of the mediator, the actors and the host do not

#### Scenario: @j217.modules @R655 Take only the mediator part
- **WHEN** a module depends only on the mediator part
- **THEN** a command sender compiles, and the names of the actors and the host do not

### Requirement: R656 Classify event store errors without string matching

When a caller classifies an event store error, the bridge SHALL return one typed kind for each case and SHALL tell a retryable conflict, a duplicate and a permanent failure apart without reading the text of the error.

#### Scenario: @j217.observe @R656 Concurrency conflict classification
- **WHEN** a caller classifies a concurrency conflict
- **THEN** it receives the conflict kind and the disposition of a transient conflict

#### Scenario: @j217.observe @R656 Non-retryable store error classification
- **WHEN** a caller classifies a duplicate event ID, a codec error, an invalid stream or a storage error whose text names a conflict
- **THEN** it receives the matching kind and a disposition that is not a conflict

### Requirement: R657 Structured error formatting and log properties

When a caller formats an event store error or takes its log properties, the bridge SHALL use only typed identifiers, versions and kinds, and SHALL omit the free text of the error and each payload.

#### Scenario: @j217.observe @R657 Concurrency conflict log properties
- **WHEN** a caller takes the log properties of a concurrency conflict
- **THEN** they have the error kind, the disposition, the stream ID and the expected version, and the actual version only if the stream exists, and no event payload

#### Scenario: @j217.observe @R657 Codec error log properties
- **WHEN** a caller takes the log properties of each codec error
- **THEN** they have the error kind, the codec error, the event type when there is one and both payload kinds of a mismatch, and no payload bytes or JSON

#### Scenario: @j217.observe @R657 A message without the free text
- **WHEN** a caller formats each event store error, and each free text holds a secret
- **THEN** each message names the typed identifiers and none has the secret

### Requirement: R658 Safe epoch-millisecond clock adapter

When a store reads a clock that a caller supplies in epoch milliseconds, the adapter SHALL return the exact reading, and SHALL return zero for a negative reading without a failure.

#### Scenario: @j217.observe @R658 Valid epoch-millisecond reading
- **WHEN** the function returns zero or a positive number of milliseconds
- **THEN** the clock returns a timestamp with that exact value

#### Scenario: @j217.observe @R658 Negative clock reading
- **WHEN** the function returns a negative number
- **THEN** the clock returns the zero timestamp and does not fail

### Requirement: R659 Immutable backoff policy with smart constructor

When a caller makes an attempt count or a backoff policy, the constructor SHALL refuse a value outside its limits with a typed error that has the refused value, and each delay SHALL stay at or below the maximum without an overflow.

#### Scenario: @j217.observe @R659 Attempt count boundaries
- **WHEN** a caller parses 0 and -1 as an attempt count
- **THEN** both fail with the refused value, and the first attempt and 1 succeed

#### Scenario: @j217.observe @R659 Invalid backoff bounds
- **WHEN** a caller gives a maximum delay below the initial delay
- **THEN** construction fails with both limits

#### Scenario: @j217.observe @R659 Non-positive backoff multiplier
- **WHEN** a caller gives a multiplier of 0 or -1
- **THEN** construction fails with the refused value

#### Scenario: @j217.observe @R659 Exponential saturation and overflow safety
- **WHEN** a caller asks for the delays of the attempts 1, 2, 3 and 100
- **THEN** each delay grows by the multiplier up to the maximum and stays there

#### Scenario: @j217.observe @R659 Fixed backoff policy
- **WHEN** a caller makes a fixed policy
- **THEN** construction cannot fail and each attempt has the same delay

### Requirement: R660 Typed failure policy and failure limit

When a failure policy gets an attempt count, it SHALL decide without an effect between a retry with its delay and a stop, and a failure limit below one SHALL be refused.

#### Scenario: @j217.observe @R660 Failure limit boundaries
- **WHEN** a caller parses 0 and -1 as a failure limit
- **THEN** both fail with the refused value, and 1 succeeds

#### Scenario: @j217.observe @R660 Stop after reaching failure limit
- **WHEN** a policy with the limit 2 gets the attempts 1, 2 and 3
- **THEN** attempt 1 is a retry with the delay of attempt 1, and the attempts 2 and 3 are stops

#### Scenario: @j217.observe @R660 Retry forever with backoff
- **WHEN** a policy without a limit gets any attempt
- **THEN** it is a retry with the delay of that attempt

### Requirement: R661 Structured logging enrichment without payload leakage

When a caller adds eventing context to a logger, the bridge SHALL add the typed stream, stream type, projection, correlation and causation identifiers, and SHALL omit each custom metadata entry.

#### Scenario: @j217.observe @R661 Enrich logger with stream and projection context
- **WHEN** a caller adds a stream ID, a stream type or a projection name to a memory logger
- **THEN** the events have `eventing.stream_id`, `eventing.stream_type` or `eventing.projection`

#### Scenario: @j217.observe @R661 Enrich logger with metadata identifiers only
- **WHEN** the metadata has a correlation ID, a causation ID and a custom entry `auth_token`
- **THEN** the events have `eventing.correlation_id` and `eventing.causation_id`, and not the custom entry

### Requirement: R662 Composable telemetry observer

When a bridge reports a telemetry event, each observer SHALL receive it in order, and the logger observer SHALL write the texts, the levels and the property values that the source writes.

#### Scenario: @j217.observe @R662 Logger-backed observer records lifecycle events
- **WHEN** a logger observer gets an executed command, a failed command, a processed batch, a failed batch and a stopped projection
- **THEN** it writes normal results at Debug or Information, retryable failures at Warning and terminal failures at Error

#### Scenario: @j217.observe @R662 Combining observers fans out in order
- **WHEN** a caller combines two observers and records an event
- **THEN** both get the event in order, and each original observer stays the same

#### Scenario: @j217.observe @R662 The text and the values of each record
- **WHEN** the logger observer gets one event of each kind
- **THEN** each template, argument, level and context property equals the row that the pinned source gives, and a failed save of a snapshot, which the source does not have, is a Warning with its kind

#### Scenario: @j217.observe @R662 Counts that a commit can have
- **WHEN** a caller makes a number of committed events of zero, or a failed position outside its batch
- **THEN** construction fails with the refused values
