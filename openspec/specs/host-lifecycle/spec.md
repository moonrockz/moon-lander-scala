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

When the first terminal cause is accepted, the host SHALL retain it through completion, and a later request SHALL NOT change it. The command, hooks and lifetime handlers SHALL be able to request stop and poll cancellation. A cancellation check that reports a requested stop SHALL end that operation without creating a failure. Cleanup SHALL still proceed.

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

When a hosted run finishes normally or with a recoverable failure, the launcher SHALL finalize its logging session once after the final event and fault reports. It SHALL choose the first applicable status in this order: usage or configuration (2), host or cleanup failure including timeout (1), the last application status in 0–255, success (0). Delivery failure SHALL change only success to 1. A signal SHALL NOT change the status. Machine diagnostics SHALL remain value-free JSONL on stderr.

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

An application SHALL be able to declare command line options that each set one configuration key. The value SHALL have the type that the option declares, and SHALL win over the files and the variables with the option as its source. An option without a value, a second use of an option with one value, or an option that is not declared SHALL be wrong usage. An option that the host reads itself SHALL NOT have a configuration key.

#### Scenario: @j1.select @R626 An option wins over the file and the environment

- **WHEN** the file, the variable and `--server-port 3` each set `server.port`, and the option reads a whole number
- **THEN** the key has the whole number 3 and the source `option --server-port`, and the other keys of the table stay

#### Scenario: @j1.retry @R626 Wrong use of an option

- **WHEN** a host gets `--log-level` with no value, two times or without a declaration
- **THEN** the run ends with usage status 2 and reads no file

#### Scenario: @j1.select @R626 A value that starts with a hyphen

- **WHEN** a host gets `--port=-1` or `--port -1`
- **THEN** the first one sets -1 and the second one is wrong usage

#### Scenario: @j1.enable @R626 Names that are not for the application

- **WHEN** an application declares a key for `config`, `help`, `profiles`, another name of a host option, or a name that is not lowercase words with single hyphens
- **THEN** the declaration fails with the name and the broken rule

#### Scenario: @j1.select @R626 An option cannot select a profile

- **WHEN** profiles are on and an option sets a key below `profiles`
- **THEN** the load fails and names the option

### Requirement: R641 Typed services record

The factory of a configured host SHALL run one time in each run, after the configuration is complete. Each hook and the command of that run SHALL get the one value that the factory gave.

#### Scenario: @j1.host-services @R641 One services instance for the full run

- **WHEN** a factory counts its calls, and the plan has two services and a command
- **THEN** the factory runs one time, and the two services and the command get the same instance

#### Scenario: @j1.host-services @R641 Services see the final configuration

- **WHEN** the option `--log-format json` is above a file with `log.format = "text"`, and the factory reads `log.format`
- **THEN** the factory gets `json` from the source `overrides`

### Requirement: R642 Arguments are parsed before configuration

A configured host SHALL read its arguments before it loads a configuration. A wrong argument SHALL end the run with 2, with a message and the help on standard error. Help SHALL end it with 0 and its text on standard output. Both SHALL read no file, run no factory and run no hook. `--config <path>` SHALL give exactly that path to the discovery.

#### Scenario: @j1.host-inputs @R642 Unknown option

- **WHEN** the arguments contain `--no-such-option`
- **THEN** standard error starts with a message that names the option, and then has the help. The code is 2, and no load, factory or hook runs

#### Scenario: @j1.host-inputs @R642 Help in an embedded run

- **WHEN** the arguments contain `--help`
- **THEN** standard output starts with the usage, the outcome has no fault and the code 0, and no load, factory or hook runs

#### Scenario: @j1.host-inputs @R642 Explicit configuration file

- **WHEN** the arguments contain `--config ../configs/project.yaml`
- **THEN** the discovery gets that path as the explicit file

#### Scenario: @j1.host-inputs @R642 Empty environment value

- **WHEN** the arguments contain `--environment=`
- **THEN** the run ends with a usage error and the code 2, and no load, factory or hook runs

