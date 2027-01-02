# signalr-compatibility Specification

## Purpose

Prove that the Moon-Lander SignalR server and client work with the official SignalR clients and servers of .NET 10 and .NET 11. One list of scenarios runs on each supported pair, so a compatibility claim always has a test behind it.

```text
                         | our server | our server    | ASP.NET Core | ASP.NET Core
                         | JVM        | Scala Native  | .NET 10      | .NET 11
-------------------------+------------+---------------+--------------+-------------
our client, JVM          |     x      |       x       |      x       |      x
our client, Scala Native |     x      |       x       |      x       |      x
our client, Scala.js     |     x      |       x       |      x       |      x
  in Node.js and in Bun  |            |               |              |
our client, Scala.js     |     x      |       x       |      -       |      -
  in Chromium            |            |               |              |
.NET 10 client           |     x      |       x       |      -       |      -
.NET 11 client           |     x      |       x       |      -       |      -
@microsoft/signalr 10.x  |     x      |       x       |      -       |      -
  in Node.js and in Bun  |            |               |              |
@microsoft/signalr 11.x  |     x      |       x       |      -       |      -
  in Node.js and in Bun  |            |               |              |
```

The Scala Native client and server run on Linux (R614).

## Requirements

### Requirement: R145 Compatibility baseline

The Moon-Lander server and client SHALL work with SignalR of .NET 10 and of .NET 11. Where a feature exists only from .NET 11, the Moon-Lander side SHALL use it toward a .NET peer only when the peer is version 11 or later. When a pair cannot run a scenario, the report SHALL name the scenario and the reason.

#### Scenario: @j33.peers @R145 .NET 10 client and our server
- **WHEN** a .NET 10 client runs the scenario list against our server
- **THEN** every scenario that .NET 10 supports passes

#### Scenario: @j33.scenarios @R145 Regular cancel toward .NET 10
- **WHEN** our client is paired with the ASP.NET Core .NET 10 hub
- **THEN** the regular cancel scenario is not run for that pair, and the report says that .NET 10 does not support it

#### Scenario: @j33.jspairs @R145 Scala.js client and the ASP.NET Core hubs
- **WHEN** our Scala.js client runs the scenario list in Node.js and in Bun against the ASP.NET Core hubs of .NET 10 and of .NET 11
- **THEN** every scenario that the pair supports passes

#### Scenario: @j33.browser @R145 Hub of another origin than the page
- **WHEN** our Scala.js client runs in a page of Chromium that our hub program serves
- **THEN** the two scenarios of the hub with the short client timeout are not run for that pair, and the report says that this hub has another origin than the page

### Requirement: R146 One scenario list

The compatibility suite SHALL describe each scenario one time, as data, with the lowest .NET version that it needs. The suite SHALL run each scenario on every pair of a Moon-Lander side and a supported partner where both sides support it. If a pair that the system of the suite can run runs no scenario, or an expected scenario gives no result, then the suite SHALL fail and SHALL name the pair.

#### Scenario: @j33.scenarios @R146 Scenario set
- **WHEN** the suite lists its scenarios
- **THEN** the list holds invoke with a result, non-blocking send, server stream, upload stream, stream cancel, regular cancel, others, group, others in group, user, client result, invalid arguments, unknown method, a message in fragments, Close with a reconnect hint, keep-alive timeout, and server stop

#### Scenario: @j33.scenarios @R146 Pairs of the matrix
- **WHEN** the suite lists its pairs
- **THEN** the list holds each of our two servers, on the JVM and on Scala Native, with our JVM client, with our Scala Native client, with our Scala.js client in Node.js, in Bun and in Chromium, with the two .NET clients and with the four official JavaScript clients, and each of the two ASP.NET Core hubs with our JVM client, with our Scala Native client and with our Scala.js client in Node.js and in Bun, thirty pairs in all

#### Scenario: @j33.scenarios @R146 Missing pair
- **WHEN** a pair of the matrix that the system can run runs no scenario
- **THEN** the suite fails and names the pair

#### Scenario: @j33.scenarios @R146 Scenario with no result
- **WHEN** the client of a pair ends without a result line for the group scenario
- **THEN** the suite fails and names the pair and that scenario

### Requirement: R147 Real peers

