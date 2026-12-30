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

### Requirement: R554 Bounded scatter-gather fan-out

When a plan is created, the coordinator SHALL reject empty inputs, the first duplicate in encounter order, nonpositive bounds and oversized quorums before invocation. Invalid identifiers SHALL identify the offending ASCII control or DEL and reject unpaired UTF-16 surrogates. When started, the plan SHALL launch in input order up to the checked limit, defaulting to all branches, and refill only released places.

#### Scenario: @j29.plan @R554 Invalid configuration
- **WHEN** a caller supplies an empty branch list, duplicate branch identities, or a non-positive concurrency limit
- **THEN** coordination fails with a typed configuration error before any branch starts

#### Scenario: @j29.plan @R554 Concurrency bound respected
- **WHEN** six independent branches run with a concurrency limit of two
- **THEN** at most two branches execute at the same time and all six complete in deterministic branch identity order in the result

### Requirement: R555 Completion policies

When a branch settles, the immutable plan and live coordinator SHALL use the same All, FirstSuccessful, Quorum and BestEffort rules. The plan SHALL ignore inactive, unknown and late outcomes, cancel remaining active IDs in input order before completion, retain observed rows and mark unstarted work cancelled on early policy settlement. A branch defect SHALL count as failure and preserve its cause.

#### Scenario: @j29.settle @R555 FirstSuccessful short-circuits slow branches
- **WHEN** three branches run under `FirstSuccessful` and the second branch succeeds while the first and third remain active
- **THEN** the coordinator returns the second branch result immediately and requests cancellation of the first and third branches

#### Scenario: @j29.settle @R555 Quorum settles and fails early when unreachable
- **WHEN** four branches run under `Quorum(3)` and two branches fail
- **THEN** the coordinator stops waiting for the remaining two branches, cancels them, and reports quorum failure with the recorded branch outcomes

#### Scenario: @j29.settle @R555 BestEffort returns partial results at deadline
- **WHEN** four branches run under `BestEffort` with a deadline and two succeed before expiry while two remain active
- **THEN** the coordinator cancels the remaining two branches and returns the two successes alongside expiry outcomes for the unfinished branches

#### Scenario: @j29.settle @R555 All fails fast on required branch failure
- **WHEN** three branches run under `All` and one branch fails
- **THEN** the coordinator requests cancellation of the remaining active branches and returns the failure outcome without waiting for slow branches

### Requirement: R556 End-to-end coordination deadline and cancellation

When the shared monotonic deadline is reached, the coordinator SHALL prevent further invocations and mark unfinished rows expired, retaining BestEffort successes. When cancelled, a plan SHALL report Cancelled and the runtime SHALL interrupt active branches and complete cleanup by the end of the owning scope. The coordinator SHALL request cancellation of all active siblings before joining them and wait for cleanup on normal return.

#### Scenario: @j29.stop @R556 Deadline expires before remaining branches start
- **WHEN** four branches run with concurrency limit two and the deadline expires while the first two execute
- **THEN** branches three and four never start and are recorded as expired

#### Scenario: @j29.stop @R556 Caller cancels an active scatter-gather
- **WHEN** the owning scope cancels an in-flight coordination run
- **THEN** all active branches receive cancellation and the coordinator completes cleanup without leaving background tasks running

### Requirement: R557 Partitioned map-reduce over scatter-gather

When partitions settle, the coordinator SHALL pass successful indexed values to the pure reducer in original order, including partial results, and retain the full ordered report. The first success accessor SHALL follow input order. These outcomes SHALL hold for in-memory closures across JVM, Scala.js and Scala Native.

#### Scenario: @j29.reduce @R557 Deterministic reduction order
- **WHEN** four partitions finish in reverse order (4, 3, 2, 1) under `All`
- **THEN** the reducer receives the four partition results in original partition order (1, 2, 3, 4)

#### Scenario: @j29.reduce @R557 Portable across all targets
- **WHEN** scatter-gather and map-reduce run with in-memory async call closures on JVM, Scala.js and Scala Native
- **THEN** all three targets produce identical branch outcomes and reduced values without process or network I/O

### Requirement: R558 Pure gather transitions

When a caller inspects an unsettled plan, the report SHALL project unfinished rows and status as Cancelled without settling the plan. When a policy becomes unreachable, the status SHALL be Expired if any expiry and no failure was recorded, otherwise Failed. A settled plan SHALL emit no further actions.

#### Scenario: @j29.settle @R558 Replay a late result
- **WHEN** a late reply arrives after a required failure
- **THEN** the original report is unchanged and no action is emitted