### Requirement: R643 Environment name of a run

The name of the environment SHALL come from `--environment`, then from the variable `<PREFIX>ENVIRONMENT`, then from the default of the program. A wrong name SHALL end the run with 2 before a factory or a hook runs. A run with a name SHALL also load the files of that environment. A run with no name SHALL ask for none.

#### Scenario: @j1.host-inputs @R643 Flag wins over variable

- **WHEN** the arguments contain `--environment Staging`, and `ACME_ENVIRONMENT=Production` exists
- **THEN** the name is `Staging`

#### Scenario: @j1.host-inputs @R643 Starting environment is the default

- **WHEN** the program has the default `Production`, and `ACME_ENVIRONMENT=Staging` exists
- **THEN** the name is `Staging`, and without the variable it is `Production`

#### Scenario: @j1.host-inputs @R643 Invalid name

- **WHEN** the arguments contain `--environment ../x`, or the variable has the reserved name `local`
- **THEN** each run ends with 2, and no factory or hook runs

#### Scenario: @j1.host-inputs @R643 Environment files use the resolved name

- **WHEN** the arguments contain `--environment Staging`, and `acme.Staging.toml` is beside `acme.toml`
- **THEN** the value comes from `acme.Staging.toml`

#### Scenario: @j1.host-inputs @R643 No name gives no environment file

- **WHEN** there is no flag, no variable and no default, and `acme.Staging.toml` is beside `acme.toml`
- **THEN** the run has no name, and it asks only for `acme.toml`

#### Scenario: @j1.host-inputs @R643 Variable selects the environment file

- **WHEN** `ACME_ENVIRONMENT=Staging` exists, and `acme.Staging.toml` is beside `acme.toml`
- **THEN** the value comes from `acme.Staging.toml`

### Requirement: R644 Parsed names and exit codes

Each name and each exit code SHALL be parsed one time into its type. A refused one SHALL give an error with the input and the broken rule, and its message SHALL show control characters as escapes. `ServicePlan.add` SHALL also take the name as text. A refused name SHALL leave the plan as it was.

#### Scenario: @j1.host-names @R644 Application name with a space

- **WHEN** a program parses the application name `my tool`
- **THEN** it gets the input and the rule `CharNotAllowed(' ')`

#### Scenario: @j1.host-names @R644 Service name as text

- **WHEN** a program adds a service with the text `db`, and then one with the text `my db`
- **THEN** the first is in the plan, and the second gives `InvalidName` with the text `my db` and its rule

#### Scenario: @j1.host-names @R644 Service name with surrounding whitespace

- **WHEN** a program parses ` db`
- **THEN** it gets the input and the rule `FirstNotLetter`

#### Scenario: @j1.host-names @R644 Invisible character

- **WHEN** a program parses `db` with U+200D in it, or with one of the other invisible characters of the pinned test
- **THEN** it gets the rule `Invisible` with that character

#### Scenario: @j1.host-names @R644 Windows device name

- **WHEN** a program parses `nul.log`, or another device name of the pinned test
- **THEN** it gets the rule `DeviceName`

#### Scenario: @j1.host-names @R644 Exit code out of range

- **WHEN** a program makes an exit code of 256, -1 or 999
- **THEN** it gets `OutOfRange` with that number, and 0, 1 and 255 are accepted

#### Scenario: @j1.host-names @R644 the other rows of names_test.mbt (pinned tests)

- **WHEN** the accepted names, the first characters, the characters that a path cannot hold, the last dot and the 128 bytes of the pinned tests are parsed
- **THEN** each one gives the name or the message of its pinned row

### Requirement: R645 Unique service names

A plan SHALL refuse a service whose name is equal to a registered one after the case mapping of R35. The error SHALL have both names, the plan SHALL keep the first service, and the message SHALL say when the names differ only in letter case.

#### Scenario: @j1.host-names @R645 Two services with one name

- **WHEN** a plan has the service `db`, and the program adds another `db`
- **THEN** it gets `Duplicate`, and the plan has one `db`

