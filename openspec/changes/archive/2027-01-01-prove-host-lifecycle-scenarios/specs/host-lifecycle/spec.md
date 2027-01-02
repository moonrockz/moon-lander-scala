# Spec Delta

## ADDED Requirements

### Requirement: R641 Typed services record

The factory of a configured host SHALL run one time in each run, after the configuration is complete. Each hook and the command of that run SHALL get the one value that the factory gave.

#### Scenario: @j1.host-services @R641 One services instance for the full run

- **WHEN** a factory counts its calls, and the plan has two services and a command
- **THEN** the factory runs one time, and the two services and the command get the same instance

#### Scenario: @j1.host-services @R641 Services see the final configuration

- **WHEN** the option `--log-format json` is above a file with `log.format = "text"`, and the factory reads `log.format`
- **THEN** the factory gets `json` from the source `overrides`

### Requirement: R642 Arguments are parsed before configuration

A configured host SHALL read its arguments before it loads a configuration. A wrong argument SHALL end the run with 2 and the usage on standard error. Help SHALL end it with 0 and its text on standard output. Both SHALL read no file, run no factory and run no hook. `--config <path>` SHALL give exactly that path to the discovery.

#### Scenario: @j1.host-inputs @R642 Unknown option

- **WHEN** the arguments contain `--no-such-option`
- **THEN** standard error starts with the usage, the code is 2, and no load, factory or hook runs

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

## MODIFIED Requirements

### Requirement: R39 Preserve the first stop reason

When the first terminal cause is accepted, the host SHALL retain it through completion, and a later request SHALL NOT change it. The command, hooks and lifetime handlers SHALL be able to request stop and poll cancellation. A cancellation check that reports a requested stop SHALL end that operation without creating a failure. Cleanup SHALL still proceed.

#### Scenario: @j1.stop @R39 Late request

- **WHEN** a stop hook requests shutdown after the command has failed
- **THEN** subsequent hooks and the outcome still identify command failure and teardown occurs only once

#### Scenario: @j1.stop @R39 Request followed by failure

- **WHEN** a service requests shutdown in start and fails before returning
- **THEN** the reason remains Requested, the fault changes the exit to 1 and that service gets no stop hooks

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
