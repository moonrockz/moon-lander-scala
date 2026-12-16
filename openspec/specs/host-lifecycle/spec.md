# host-lifecycle Specification

## Purpose

Run one configured command with predictable output, observable lifetime
events and a process exit code suitable for scripts.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. One command with opt-in selectors and source events. Services and signals remain open.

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
