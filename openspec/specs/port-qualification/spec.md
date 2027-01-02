# port-qualification Specification

## Purpose

Help developers evaluate the Scala port with a reproducible consumer, target-specific contract evidence and measurements of observable costs.

## Requirements

### Requirement: R63 Qualify a separate consumer

When a maintainer explicitly requests consumer qualification for a revision, the check SHALL build a separate application using locally staged packages from that revision and the documented public setup. It SHALL fail if a required package is missing or comes from a different build.

#### Scenario: @j1.install @R63 Start from an empty application directory

- **WHEN** a developer follows the guide with only the staged library, documented tools and declared dependencies
- **THEN** the page loads without project source directories, test fixtures, Node globals or shims
- **AND** it obtains port 9090 from the supplied variable, then 8080 from the hosted file after removing the variable

#### Scenario: @j1.install @R63 Reject stale dependencies

- **WHEN** a required staged library artifact is removed but a previous build remains cached
- **THEN** qualification fails naming the missing artifact before any success can be recorded

### Requirement: R64 Recover from a bad setting

When a page binds malformed or mistyped settings, the consumer SHALL expose the typed failure and available safe location, omit configured values and private URLs, and support a corrected load in the same session.

#### Scenario: @j1.repair @R64 Repair and retry

- **WHEN** the developer tries malformed TOML, then a boolean port, then a valid integer
- **THEN** the first two outcomes distinguish syntax and binding failures and identify the virtual source
- **AND** the successful retry reports the correct origin and logs the count once per selected delivery path
- **AND** neither diagnostics nor application logs contain the sentinel input or backend URL

### Requirement: R65 Account for each pinned requirement

When comparing the ten configuration and logging capabilities, the report SHALL identify every pinned requirement exactly once by capability and upstream identity. For each applicable target it SHALL distinguish verified behavior, partial evidence, gaps and documented exclusions. A positive claim SHALL identify the tested behavior, revision, target and passing case.

#### Scenario: @j1.compare @R65 Reject incomplete evidence

- **WHEN** a requirement disappears, is duplicated or refers to an unknown source revision, or a claimed case is absent, stale, skipped or failed
- **THEN** the check fails with the affected identity and reason
- **AND** a gap with a stated limitation and next action remains visible without counting as a pass

#### Scenario: @j1.compare @R65 Respect evidence boundaries

- **WHEN** Native replays typed documents and a page also parses TOML
- **THEN** the report attributes parsing only to targets where parsing was exercised
- **AND** a missing upstream execution is recorded separately from successful independent Scala tests

### Requirement: R66 Report reproducible application costs

When a measurement run completes, it SHALL identify the build, toolchain, host, engine, workloads, timer resolution, repetitions and sample counts. It SHALL report raw and compressed production bytes, discovery cost by depth, and separate filtered, direct and bounded logging costs with delivery counts.

#### Scenario: @j1.measure @R66 Compare like workloads

- **WHEN** two measurements differ in engine, build mode or workload definition
- **THEN** their raw results remain available and the comparison identifies the incompatibility without a speedup claim

#### Scenario: @j1.measure @R66 Handle short operations

- **WHEN** a single unit of work is shorter than the clock resolution
- **THEN** calibration increases the work per interval before sampling and normalizes by the actual operation count
- **AND** a zero recorded duration invalidates the run without replacing existing evidence

#### Scenario: @j1.measure @R66 Detect invalid samples

- **WHEN** a run lacks samples, uses the qualification bundle as the application, delivers fewer events than expected or produces the wrong origin
- **THEN** the result is invalid and cannot replace a baseline
- **AND** elapsed time alone cannot fail a functional check

### Requirement: R67 Explain the adoption decision

When a maintainer records the results, the guide SHALL identify reproducible commands, setup friction, supported paths, remaining risks and prioritized follow-ups, and SHALL distinguish shared reference cases from Scala-only observations.

#### Scenario: @j1.decide @R67 Retain partial coverage

- **WHEN** the consumer succeeds but a mixed-format case remains unverified
- **THEN** the summary links the evidence and remaining work, retains partial status for the affected capability and makes no claim of complete parity

### Requirement: R68 Run qualification only on explicit request

Unless a maintainer explicitly invokes a J1.9 qualification command, the project SHALL leave its tooling, tests, inventory checks, consumer builds, reports and measurements idle. CI, commit and push hooks, normal checks, merge decisions and release preparation SHALL remain independent of qualification results and prerequisites.

#### Scenario: @j1.decide @R68 Keep every CI selection independent

