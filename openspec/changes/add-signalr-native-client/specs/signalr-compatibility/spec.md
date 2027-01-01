## MODIFIED Requirements

### Requirement: R146 One scenario list

The compatibility suite SHALL describe each scenario one time, as data, with the lowest .NET version that it needs. The suite SHALL run each scenario on every pair of a Moon-Lander side and a supported partner where both sides support it. If a pair runs no scenario, or an expected scenario gives no result, then the suite SHALL fail and SHALL name the pair.

#### Scenario: @j33.scenarios @R146 Scenario set
- **WHEN** the suite lists its scenarios
- **THEN** the list holds invoke with a result, non-blocking send, server stream, upload stream, stream cancel, regular cancel, others, group, others in group, user, client result, invalid arguments, unknown method, a message in fragments, Close with a reconnect hint, keep-alive timeout, and server stop

#### Scenario: @j33.scenarios @R146 Pairs of the matrix
- **WHEN** the suite lists its pairs
- **THEN** the list holds our server with our JVM client, with our Scala Native client, with our Scala.js client in Node.js, in Bun and in Chromium, with the two .NET clients and with the four official JavaScript clients, and each of the two ASP.NET Core hubs with our JVM client, with our Scala Native client and with our Scala.js client in Node.js and in Bun, nineteen pairs in all

#### Scenario: @j33.scenarios @R146 Missing pair
- **WHEN** a pair of the matrix runs no scenario
- **THEN** the suite fails and names the pair

#### Scenario: @j33.scenarios @R146 Scenario with no result
- **WHEN** the client of a pair ends without a result line for the group scenario
- **THEN** the suite fails and names the pair and that scenario

### Requirement: R158 Silent server

The suite SHALL run each client program of this port (JVM, Scala Native, Node.js, Bun) against a server that stays silent. Against a server that sends nothing after the WebSocket opened, the start SHALL fail at the handshake timeout. Against a server that sends nothing after its handshake response, the connection SHALL end at the server timeout, and a cancelled invocation SHALL end at once. If a silent check fails or gives no result, then the suite SHALL fail and SHALL name the client and the check.

#### Scenario: @j33.silent @R158 Server that sends nothing after the upgrade
- **WHEN** a client with a handshake timeout of two seconds starts a connection to a server that accepts the WebSocket and sends nothing
- **THEN** the start fails with the failure of the handshake step, not before two seconds and within six

#### Scenario: @j33.silent @R158 Server that sends nothing after the handshake
- **WHEN** a client with a server timeout of two seconds is connected to a server that answered the handshake and sends nothing more
- **THEN** the connection ends as timed out, not before two seconds and within six

#### Scenario: @j33.silent @R158 Cancel of a call that gets no answer
- **WHEN** a client invokes a method on a server that answers nothing, and the program cancels the invocation after 300 milliseconds
- **THEN** the invocation still waits at the cancel, ends by it within one second, and the connection stays open until the program stops it

#### Scenario: @j33.silent @R158 Silent check with no result
- **WHEN** the Scala.js client in Bun ends without a result line for a silent check
- **THEN** the suite fails and names that client and that check

## ADDED Requirements

### Requirement: R614 Systems of the Scala Native client

On Linux and macOS the suite SHALL run each pair and the silent run of the Scala Native client. On each other system it SHALL report them as not run, with the reason, and SHALL NOT count them as passed. Where the caller names the system that the suite runs on, the suite SHALL fail each run of the Scala Native client when it reads another system.

#### Scenario: @j36.report @R614 Windows
- **WHEN** the suite runs on Windows and each run that ran passed
- **THEN** it lists the three pairs and the silent run of the Scala Native client as not run with the reason, counts sixteen pairs and three silent runs as passed, and the task ends with the exit code 0

#### Scenario: @j36.report @R614 Only a native pair on Windows
- **WHEN** the suite is asked on Windows for `aspnet10-native` and nothing else
- **THEN** the task ends with a nonzero exit code, because no run ran

#### Scenario: @j36.report @R614 Required system that the runner does not read
- **WHEN** the caller names Linux and the runner reads Windows
- **THEN** no run of the Scala Native client starts a process, and the task ends with a nonzero exit code

#### Scenario: @j36.pairs @R614 Client program that is not there
- **WHEN** the suite runs on Linux and the linked program of the Scala Native client is missing
- **THEN** each of its runs fails, and the failure names the missing program