#### Scenario: @j1.host-names @R645 Names that differ only in letter case

- **WHEN** a plan has `Données`, and the program adds `DONNÉES`
- **THEN** it gets `Duplicate` with both names, and `donnees` is accepted

#### Scenario: @j1.host-names @R645 Case pairs that are not symmetric

- **WHEN** a plan has `ΟΔΟΣ`, and the program adds `οδος`
- **THEN** it gets `Duplicate`, as for the other pairs of the pinned test

### Requirement: R646 The sources of a run

A configured host SHALL take each value from the highest source that has it: an option, a variable, a file, then a default. A missing or empty file SHALL be no error and change no key, and a file SHALL change only its own keys. A run whose variables and files are values SHALL have no value of its process.

#### Scenario: @j1.host-inputs @R646 Default prefix

- **WHEN** the program is `my-tool`, and `MY_TOOL_LOG__FORMAT=json` exists
- **THEN** `log.format` is `json` from the variables

#### Scenario: @j1.host-inputs @R646 Variables beat files

- **WHEN** `acme.toml` has `log.format = "text"`, and `ACME_LOG__FORMAT=json` exists
- **THEN** `log.format` is `json` from the variables

#### Scenario: @j1.host-inputs @R646 Explicit settings on every target

- **WHEN** a run gets its variables and its files as values
- **THEN** each target gives equal values and sources, and nothing of the process is in them

#### Scenario: @j1.host-inputs @R646 Map literal

- **WHEN** the variables are `Map("ACME_LOG__FORMAT" -> "json")`
- **THEN** `log.format` is `json` from the variables

#### Scenario: @j1.host-inputs @R646 Complete tree

- **WHEN** the files are a complete set with `acme.toml`
- **THEN** `log.format` is the value of that file

#### Scenario: @j1.host-inputs @R646 Mapped option overrides a file and a variable

- **WHEN** the file has `text`, the variable has `yaml`, and the arguments contain `--log-format json`
- **THEN** `log.format` is `json` from the source `overrides`

#### Scenario: @j1.host-inputs @R646 No file present

- **WHEN** there is no file, and the default of `log.format` is `text`
- **THEN** the code is 0, the file is reported as not found, and the value comes from the defaults

#### Scenario: @j1.host-inputs @R646 Empty file

- **WHEN** `acme.toml` is empty, and the default of `log.format` is `text`
- **THEN** the file is reported as loaded, and the value comes from the defaults

#### Scenario: @j1.host-inputs @R646 One-key partial file

- **WHEN** `acme.toml` has only `log.level = "debug"`, and the defaults have both keys
- **THEN** `log.level` comes from the file and `log.format` from the defaults

### Requirement: R647 Hosted service order

The three start phases SHALL each visit all services in the order of registration, and then the started event and the command SHALL follow. The three stop phases SHALL each visit the started services in the reverse order between the stopping and the stopped event. A hook that a service does not have SHALL be skipped.

#### Scenario: @j1.host-order @R647 Two services start in order

- **WHEN** A and B have the three start hooks
- **THEN** the order is A.starting, B.starting, A.start, B.start, A.started, B.started, the started event and the command

#### Scenario: @j1.host-order @R647 Two services stop in reverse order

- **WHEN** A and B started, and the command returns
- **THEN** the order is the stopping event, B.stopping, A.stopping, B.stop, A.stop, B.stopped, A.stopped and the stopped event

#### Scenario: @j1.host-order @R647 Service with only a stopping hook

- **WHEN** a service has only a `stopping` hook
- **THEN** the host calls it one time in the stop phase, and calls nothing before

#### Scenario: @j1.host-order @R647 engine table: phase order and absent hooks (pinned test)

- **WHEN** plans have no service, one with no hook, six with one hook each, and two with all hooks
- **THEN** each run has the steps of its pinned row

### Requirement: R648 Services that count as started

A service SHALL count as started after its `start` hook, or after its starting step when it has no `start` hook. Only such a service SHALL get stop hooks. A failed start SHALL skip the services after it and the command, and SHALL end with 1. A failed stop hook SHALL NOT skip another one.

