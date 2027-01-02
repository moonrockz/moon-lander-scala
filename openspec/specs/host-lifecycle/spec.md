# host-lifecycle Specification

## Purpose

Run a configured command with predictable lifetime events and an exit
status suitable for scripts. R6 describes the one-shot host. The opt-in
service runner uses R35–R42 to supervise work, delay readiness until
startup succeeds and release resources before reporting the outcome.

This partial J1 specification tracks the revision pinned in
`openspec/port.yaml`. The service runner supports JVM, JS and Native.
The dedicated JVM worker owns process signals. See `enclosing-host-controls` for
per-run controls, returning completion and the process signals of each target (R364).

## Requirements

### Requirement: R5 Parse before loading

When invoked, the host SHALL parse arguments before reading configuration.
It SHALL support help and a single explicit file selection. Invalid usage
SHALL end with exit code 2 and a usage message on standard error.
Help SHALL print usage to standard output and exit with code 0.
Neither path SHALL read configuration, start the host or invoke the command.

#### Scenario: @j1.start @R5 Ask for help

- **WHEN** the operator passes --help or -h beside a malformed hello.toml
- **THEN** usage is printed and no file is read

#### Scenario: @j1.recover @R5 Invalid arguments

- **WHEN** the operator passes an unknown flag, a bare --config or --config=
- **THEN** usage fails before the first file read

### Requirement: R6 Observe a single command

When binding succeeds, the host SHALL emit a source selection for each bound
field, emit Started, invoke the command once, then emit Stopping and Stopped
once in order on success or command failure. Each event SHALL identify the
application and omit configured values. The host SHALL keep these events
off standard output.

#### Scenario: @j1.observe @R6 Successful run

- **WHEN** hello binds Ada from HELLO_GREETING__NAME
- **THEN** standard output is exactly one line reading `Hello, Ada!`
- **AND** an observer sees the variable origin, Started, Stopping and Stopped in order
- **AND** the process exits with code 0

#### Scenario: @j1.recover @R6 Command fails

- **WHEN** the command returns a typed failure or throws a nonfatal exception after Started
- **THEN** the observer sees Stopping and Stopped exactly once
- **AND** the process reports the failure on standard error without configured values or raw exception details and exits with code 1

### Requirement: R7 Configuration failure and retry

If loading or binding fails, the host SHALL report a value-free diagnostic
on standard error and exit with code 2 before the command or lifetime events.
Each new run SHALL obtain a fresh input snapshot.

#### Scenario: @j1.recover @R7 Fix a missing explicit file

- **WHEN** --config other.toml selects a missing file
- **THEN** the operator sees the path, empty standard output and exit code 2
- **AND** a new run after creating the file with the name Grace prints `Hello, Grace!` and exits with code 0

### Requirement: R26 Parse opted-in selectors before loading

When the host registers discovery options, it SHALL parse one
`--environment`, repeated `--profiles` lists in order or a conflicting
`--no-profiles` alongside R5 arguments. Profile lists SHALL split at
commas, trim ASCII whitespace and reject empty or invalid names.
Usage errors and help SHALL perform no configuration I/O. With no
profile policy, valid registered profile options SHALL report that
they were ignored and leave profile processing off.

#### Scenario: @j1.select @R26 Repeated lists

- **WHEN** check receives --profiles metrics,common --profiles=tracing
- **THEN** discovery receives metrics, common and tracing in order as one explicit selection

#### Scenario: @j1.retry @R26 Invalid syntax or conflict

- **WHEN** check receives --profiles=, --profiles metrics,,common or both --profiles metrics and --no-profiles
- **THEN** the run returns usage status 2 without reading files or emitting lifetime events

#### Scenario: @j1.select @R26 Help

- **WHEN** check receives --profiles metrics --help beside malformed files
- **THEN** help returns status 0 without loading settings

#### Scenario: @j1.enable @R26 Disabled registration

- **WHEN** the host registers profile flags without enabling the policy and receives --profiles metrics
- **THEN** it reports the ignored selection and reads no profile file

### Requirement: R35 Register a service once

When a developer registers a service, the host SHALL preserve registration order and reject invalid or case-equivalent names without changing the prior plan. Names SHALL start with XID_Start, continue with XID_Continue, hyphen or dot, fit 128 UTF-8 bytes and exclude invisible characters, trailing dots and Windows device basenames per the pinned host contract. Comparison SHALL use the pinned per-character uppercase then lowercase mapping without normalization.

#### Scenario: @j1.register @R35 Conflicting registrations

- **WHEN** the developer registers db.primary followed by DB.Primary
- **THEN** the second registration reports a duplicate identifying both names and the first plan remains runnable

#### Scenario: @j1.register @R35 Portable identity

- **WHEN** a developer tries données, CON.log, a trailing dot and a 129-byte identifier
- **THEN** only données succeeds

