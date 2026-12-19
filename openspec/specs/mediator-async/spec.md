# mediator-async Specification

## Purpose
Enclose suspended handlers in the same middleware as immediate handlers and bound their lifetimes.

## Requirements

### Requirement: R73 Suspended and concurrent dispatch

When a handler suspends, dispatch SHALL keep the context and middleware active until completion. Concurrent publish SHALL allow all handlers to overlap, await every result and order failures by registration. Immediate and suspended handlers SHALL compose through the same API on JVM, Scala.js and Scala Native.

#### Scenario: @j2.publish @R73 Complete out of order
- **WHEN** the third subscriber fails before the first and another subscriber waits
- **THEN** the caller waits for the last subscriber and sees positions 1 and 3 in that order

### Requirement: R74 Caller cancellation and cleanup

When the caller interrupts a suspended send or publish, dispatch SHALL interrupt active work, skip pending sequential handlers and preserve cancellation without aggregation. On success, failure, timeout or cancellation, each entered finally hook SHALL run once without replacing the outcome.

#### Scenario: @j2.stop @R74 Stop a publish
- **WHEN** the caller cancels during the second subscriber after an earlier failure
- **THEN** cleanup runs, the third subscriber never starts and no report replaces cancellation

#### Scenario: @j2.stop @R74 Stop overlapping work
- **WHEN** the caller cancels two suspended subscribers
- **THEN** both stop and the enclosing cleanup runs once

### Requirement: R75 Middleware deadline

When a wrapped step remains suspended at its positive TimeLimit, timeout middleware SHALL interrupt it and raise a timeout holding that limit. Earlier replies and errors SHALL pass through unchanged. A handler's own timeout SHALL remain an ordinary failure.

#### Scenario: @j2.stop @R75 Bound a slow send
- **WHEN** a blocked greeting has a 50 ms deadline
- **THEN** it is pending at 49 ms and times out at 50 ms with no reply

#### Scenario: @j2.publish @R75 Local expiry
- **WHEN** the first subscriber reports its own timeout
- **THEN** the second runs and the report includes the original timeout at position 1