#### Scenario: @j1.host-order @R648 Failure in a starting hook

- **WHEN** the `starting` hook of A fails
- **THEN** A gets no stop hook, and the reason is the failed start

#### Scenario: @j1.host-order @R648 Start phase does not reach a service without a start hook

- **WHEN** A.starting fails, and B after it has no `start` hook
- **THEN** B gets no stop hook

#### Scenario: @j1.host-order @R648 Second service fails to start

- **WHEN** A, B and C have `start` and `stop`, and B.start fails
- **THEN** C gets no hook, the command does not run, A is stopped, and the code is 1

#### Scenario: @j1.host-order @R648 Failure after all services started

- **WHEN** B.started fails
- **THEN** the command does not run, and B and then A are stopped

#### Scenario: @j1.host-order @R648 Stop failure with otherwise clean run

- **WHEN** the command returns, and B.stop fails
- **THEN** A.stop still runs, the fault is in the outcome, and the code is 1

#### Scenario: @j1.host-order @R648 the other failures of engine_wbtest.mbt (pinned tests)

- **WHEN** a start phase fails, a starting phase is not reached, or the command and each stop hook fail
- **THEN** the steps, the services that stop and the order of the faults are those of the pinned rows

### Requirement: R649 Lifetime events and stop requests

Each event SHALL occur one time, and a handler that comes later SHALL run at once, one time. A stop request SHALL let the current hook finish and skip the rest of the start. The first reason SHALL stay. A check that ends a hook or the command after a request SHALL be no failure. A stop SHALL interrupt a command that waits, and release what it holds before the stop phase.

#### Scenario: @j1.host-stop @R649 Late registration

- **WHEN** the command adds a started handler, and that handler adds another one
- **THEN** each runs at once, one time, before the next step of the command

#### Scenario: @j1.host-stop @R649 Command asks to stop

- **WHEN** the command asks to stop and returns
- **THEN** the stop phase runs one time, and the reason is the request

#### Scenario: @j1.host-stop @R649 Stop request during start

- **WHEN** A asks to stop in `start`, and B is after A
- **THEN** B gets no more hooks, the command does not run, and A gets its stop hooks

#### Scenario: @j1.host-stop @R649 Stop request after command failure

- **WHEN** the command fails, and a stop hook asks to stop
- **THEN** each stop hook and the outcome have the reason `Failed`

#### Scenario: @j1.host-stop @R649 Command polls the check

- **WHEN** the command calls `check`, an event handler asks to stop, and the command calls `check` again
- **THEN** the second call ends the command, the stop phase runs, and the code is 0

#### Scenario: @j1.host-stop @R649 Stop hook polls the check

- **WHEN** a hook of each stop phase calls `check` during a requested stop
- **THEN** that hook ends, the other ones run, and the code is 0 with no fault

#### Scenario: @j1.host-stop @R649 Command waits on input and output

- **WHEN** the command waits, and a stop is asked for
- **THEN** the wait ends, its release runs, and then the stop phase starts

#### Scenario: @j1.host-stop @R649 Stop hook reads command state

- **WHEN** the command adds three records to the state, and a `stopping` hook takes them
- **THEN** the hook gets the three records

#### Scenario: @j1.host-stop @R649 the other stop requests of engine_wbtest.mbt (pinned tests)

- **WHEN** a request comes in a start hook, before a failure, from the started event or as the raised value
- **THEN** the services that stop, the reason and the code are those of the pinned rows

### Requirement: R650 Checks that synchronous code can poll

`RunContext.cancelled` SHALL read the signals of the owner at each call, so that code which never waits sees a stop at its next check.

#### Scenario: @j1.host-stop @R650 Synchronous native code sees a signal

- **WHEN** a command that never waits polls `cancelled`, and the process gets a signal
- **THEN** a later call gives true, and the reason of the stop is that signal

#### Scenario: @j1.host-stop @R650 Embedder probe