- **WHEN** a pull request, push, merge queue or manual CI run selects any combination of slices, including full coverage
- **THEN** no job installs qualification-only dependencies, executes qualification or requires its outputs
- **AND** the aggregate result is unchanged by missing, stale or failed qualification evidence

#### Scenario: @j1.decide @R68 Contain a manual failure

- **WHEN** a maintainer explicitly runs qualification with an invalid inventory
- **THEN** the requested inventory check reports the error and fails
- **AND** subsequent routine validation, tests, documentation builds and release preparation need no inventory repair or successful qualification run

### Requirement: R85 Attribute linked browser bundle bytes by dependency

When a maintainer runs manual browser cost measurement, it SHALL report exact single-file production raw and gzip bytes alongside a reproducible per-package byte breakdown from an isolated split-module attribution build, without altering the production bundle or violating manual-only qualification isolation.

#### Scenario: @j1.bundle @R85 Attribute Acme bundle contributions cleanly

- **WHEN** `mise run qualify:measure` builds the production Acme bundle and runs the isolated `SmallestModules` attribution pass
- **THEN** the report records production raw and gzip bytes from the unsplit bundle, records per-package minified bytes and shares sorted deterministically, and flags missing, empty, or negative attribution entries as invalid

#### Scenario: @j1.adopt @R85 Keep leaked Scala.js locale and timezone databases out of published POMs

- **WHEN** `moon-lander-core`, `moon-lander-config`, `moon-lander-diagnostics`, `moon-lander-logging`, `moon-lander-logging-sinks`, or `moon-lander-browser` are built and checked with `checkKyoDependencies`
- **THEN** published Scala.js POMs exclude `locales-full-currencies-db_sjs1_3` and `scala-java-time-tzdb_sjs1_3`, and the Acme browser consumer passes Chromium, Firefox, and WebKit repair checks without them

### Requirement: R86 Measure cold browser startup separately from steady-state loops

When a maintainer runs manual browser cost measurement, it SHALL measure cold page startup (module fetch/parse/eval and first `runAcme` execution) in fresh Chromium browser contexts against the production bundle separately from steady-state operation workloads, and SHALL reject invalid or mismatched runs.

#### Scenario: @j1.startup @R86 Record reproducible cold startup metrics

- **WHEN** `mise run qualify:measure` runs cold startup trials in fresh Chromium contexts using the production Acme bundle
- **THEN** each trial confirms port `8080`, origin `/defaults/acme.toml`, zero page errors, and positive finite `loadMs`, `firstRunMs`, and `totalMs`, and the report summarizes median and p95 durations separately from steady-state workloads

#### Scenario: @j1.startup @R86 Reject invalid startup samples or incompatible report formats

- **WHEN** a startup trial returns the wrong port or origin, records a non-positive duration, or compares against an older incompatible report format
- **THEN** validation fails without overwriting an existing baseline and reports the incompatible condition explicitly

### Requirement: R250 Compare mediator outcomes

When the shared kit exercises typed dispatch, each binding SHALL check the transformed reply, short circuit and aggregate failure positions while allowing concurrent completion order to differ.

#### Scenario: @j2.route @R250 Publish despite two failures

- **WHEN** the first and third subscribers fail
- **THEN** all three receive the event and both failures identify their registration positions in order

### Requirement: R251 Compare scoped actor work

When a maintainer runs the shared actor cases, both bindings SHALL verify state replies, lifecycle identity, ordered coordination, bounded delay sequences and worker selection through public APIs.

#### Scenario: @j2.observe @R251 Observe a stopped actor

- **WHEN** a subscribed scope starts an actor and it stops normally
- **THEN** start and successful end identify that same actor in order

### Requirement: R252 Compare eventing bridges

When the shared eventing cases execute, each binding SHALL check a bounded retry policy and follow a correlated command through persistence, actor state and hosted processing.

#### Scenario: @j2.ship @R252 Fulfill the order

- **WHEN** the order is accepted and hosted work catches up
- **THEN** the shipment quantity, correlation and cause match the order and the worker records progress and stops gracefully

### Requirement: R253 Bound shared qualification claims

When comparing a kit, the audit SHALL require the pinned implementation, an intact kit and exactly one matching successful observation per required ID in each runner. The report SHALL preserve the existing configuration and logging inventory and distinguish paired JVM results from local platform evidence.

#### Scenario: @j2.compare @R253 Reject a partial comparison

- **WHEN** a required ID disappears, a scenario name changes or a binding fails
- **THEN** the run fails without publishing a passing comparison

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
