# actor-scheduling Specification

## Purpose

Deliver delayed and repeated messages on the Kyo clock within scope and actor lifetimes.

## Requirements

### Requirement: R97 Delay sequences

When enumerated, a schedule SHALL give fixed or capped doubling delays with overflow protection and optional positive send counts that can only shrink.

#### Scenario: @j23.schedule @R97 Delay sequences
- **WHEN** a one-second delay doubles to a five-second maximum for five sends
- **THEN** the delays are one, two, four, five and five seconds

### Requirement: R98 Scoped delivery

When scheduled, a one-shot or repeated timer SHALL wait on the Kyo clock, respect backpressure, start the next delay after admission and stop on target closure, cancellation, exhaustion or scope exit. Cancelling SHALL preserve messages already admitted.

#### Scenario: @j23.schedule @R98 Scoped delivery
- **WHEN** a mailbox is full when a timer fires
- **THEN** it waits for space and starts the next interval only after admission

### Requirement: R99 Keyed replacement

When an actor cancels or replaces a typed timer key, its mailbox SHALL invalidate blocked sends and remove stale queued sends including fired one-shots for that key without disturbing unrelated messages. Actor termination SHALL stop its timers.

#### Scenario: @j23.schedule @R99 Keyed replacement
- **WHEN** an old tick is queued behind a busy handler when its key is replaced
- **THEN** only the replacement reaches the handler