- **WHEN** the parent reports a stop between two calls of `cancelled`
- **THEN** the first call gives false and the next one true, and the stop phase runs after the command

#### Scenario: @j1.host-stop @R650 Command stops the host

- **WHEN** a command in an enclosed run asks to stop and returns
- **THEN** the stop phase runs, and the code is 0

### Requirement: R651 Shutdown timeout

All stop hooks SHALL share one time limit that starts with the stop phase. At the limit the host SHALL interrupt the current hook, skip the other ones, give the stopped event and report a `Fault.Timeout` with the limit. The limit SHALL come from a key that the program names, then from the program, then be 30 seconds. A wrong value SHALL end the run with 2 before a service starts.

#### Scenario: @j1.host-stop @R651 Slow stop hook

- **WHEN** the limit is 100 ms, and B.stop waits for 10 seconds
- **THEN** B.stop is interrupted at 100 ms and not at 99, A.stop does not run, the stopped event occurs, and the code is 1

#### Scenario: @j1.host-stop @R651 Timeout after a signal

- **WHEN** SIGTERM starts the stop phase, and the limit ends
- **THEN** the reason is the signal, the fault is the timeout, and the code is 1

#### Scenario: @j1.host-stop @R651 Timeout from a named key

- **WHEN** the program names `app.shutdown_timeout`, and the file has `100ms`
- **THEN** a stop hook that never ends is interrupted at 100 ms, and standard error says so

#### Scenario: @j1.host-stop @R651 Named key with no value

- **WHEN** the program names the key and sets no limit, and no source has the key
- **THEN** the limit is 30 seconds

#### Scenario: @j1.host-stop @R651 Invalid value at the named key

- **WHEN** the file has `app.shutdown_timeout = "0s"`
- **THEN** the code is 2, no factory or hook runs, and the message has the key and not the value

#### Scenario: @j1.host-stop @R651 the rows of shutdown_timeout_wbtest.mbt (pinned tests)

- **WHEN** the limit ends in each stop phase, over two short hooks, or after a command that waits and releases
- **THEN** the hooks that run, the fault and the code are those of the pinned rows

### Requirement: R652 Console signals

A host that owns the signals of its process SHALL change the first one into a stop with that signal as its reason, on the JVM, Node.js and Scala Native. A second one SHALL end the process at once with the code of that signal, also while the command runs code that never waits. Node.js has one thread, so this last rule is for the JVM and Scala Native.

#### Scenario: @j1.host-signals @R652 Ctrl-C during a command

- **WHEN** a process waits in its command, and gets SIGINT
- **THEN** the command is interrupted, and each started service gets its stop hooks

#### Scenario: @j1.host-signals @R652 SIGQUIT on native

- **WHEN** a Scala Native process on Linux or macOS gets SIGQUIT
- **THEN** each started service gets its stop hooks, and there is no core dump

#### Scenario: @j1.host-signals @R652 SIGTERM on js

- **WHEN** a Node.js process gets SIGTERM
- **THEN** each started service gets its stop hooks

#### Scenario: @j1.host-signals @R652 Ctrl-Break on Windows

- **WHEN** a Scala Native process on Windows gets `CTRL_BREAK_EVENT`
- **THEN** the run stops with the reason `Quit`

#### Scenario: @j1.host-signals @R652 Ctrl-C on Windows

- **WHEN** a Scala Native process on Windows gets `CTRL_C_EVENT`
- **THEN** the run stops with the reason `Interrupt`

#### Scenario: @j1.host-signals @R652 Stop hook reads the signal

- **WHEN** a process gets SIGTERM, and a stop hook reads the reason
- **THEN** it gets `Signal(Terminate)`

#### Scenario: @j1.host-signals @R652 Two Ctrl-C presses

- **WHEN** the first SIGINT starts a slow stop hook, and a second one comes
- **THEN** the process ends at once with 130, and no other stop hook runs

#### Scenario: @j1.host-signals @R652 Second signal during synchronous native code

- **WHEN** a command computes in a loop with no wait and no check, and the process gets a signal two times
- **THEN** the process ends at once with the code of the second one

