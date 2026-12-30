# signalr-compatibility Specification

## Purpose

Prove that the Moon-Lander SignalR server and client work with the official SignalR clients and servers of .NET 10 and .NET 11. One list of scenarios runs on each supported pair, so a compatibility claim always has a test behind it.

```text
                         | our server | ASP.NET Core | ASP.NET Core
                         | JVM        | .NET 10      | .NET 11
-------------------------+------------+--------------+-------------
our client, JVM          |     x      |      x       |      x
.NET 10 client           |     x      |      -       |      -
.NET 11 client           |     x      |      -       |      -
@microsoft/signalr 10.x  |     x      |      -       |      -
  in Node.js and in Bun  |            |              |
@microsoft/signalr 11.x  |     x      |      -       |      -
  in Node.js and in Bun  |            |              |
```

The Scala.js client joins the matrix with its transport.

## ADDED Requirements

### Requirement: R145 Compatibility baseline

The Moon-Lander server and client SHALL work with SignalR of .NET 10 and of .NET 11. Where a feature exists only from .NET 11, the Moon-Lander side SHALL use it toward a .NET peer only when the peer is version 11 or later. When a pair cannot run a scenario, the report SHALL name the scenario and the reason.

#### Scenario: @j33.peers @R145 .NET 10 client and our server
- **WHEN** a .NET 10 client runs the scenario list against our server
- **THEN** every scenario that .NET 10 supports passes

#### Scenario: @j33.scenarios @R145 Regular cancel toward .NET 10
- **WHEN** our client is paired with the ASP.NET Core .NET 10 hub
- **THEN** the regular cancel scenario is not run for that pair, and the report says that .NET 10 does not support it

### Requirement: R146 One scenario list

The compatibility suite SHALL describe each scenario one time, as data, with the lowest .NET version that it needs. The suite SHALL run each scenario on every pair of a Moon-Lander side and a supported partner where both sides support it. If a pair runs no scenario, or an expected scenario gives no result, then the suite SHALL fail and SHALL name the pair.

#### Scenario: @j33.scenarios @R146 Scenario set
- **WHEN** the suite lists its scenarios
- **THEN** the list holds invoke with a result, non-blocking send, server stream, upload stream, stream cancel, regular cancel, others, group, others in group, user, client result, invalid arguments, unknown method, a message in fragments, Close with a reconnect hint, keep-alive timeout, and server stop

#### Scenario: @j33.scenarios @R146 Pairs of the matrix
- **WHEN** the suite lists its pairs
- **THEN** the list holds our server with our JVM client, with the two .NET clients and with the four official JavaScript clients, and each of the two ASP.NET Core hubs with our JVM client, nine pairs in all

#### Scenario: @j33.scenarios @R146 Missing pair
- **WHEN** a pair of the matrix runs no scenario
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
