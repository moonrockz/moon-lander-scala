## MODIFIED Requirements

### Requirement: R159 Signal stop

The suite SHALL send a signal that asks for a stop to a hosted hub program of this port and to each ASP.NET Core hub while an official JavaScript client is connected. The server SHALL end with the exit code 0. The client SHALL reconnect after a Close message from our program, and after a lost connection from ASP.NET Core. If a check fails or the server does not end, then the suite SHALL fail and name the run. R169 names the signals of each system.

#### Scenario: @j34.signal @R159 SIGTERM to our hub program
- **WHEN** the suite sends SIGTERM to the hosted hub program of this port after the official JavaScript client completed an invocation
- **THEN** the client reports a reconnect after a Close message, and the program ends with the exit code 0

#### Scenario: @j34.signal @R159 SIGINT to an ASP.NET Core hub
- **WHEN** the suite sends SIGINT to the ASP.NET Core hub of .NET 10 after the official JavaScript client completed an invocation
- **THEN** the client reports a reconnect after a lost connection, the hub ran on a .NET 10 runtime, and it ends with the exit code 0

#### Scenario: @j34.signal @R159 Runs of the signal leg
- **WHEN** the suite lists its signal runs
- **THEN** the list holds an interrupt and a terminate run for the hub program of this port and for each of the two ASP.NET Core hubs, six runs in all

#### Scenario: @j34.signal @R159 Server that ends with another code
- **WHEN** the server of a signal run ends with the exit code 143 after the signal
- **THEN** the run fails, and the failure names the exit code

#### Scenario: @j34.signal @R159 Server that ignores the signal
- **WHEN** neither the client nor the server of a signal run ends within 15 seconds after the signal
- **THEN** the run fails, and the failure says that the server still runs

#### Scenario: @j34.signal @R159 Reconnect for the other cause
- **WHEN** the client of a signal run against our program reports a reconnect after a lost connection
- **THEN** the run fails, and the failure names the check that the client did not pass and the one that it reported

#### Scenario: @j34.signal @R159 Client that does not reconnect
- **WHEN** the client of a signal run reports that its connection closed for good
- **THEN** the run fails, and the failure names that check and the reason of the client

#### Scenario: @j34.signal @R159 Host that is not Linux
- **WHEN** the suite runs on a system that is not Linux, macOS or Windows with every pair and every silent run passed
- **THEN** it lists each of the six signal runs as not run, with the reason, the summary counts no signal run as passed, and the task ends with the exit code 0

#### Scenario: @j34.signal @R159 Only signal runs on a host that is not Linux
- **WHEN** the suite is asked for one signal run and nothing else, on a system that does not run it
- **THEN** the task ends with a nonzero exit code, because no run ran

#### Scenario: @j34.signal @R159 Signal runs that are required
- **WHEN** the suite runs with `--require-signal-runs linux` and the runner reads another system than Linux
- **THEN** the task ends with a nonzero exit code, and its report names each signal run with both systems

## ADDED Requirements

### Requirement: R169 Signals of each system

On Linux and macOS the suite SHALL send SIGINT and SIGTERM. On Windows it SHALL send Ctrl+C for the interrupt to a server in a console of its own, and SHALL report each terminate run as not run, because it has no way to send the event of SIGTERM there. On each other system it SHALL report each signal run as not run. A server of a signal run SHALL start with these signals at their default action.

#### Scenario: @j35.signal @R169 Signals on macOS
- **WHEN** the suite runs its signal runs on macOS
- **THEN** it sends SIGINT and SIGTERM with `kill` as on Linux, and each of the six runs runs

#### Scenario: @j35.signal @R169 Ctrl+C on Windows
- **WHEN** the suite runs the interrupt run of the hub program of this port on Windows
- **THEN** it sends Ctrl+C to the console of the program, the client reports a reconnect after a Close message, and the program ends with the exit code 0

#### Scenario: @j35.signal @R169 Terminate runs on Windows
- **WHEN** the suite runs on Windows with `--require-signal-runs windows` and each run that ran passed
- **THEN** it lists the three terminate runs as not run with the reason, counts three signal runs as passed, and the task ends with the exit code 0

#### Scenario: @j35.signal @R169 Only a terminate run on Windows
- **WHEN** the suite is asked on Windows for one terminate run and nothing else
- **THEN** the task ends with a nonzero exit code, because no run ran

#### Scenario: @j35.signal @R169 Server whose parent ignores the interrupt
- **WHEN** the runner inherited an ignored SIGINT on Linux or macOS, or an ignored Ctrl+C on Windows
- **THEN** the server of a signal run still takes the interrupt and stops

#### Scenario: @j35.signal @R169 Sender with no host
- **WHEN** the program that sends Ctrl+C is given a process ID that is no host of a server
- **THEN** it ends with a nonzero exit code, and a run with such a sender fails and says that the signal was not sent

#### Scenario: @j35.signal @R169 Required system that the runner does not read
- **WHEN** the suite runs with `--require-signal-runs windows` on a runner that reads Linux
- **THEN** no signal run starts a process, and the task ends with a nonzero exit code