The partners SHALL be real SignalR software: an ASP.NET Core hub and a .NET client built for `net10.0` and for `net11.0`, and `@microsoft/signalr` 10.x and 11.x run in Node.js and in Bun. Each .NET build SHALL report its runtime, and each JavaScript client the package that it loaded. If a partner reports a runtime or a package of another major version, or reports none, then the suite SHALL fail and SHALL name the pair.

#### Scenario: @j33.peers @R147 .NET 10 build
- **WHEN** the suite runs the `net10.0` hub
- **THEN** the process reports a .NET 10 runtime

#### Scenario: @j33.peers @R147 Runtime of another version
- **WHEN** the `net10.0` client reports the runtime `11.0.1`
- **THEN** the suite fails and names the pair

#### Scenario: @j33.peers @R147 Package of another version
- **WHEN** the official JavaScript client 10 reports the package `11.0.0`
- **THEN** the suite fails and names the pair

### Requirement: R148 Payload compatibility

The scenario list SHALL hold typed payloads: a record with camelCase properties, an enum, bytes, a timestamp, a 64-bit integer in the safe range, and a nested array. Each payload SHALL be equal after it goes from one side to the other and back, and after the server sends it to a client method.

#### Scenario: @j33.payloads @R148 Record to a peer and back
- **WHEN** a .NET 11 client sends the sample record to the echo method of our server
- **THEN** the echoed record equals the sent record

#### Scenario: @j33.payloads @R148 Record from the server
- **WHEN** an ASP.NET Core hub sends the sample record to a client method of our client
- **THEN** the received record equals the sample record

### Requirement: R149 Compatibility task

The suite SHALL run through `mise run check:signalr`. When a scenario fails, the task SHALL end with a nonzero exit code, and the failure SHALL name the pair, the scenario, and the reason that the client gave. CI SHALL run the task.

#### Scenario: @j33.task @R149 One failed scenario
- **WHEN** the group scenario fails for the pair of the .NET 11 client and our server
- **THEN** `mise run check:signalr` ends with a nonzero exit code and names that pair and that scenario

#### Scenario: @j33.task @R149 Client that ends with a fault after its last scenario
- **WHEN** a client reports each scenario as passed and ends with another exit code than 0
- **THEN** the pair fails, and the failure names the exit code

#### Scenario: @j33.task @R149 Every scenario passes
- **WHEN** every expected scenario of every pair passes
- **THEN** the task ends with the exit code 0 and lists each scenario that a pair did not run, with the reason

### Requirement: R150 Pinned peer toolchain

The .NET SDKs, Bun, and Node.js SHALL be pinned in `.config/mise/config.toml`, and a `global.json` SHALL pin the SDK that builds the fixtures. The NuGet and npm packages of the fixtures SHALL be locked to exact versions. If `global.json` names another SDK than the mise pin, then the task SHALL fail and SHALL name both versions. The fixtures SHALL NOT be published.

#### Scenario: @j33.pins @R150 SDK drift
- **WHEN** `global.json` names another SDK than the mise pin
- **THEN** `mise run check:signalr` fails and names both versions

### Requirement: R158 Silent server

The suite SHALL run our clients on the JVM, Scala Native, Node.js and Bun against a server that stays silent. If the server sends nothing after the WebSocket opened, then the start SHALL fail at the handshake timeout. If it sends nothing after its handshake response, then the connection SHALL end at the server timeout, and a cancelled invocation SHALL end at once. If a silent check fails or gives no result, then the suite SHALL fail and SHALL name the client and the check.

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

### Requirement: R159 Signal stop

The suite SHALL send a signal that asks for a stop to the hosted hub program of this port, on the JVM and on Scala Native, and to each ASP.NET Core hub while an official JavaScript client is connected. The server SHALL end with the exit code 0. The client SHALL reconnect after a Close message from our program, and after a lost connection from ASP.NET Core. If a check fails or the server does not end, then the suite SHALL fail and name the run. R169 and R614 name the runs of each system.

#### Scenario: @j34.signal @R159 SIGTERM to our hub program
- **WHEN** the suite sends SIGTERM to the hosted hub program of this port after the official JavaScript client completed an invocation
- **THEN** the client reports a reconnect after a Close message, and the program ends with the exit code 0

#### Scenario: @j34.signal @R159 SIGINT to an ASP.NET Core hub
- **WHEN** the suite sends SIGINT to the ASP.NET Core hub of .NET 10 after the official JavaScript client completed an invocation
- **THEN** the client reports a reconnect after a lost connection, the hub ran on a .NET 10 runtime, and it ends with the exit code 0

