# actor-coordination Specification

## Purpose

Bound concurrent workspace reads and combine successful results in submission order.

## Requirements

### Requirement: R90 Checked scatter

When a caller submits branches, the coordinator SHALL reject empty input, duplicate identities or names outside 1–128 Unicode scalar values or containing ASCII controls or DEL, non-positive limits and invalid quorums before invocation and SHALL bound active calls by the checked fan-out limit.

#### Scenario: @j23.gather @R90 Checked scatter
- **WHEN** six branches have a limit of two
- **THEN** at most two run together and the report uses input order

### Requirement: R91 Completion policies

When All, FirstSuccessful or Quorum settles or becomes impossible, the coordinator SHALL retain observed results, cancel active work cooperatively and mark unfinished branches cancelled. BestEffort SHALL collect successes and failures until completion or deadline.

#### Scenario: @j23.gather @R91 Completion policies
- **WHEN** two of four reads fail under quorum three
- **THEN** the report fails without waiting for the other two reads

### Requirement: R92 Shared deadline

When given a monotonic deadline, the coordinator SHALL pass it to every invocation, start no expired work, and mark unfinished entries expired at the boundary, including a simultaneous completion. BestEffort SHALL remain satisfied at expiry. On caller cancellation it SHALL request interruption of active work and abandon pending work.

#### Scenario: @j23.stop @R92 Shared deadline
- **WHEN** a slow branch exhausts the deadline at limit one
- **THEN** the next branch never starts and both have expired outcomes

### Requirement: R93 Ordered reduction

When mapping partitions, the coordinator SHALL pass successful indexed values to the pure reducer in original order and retain the full report.

#### Scenario: @j23.gather @R93 Ordered reduction
- **WHEN** partitions finish out of order
- **THEN** the board still follows the partition order
