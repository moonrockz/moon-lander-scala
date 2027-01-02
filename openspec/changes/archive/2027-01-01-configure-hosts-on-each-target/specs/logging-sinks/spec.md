# Spec Delta

## ADDED Requirements

### Requirement: R625 A signal of the system and the log of a host

On the JVM, on Node.js and on Scala Native a host with a log session SHALL stop at the first signal that the system sends to its process, run its stop hooks and write the accepted records before the process ends. The exit code SHALL be 0 when no fault came. A second signal SHALL end the process at once with the status of that signal.

#### Scenario: @j1.hosted-logs @R625 a first signal stops gracefully and the stop hook logs reach the outputs

- **WHEN** a program on Linux or macOS waits in its command and gets a signal that the target can receive
- **THEN** the command ends, the console and the file have each stop hook in order, the exit code is 0, and no writer owns the files

#### Scenario: @j1.hosted-logs @R625 a second signal still ends the process at once

- **WHEN** a stop hook waits after the first signal and a second one comes
- **THEN** the process ends with 130, 131 or 143, and no later hook runs

#### Scenario: @j1.hosted-logs @R625 Parent-owned non-yielding worker

- **WHEN** SIGINT or SIGTERM comes while a command reads the stop request without giving up its thread, on Node.js in a worker whose parent thread has the listeners
- **THEN** the program stops with that signal as its reason, writes its records before the telemetry stops, and the listeners of the parent are the same ones as before

### Requirement: R628 A host takes its log session from its configuration

On the JVM, on Node.js and on Scala Native a host SHALL parse its arguments and load its configuration before it opens the log session that the configuration describes. A run that ends before that SHALL write no log file, SHALL write only its usage to standard output, and SHALL write a problem to standard error. Such a run SHALL end with 0 after `--help` and with 2 after wrong usage or a refused configuration.

#### Scenario: @j1.configured-logs @R628 Help and invalid config create no log files or lock markers

- **WHEN** a program gets `--help` beside a malformed file, or a file that is malformed or has the unknown key `logging.console.colour` beside a file output
- **THEN** help shows `--log-level` and ends with 0, each other run ends with 2 and names `acme.toml` or the key on standard error, and the directory has no new entry

#### Scenario: @j1.configured-logs @R628 CLI override controls session filtering and file output end to end

- **WHEN** the file has the level `Warning` and a JSON Lines file output, and the program gets `--log-level Debug` and writes a debug event
- **THEN** the console and the file have the event with its context, the exit code is 0, and no writer owns the files

#### Scenario: @j1.configured-logs @R628 Post-config session preserves drain, signal, and completion guarantees

- **WHEN** a configured run gets a signal while its command runs, its factory or a hook fails, or its shutdown runs out of time
- **THEN** its session is closed with each accepted record written, the code is that of a run with no configuration, and the completion function gets the result and the report one time

#### Scenario: @j1.configured-logs @R628 a refused run has one report in the chosen format

- **WHEN** a run is refused before its session opens, with the direct format text or JSON Lines
- **THEN** standard error has one text, or one JSON record in each line, and the completion function gets no report of a session

#### Scenario: @j1.configured-logs @R628 a stalled output does not keep a program that only shows its usage

- **WHEN** a write of the usage does not end
- **THEN** the run ends after 1 second