### Requirement: R653 Exit codes and their precedence

A run SHALL end with 2 for a usage or configuration error of the command or of a hook, then 1 for each other fault, then the code of the application, then 0. The last code that the application sets SHALL win. Only the first stop request SHALL be able to give a code, also when the work has ended before it. A signal SHALL give no code.

#### Scenario: @j1.host-codes @R653 Clean run

- **WHEN** each hook and the command return
- **THEN** the code is 0

#### Scenario: @j1.host-codes @R653 Configuration error

- **WHEN** the command fails with a configuration error
- **THEN** the code is 2, and the stop hooks run

#### Scenario: @j1.host-codes @R653 Unhandled command failure

- **WHEN** the command throws an exception
- **THEN** the stop hooks run, and the code is 1

#### Scenario: @j1.host-codes @R653 Application code

- **WHEN** the command sets 3, or another code from 0 to 255
- **THEN** the run ends with that code

#### Scenario: @j1.host-codes @R653 Signal wins over application code

- **WHEN** the command sets 3, and then SIGINT stops the run
- **THEN** the reason is the signal, and the code is 3, because a signal gives none

#### Scenario: @j1.host-codes @R653 Application code wins over clean stop

- **WHEN** the command asks to stop with the code 4
- **THEN** the code is 4

#### Scenario: @j1.host-codes @R653 the code tables of engine_wbtest.mbt and report_wbtest.mbt (pinned tests)

- **WHEN** codes are set and asked for in each order and in each phase, hooks fail with usage or configuration errors, and two causes meet
- **THEN** the reason and the code are those of the pinned rows, but for the code of a signal

### Requirement: R654 Unhandled failure report

A command or a hook SHALL be able to fail with a text for people, as `PublicText`. The default report SHALL write one line for each fault to standard error, with what failed and that text. An exception that the program did not turn into such a text SHALL give no text. A program SHALL be able to replace the report, which gets the faults in order and the final code.

#### Scenario: @j1.host-codes @R654 Default report

- **WHEN** the command fails with the text `build.invalid_timeout`
- **THEN** standard error is `Command failed: build.invalid_timeout`, and the code is 1

#### Scenario: @j1.host-codes @R654 An exception has no text for people

- **WHEN** the command throws an exception whose message has a secret
- **THEN** standard error is `Command failed`, and the secret is in no output

#### Scenario: @j1.host-codes @R654 Each fault says what failed and why

- **WHEN** a hook, a worker and an event handler fail with the text `disk full`
- **THEN** each line names the service and the phase, or the event, and ends with `disk full`

#### Scenario: @j1.host-codes @R654 Usage text (pinned test)

- **WHEN** the command fails with the usage text `bad option`
- **THEN** standard error is `Invalid command usage: bad option`, and the code is 2

#### Scenario: @j1.host-codes @R654 custom async report receives failures in order with final code (pinned test)

- **WHEN** the command and two stop hooks fail, and the program has its own report
- **THEN** it gets the three texts in that order, and each with the final code

### Requirement: R655 Subcommands and the options of the host

A program SHALL describe its options and subcommands before a run. The factory of a run SHALL get the selected command and each typed value. An option SHALL be known only to its command, and a shared option also below it. The host options `--config`, `--environment`, `--profiles` and `--no-profiles` SHALL be shared and SHALL NOT enter the configuration. A program SHALL be able to take each of them out and use its name. `--version` SHALL end a run as help does.

#### Scenario: @j1.command-line @R655 Command reads its subcommand

- **WHEN** a program has the subcommand `build`, and the arguments are `build`
- **THEN** the parse result of the run has `build` as its selected command

#### Scenario: @j1.command-line @R655 Version in an embedded run

- **WHEN** a program has a version, and the arguments start with `--version` or `-V`
- **THEN** standard output has only the version, the code is 0, and no load, factory or hook runs

#### Scenario: @j1.command-line @R655 Environment flag after a subcommand