### Requirement: R36 Start a configured worker

When startup succeeds, the host SHALL publish value-free sources before the starting, start and started passes, run each pass in registration order, skip absent hooks, then publish Started. It SHALL invoke the command once only if no stop is pending after Started handlers return. All phases SHALL share the same per-run application state. Each lifetime event SHALL occur at most once and handlers registered after an event SHALL observe it immediately.

#### Scenario: @j1.ready @R36 Two dependencies

- **WHEN** A and B supply every hook
- **THEN** A.starting, B.starting, A.start, B.start, A.started and B.started precede Started and the command
- **AND** a late Started handler runs once without publishing Started again

#### Scenario: @j1.ready @R36 Stop from a readiness handler

- **WHEN** a Started handler requests shutdown
- **THEN** Started occurs once, the command is skipped, eligible services stop and the reason is Requested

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

### Requirement: R38 Supervise background work

While a hosted command runs, the host SHALL supervise its background work. A worker failure SHALL stop the run and remain observable. On stop, the host SHALL interrupt suspended work, run its finalizers before service teardown and leave no live cooperative child after return. A normal worker return SHALL leave the command running.

#### Scenario: @j1.work @R38 Failed worker

- **WHEN** one worker fails while its sibling and the command wait
- **THEN** both suspended operations release their resources before the first stop hook and the process exits 1

#### Scenario: @j1.work @R38 Asynchronous resource release

- **WHEN** a worker fails while the suspended command owns a resource whose asynchronous release waits on a gate
- **THEN** Stopping is absent until the gate opens and the release completes exactly once before Stopping

### Requirement: R39 Preserve the first stop reason

When the first terminal cause is accepted, the host SHALL retain it through completion and make repeated requests idempotent. The command, hooks and lifetime handlers SHALL be able to request stop and poll cancellation. A cancellation check that reports a requested stop SHALL end that operation without creating a failure. Cleanup SHALL still proceed.

#### Scenario: @j1.stop @R39 Late request

- **WHEN** a stop hook requests shutdown after the command has failed
- **THEN** subsequent hooks and the outcome still identify command failure and teardown occurs only once

#### Scenario: @j1.stop @R39 Request followed by failure

- **WHEN** a service requests shutdown in start and fails before returning
- **THEN** the reason remains Requested, the fault changes the exit to 1 and that service gets no stop hooks

### Requirement: R40 Stop services within one deadline

When shutdown starts, the host SHALL publish Stopping, run stopping, stop and stopped in separate reverse-registration passes over eligible services, then publish Stopped. It SHALL report each hook failure and continue. The stop phase SHALL share one 30-second default budget, overridable by the application then by a selected configuration key. Expiry SHALL interrupt the active hook, skip remaining hooks, report timeout and still publish Stopped.

#### Scenario: @j1.stop @R40 Partial failure and shared budget

- **WHEN** B.stopping fails, A.stopping spends 60 ms and B.stop blocks under a 100 ms budget
- **THEN** B.stop has only 40 ms left, both failures are reported and no later hook runs

#### Scenario: @j1.stop @R40 Apply defaults only when absent

- **WHEN** the builder sets 5 seconds and selects server.shutdown_timeout
- **THEN** an absent setting retains 5 seconds and an explicit 100ms setting selects 100 milliseconds

#### Scenario: @j1.stop @R40 Reject invalid settings before startup

- **WHEN** the selected shutdown key has value 0s
- **THEN** the process exits 2 without opening a log file or running any service hook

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

### Requirement: R626 An option of the application sets a configuration value

An application SHALL be able to declare command line options that each set one configuration key. The value SHALL have the rules for the text of an environment variable, and SHALL win over the files and the variables with the option as its source. An option without a value, a second value for it or an option that is not declared SHALL be wrong usage. An option that the host reads itself SHALL NOT be declared.

#### Scenario: @j1.select @R626 An option wins over the file and the environment

- **WHEN** the file, the variable and `--server-port 3` each set `server.port`
- **THEN** the key has the whole number 3 and the source `option --server-port`, and the other keys of the table stay

#### Scenario: @j1.retry @R626 Wrong use of an option

- **WHEN** a host gets `--log-level` with no value, two times or without a declaration
- **THEN** the run ends with usage status 2 and reads no file

#### Scenario: @j1.select @R626 A value that starts with a hyphen

- **WHEN** a host gets `--port=-1` or `--port -1`
- **THEN** the first one sets -1 and the second one is wrong usage

#### Scenario: @j1.enable @R626 Names that are not for the application

- **WHEN** an application declares `config`, `help`, `profiles`, another name of a host option, or a name that is not lowercase words with single hyphens
- **THEN** the declaration fails with the name and the broken rule

#### Scenario: @j1.select @R626 An option cannot select a profile

- **WHEN** profiles are on and an option sets a key below `profiles`
- **THEN** the load fails and names the option
