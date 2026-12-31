## ADDED Requirements

### Requirement: R159 Signal stop

The suite SHALL send SIGINT and SIGTERM to a hosted hub program of this port and to each ASP.NET Core hub while an official JavaScript client is connected. The server SHALL end with the exit code 0. The client SHALL reconnect after a Close message with no error from our program, and after a lost connection from ASP.NET Core. If a check fails or the server does not end, then the suite SHALL fail and name the run. On a host that is not Linux the suite SHALL report each run as not run.

#### Scenario: @j34.signal @R159 SIGTERM to our hub program
- **WHEN** the suite sends SIGTERM to the hosted hub program of this port after the official JavaScript client completed an invocation
- **THEN** the client reports a reconnect with no error, and the program ends with the exit code 0

#### Scenario: @j34.signal @R159 SIGINT to an ASP.NET Core hub
- **WHEN** the suite sends SIGINT to the ASP.NET Core hub of .NET 10 after the official JavaScript client completed an invocation
- **THEN** the client reports a reconnect after a lost connection, the hub ran on a .NET 10 runtime, and it ends with the exit code 0

#### Scenario: @j34.signal @R159 Runs of the signal leg
- **WHEN** the suite lists its signal runs
- **THEN** the list holds SIGINT and SIGTERM for the hub program of this port and for each of the two ASP.NET Core hubs, six runs in all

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
- **WHEN** the suite runs on Windows with every pair and every silent run passed
- **THEN** it lists each of the six signal runs as not run, with the reason, the summary counts no signal run as passed, and the task ends with the exit code 0

#### Scenario: @j34.signal @R159 Only signal runs on a host that is not Linux
- **WHEN** the suite is asked on Windows for one signal run and nothing else
- **THEN** the task ends with a nonzero exit code, because no run ran

#### Scenario: @j34.signal @R159 Signal runs that are required
- **WHEN** the suite runs with `--require-signal-runs` and a signal run is not run
- **THEN** the task ends with a nonzero exit code and names that run