- **WHEN** the arguments are `build --environment Staging`
- **THEN** the environment is `Staging`, and the configuration has no key `environment`

#### Scenario: @j1.command-line @R655 Custom command composes active standard flags

- **WHEN** a program takes `--environment` out of the standard flags and has its own option with that name
- **THEN** the program gets the value of its option, the host selects no environment, and an empty set of standard flags has no options

#### Scenario: @j1.command-line @R655 deeper explicit values win while subcommand defaults keep the explicit ancestor (pinned test)

- **WHEN** the root and `build` each have an option for `log.format`, and the one of `build` has a default
- **THEN** the explicit value of `build` wins, and its default does not hide the explicit value of the root

#### Scenario: @j1.command-line @R655 an option of one command is unknown in another one

- **WHEN** an option of `build` comes after `clean`, or an option of the root that is not shared comes after `build`
- **THEN** the run ends with 2 and names the option

#### Scenario: @j1.command-line @R655 all standard flags are global through nested subcommands (pinned test)

- **WHEN** the standard flags are between and after the words `build release`
- **THEN** each of them has its effect, and lists of profiles keep their order

#### Scenario: @j1.command-line @R655 each standard flag fills only its discovery field (pinned test)

- **WHEN** the arguments have none or one of the standard flags
- **THEN** the other fields of the discovery options stay as they were

#### Scenario: @j1.command-line @R655 each empty or missing standard value is a usage error (pinned test)

- **WHEN** a standard option has no value or an empty one
- **THEN** the run ends with 2 and names the option

#### Scenario: @j1.command-line @R655 StandardFlags is immutable and omits only the requested flag (pinned test)

- **WHEN** a program takes one flag out of the full set
- **THEN** the new set has the others, and the full set still has all

### Requirement: R656 Only explicit values of the command line enter the configuration

A value from an argument, or from the variable that its option names, SHALL go into the configuration at the key of that option, above the files and the variables of the configuration. An argument SHALL win over the variable. A default SHALL go only to the program. An option without a key SHALL NOT change the configuration.

#### Scenario: @j1.command-line @R656 Argparse default does not hide a file value

- **WHEN** `--log-format` has the default `text`, the file sets `log.format = "json"`, and the option is not in the arguments
- **THEN** the configuration has `json` from the file, and the program reads the default `text` of its option

#### Scenario: @j1.command-line @R656 Unmapped option

- **WHEN** the arguments contain `--dry-run`, which has no key
- **THEN** the program gets true, and the configuration has no key from it

### Requirement: R657 Types of the values of the command line

A flag SHALL give a boolean, a count a whole number, and a list option a list, also with one item. An option with one value SHALL give what its reader makes, and a text stays a text. A count of zero from a variable SHALL stay a number. Each value SHALL be read one time. A reader or a key SHALL be able to refuse a value with a rule. Then the run SHALL end with 2 before any load, factory, hook or command.

#### Scenario: @j1.command-line @R657 Count flag

- **WHEN** the count `-v` has the key `log.verbosity`, and the arguments contain `-vvv`
- **THEN** the configuration has the whole number 3

#### Scenario: @j1.command-line @R657 Append with one value and a custom parser

- **WHEN** a list option reads whole numbers, and the arguments give `42`
- **THEN** the configuration has a list with the whole number 42

#### Scenario: @j1.command-line @R657 Explicit variable value

- **WHEN** the variable of an option has the value `yaml`, and a file has another one
- **THEN** the configuration has `yaml` from the source `overrides`

#### Scenario: @j1.command-line @R657 Zero count from a variable

- **WHEN** the variable of a count is `0`, and the one of a flag is `false`
- **THEN** the configuration has the whole number 0 and the boolean false, and a function for the key gets the number 0

#### Scenario: @j1.command-line @R657 Global and selected subcommand mappings

- **WHEN** a shared option is before or after `build release`, and `release` has an option of its own
- **THEN** the configuration has both values, the shared one is read one time, and a command that is not selected gives nothing

#### Scenario: @j1.command-line @R657 Custom parser failure

