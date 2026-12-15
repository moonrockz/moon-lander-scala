# host-lifecycle Specification

## Purpose

Run one configured command with predictable output, observable lifetime
events and a process exit code suitable for scripts.

This partial J1 specification tracks the upstream revision pinned in
`openspec/port.yaml`. Single command with source and lifetime events. Services and signal handling remain open.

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