#### Scenario: @j34.signal @R159 Runs of the signal leg
- **WHEN** the suite lists its signal runs
- **THEN** the list holds an interrupt and a terminate run for the hub program of this port on the JVM and on Scala Native and for each of the two ASP.NET Core hubs, eight runs in all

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
- **WHEN** the suite runs on a system that is not Linux, macOS or Windows and every pair and silent run that it can run passed
- **THEN** it lists each of the eight signal runs as not run, with the reason, the summary counts no signal run as passed, and the task ends with the exit code 0

#### Scenario: @j34.signal @R159 Only signal runs on a host that is not Linux
- **WHEN** the suite is asked for one signal run and nothing else, on a system that does not run it
- **THEN** the task ends with a nonzero exit code, because no run ran

#### Scenario: @j34.signal @R159 Signal runs that are required
- **WHEN** the suite runs with `--require-runs linux` and the runner reads another system than Linux
- **THEN** the task ends with a nonzero exit code, and its report names each signal run with both systems

### Requirement: R169 Signals of each system

On Linux and macOS the suite SHALL send SIGINT and SIGTERM to each server that runs there (R614). On Windows it SHALL send Ctrl+C for the interrupt to a server in a console of its own, and SHALL report each terminate run as not run, because it has no way to send the event of SIGTERM there. On each other system it SHALL report each signal run as not run. A server of a signal run SHALL start with these signals at their default action.

#### Scenario: @j35.signal @R169 Signals on macOS
- **WHEN** the suite runs its signal runs on macOS
- **THEN** it sends SIGINT and SIGTERM with `kill` as on Linux, and each of the six runs with a server that is not the Scala Native program runs

#### Scenario: @j35.signal @R169 Ctrl+C on Windows
- **WHEN** the suite runs the interrupt run of the hub program of this port on Windows
- **THEN** it sends Ctrl+C to the console of the program, the client reports a reconnect after a Close message, and the program ends with the exit code 0

#### Scenario: @j35.signal @R169 Terminate runs on Windows
- **WHEN** the suite runs on Windows with `--require-runs windows` and each run that ran passed
- **THEN** it lists the three terminate runs of the servers that are not the Scala Native program as not run with the reason, counts three signal runs as passed, and the task ends with the exit code 0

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
- **WHEN** the suite runs with `--require-runs windows` on a runner that reads Linux
- **THEN** no signal run starts a process, and the task ends with a nonzero exit code

### Requirement: R614 Systems of the Scala Native programs

A native run is a pair, a silent run or a signal run whose client or whose server is the Scala Native program of this port. On Linux the suite SHALL run each native run. On each other system it SHALL report them as not run, with the reason of that system, and SHALL NOT count them as passed. Where the caller names the system that the suite runs on, the suite SHALL fail each native run when it reads another system.

#### Scenario: @j36.report @R614 Windows
- **WHEN** the suite runs on Windows and each run that ran passed
- **THEN** it lists the fourteen native pairs, the native silent run and the two native signal runs as not run with the reason, counts sixteen pairs, three silent runs and three signal runs as passed, and the task ends with the exit code 0

#### Scenario: @j36.report @R614 macOS
- **WHEN** the suite runs on macOS and each run that ran passed
- **THEN** it lists the fourteen native pairs, the native silent run and the two native signal runs as not run with the Kyo issue that blocks them, counts sixteen pairs, three silent runs and six signal runs as passed, and the task ends with the exit code 0

#### Scenario: @j36.report @R614 Only a native pair on Windows
- **WHEN** the suite is asked on Windows for `aspnet10-native` and nothing else
- **THEN** the task ends with a nonzero exit code, because no run ran

#### Scenario: @j36.report @R614 Required system that the runner does not read
- **WHEN** the caller names Linux and the runner reads Windows
- **THEN** no native run starts a process, the report names each of them as a failure with both systems, and the task ends with a nonzero exit code

#### Scenario: @j36.pairs @R614 Client program that is not there
- **WHEN** the suite runs on Linux and the linked Scala Native program is missing
- **THEN** each native run fails, and the failure names the missing program

#### Scenario: @j37.pairs @R614 Every client and the Scala Native server
- **WHEN** the suite runs on Linux
- **THEN** each of the eleven clients runs the scenario list against the Scala Native server, and every expected scenario passes