- **WHEN** the reader of `--port` refuses the value
- **THEN** the fault and standard error have the option and the rule, the code is 2, and nothing else runs

#### Scenario: @j1.command-line @R657 mapped flags counts set and append preserve their types (pinned test)

- **WHEN** flags, counts, single values and lists are in one command line, also as `--no-cache` and as the group `-cvp80`
- **THEN** each has its type in the configuration

#### Scenario: @j1.command-line @R657 custom parsers convert each append text and scalar text with typed configuration values (pinned test)

- **WHEN** a single value and a list read whole numbers
- **THEN** the configuration has the number and the list of numbers, and a wrong item ends the run with 2

#### Scenario: @j1.command-line @R657 Env values count as explicit with the same flag count set and append types (pinned test)

- **WHEN** the variables of a flag, a count, a single value and a list are set
- **THEN** each has the same type as from an argument, and an argument wins over the variable

#### Scenario: @j1.command-line @R657 a count is never below zero

- **WHEN** a number becomes the count of an option
- **THEN** a number below zero is refused

#### Scenario: @j1.command-line @R657 the count of an option is how often it is written

- **WHEN** a count is written in a group and alone
- **THEN** its value is the sum

#### Scenario: @j1.command-line @R657 a variable with a wrong value is wrong usage that names the variable

- **WHEN** a variable has no word for a flag, a count below zero or a text for a whole number
- **THEN** the run ends with 2 and names the variable and the rule

### Requirement: R658 Help and the messages about wrong usage

Help SHALL show the usage of the selected command, its text, its subcommands and each option that it can read, with the short name, the negation and the variable. `--help` SHALL end the reading of arguments at once. A message about wrong usage SHALL name the option or the place of the argument, and SHALL come before the help of the command. It SHALL NOT have a text that the user gave as a value.

#### Scenario: @j1.command-line @R658 no message has a value that the user wrote

- **WHEN** a secret is the value of an unknown option, of a flag, of a number, or an argument that no option takes
- **THEN** the message names the option or the place of the argument, and has no part of the secret

#### Scenario: @j1.command-line @R658 help comes at once, so it does not matter what follows it

- **WHEN** a wrong argument comes after `--help`, or before it
- **THEN** the first run shows the help, and the second one ends with 2

#### Scenario: @j1.command-line @R658 a wrong standard option shows the help of the selected command

- **WHEN** `build` is selected, and `--environment` has a wrong name or the profile options conflict
- **THEN** the help after the message is the one of `build`

#### Scenario: @j1.command-line @R658 nothing after two hyphens is an option

- **WHEN** `--` is the last argument, or an option comes after it
- **THEN** the first run goes on, and the second one ends with 2 and names the place of the argument

#### Scenario: @j1.command-line @R658 a record of wrong usage has the message

- **WHEN** a program writes JSON records to standard error, and an argument is wrong
- **THEN** standard error has one record, which has the message

#### Scenario: @j1.command-line @R658 an empty command uses the application name and rejects extra arguments (pinned test)

- **WHEN** a program with no options of its own gets the argument `extra`
- **THEN** the run ends with 2, and its help has the name of the program

#### Scenario: @j1.command-line @R658 help shows each name, the variable and the negation of an option

- **WHEN** a program has options with short names, variables and a negation
- **THEN** each line of the help has them

### Requirement: R659 A description that no user can write is refused

A program SHALL get an error before a run when two options that one command can read have the same name, when two subcommands at one place have the same name, or when an option has the name of help or version. The error SHALL have the command and the name. The type of a name SHALL refuse a text that no user can write.

#### Scenario: @j1.command-line @R659 a description with two options or commands of one name is refused

- **WHEN** two options have one long name, one short name or one negated name, also through a shared option
- **THEN** the description fails with the path of the command and the name

#### Scenario: @j1.command-line @R659 a name that no user can write is refused

- **WHEN** a short name is no ASCII letter or digit, a variable name has `=`, or a command name has an uppercase letter
- **THEN** the type refuses the text
