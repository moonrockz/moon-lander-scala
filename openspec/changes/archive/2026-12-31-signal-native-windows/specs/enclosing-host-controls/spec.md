# Spec Delta

## MODIFIED Requirements

### Requirement: R364 Explicit signal ownership

`ProcessSignals.platform` SHALL take the signals of the process for one run, or refuse. The first signal SHALL ask for a graceful stop with its kind. A second one SHALL end the process at once with its own code. The release SHALL give back what was there before and ignore a late signal. With an external probe the owner SHALL keep the signals and the escalation, and repeated reads of one signal SHALL NOT count as new signals.

#### Scenario: @j1.probe @R364 Repeated external reads

- **WHEN** a command and three stop hooks each read the same external Interrupt 100 times
- **THEN** there is one graceful stop, each stop hook runs once and the selected code is 130

#### Scenario: @j1.stop @R364 Existing default signal policy

- **WHEN** a process gets a second handled signal while a stop hook is slow
- **THEN** it ends at once with the code of the second signal, also when the two differ, and no later hook runs

#### Scenario: @j1.stop @R364 A first signal of the process (pinned test)

- **WHEN** a process with the services `a` and `b` gets one signal while its command waits
- **THEN** each stop hook runs once in reverse order with the reason of that signal, and the process ends with 130, 143 or 131

#### Scenario: @j1.stop @R364 The signals of each platform (pinned test)

- **WHEN** a run takes the signals
- **THEN** Node.js has listeners for SIGINT, SIGTERM and SIGQUIT, or on Windows for SIGINT, SIGHUP and SIGBREAK, for Interrupt, Terminate and Quit in this order
- **AND** Scala Native has actions for SIGINT, SIGTERM and SIGQUIT, or on Windows a handler for Ctrl+C, the close of the console and Ctrl+Break in the same order
- **AND** the JVM has handlers for SIGINT and SIGTERM

#### Scenario: @j1.stop @R364 The close of a Windows console

- **WHEN** a Scala Native program on Windows has the signals and its console closes
- **THEN** the run gets Terminate, and its stop hooks run until the process ends or the time limit of Windows is over

#### Scenario: @j1.stop @R364 Other signals keep their action (pinned test)

- **WHEN** a Scala Native program has the signals and gets a hangup, or on Windows the event of a logoff or of a shutdown
- **THEN** the adapter leaves the action of that signal as it was

#### Scenario: @j1.stop @R364 One owner

- **WHEN** a run asks for the signals while another run has them, or one of them is refused
- **THEN** it gets a refusal and changes nothing, and a run after the release can take them

#### Scenario: @j1.stop @R364 A signal at the edge of a hold

- **WHEN** a signal comes in the middle of an installation, or its handler starts in one run and goes on after the next run has the signals
- **THEN** the release still gives back everything that the installation took, and the late handler does nothing to the next run

#### Scenario: @j1.stop @R364 No process

- **WHEN** a Scala.js program in a runtime with no `process` asks for the signals
- **THEN** it gets a refusal
