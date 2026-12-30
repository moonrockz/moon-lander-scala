# signalr-compatibility Specification

## MODIFIED Requirements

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

The compatibility suite SHALL describe each scenario one time, as data, with the lowest .NET version that it needs. The suite SHALL run each scenario on every pair of a Moon-Lander side and a supported partner where both sides support it. If a pair runs no scenario, or an expected scenario gives no result, then the suite SHALL fail and SHALL name the pair.

#### Scenario: @j33.scenarios @R146 Scenario set
- **WHEN** the suite lists its scenarios
- **THEN** the list holds invoke with a result, non-blocking send, server stream, upload stream, stream cancel, regular cancel, others, group, others in group, user, client result, invalid arguments, unknown method, a message in fragments, Close with a reconnect hint, keep-alive timeout, and server stop

#### Scenario: @j33.scenarios @R146 Pairs of the matrix
- **WHEN** the suite lists its pairs
- **THEN** the list holds our server with our JVM client, with our Scala.js client in Node.js, in Bun and in Chromium, with the two .NET clients and with the four official JavaScript clients, and each of the two ASP.NET Core hubs with our JVM client and with our Scala.js client in Node.js and in Bun, sixteen pairs in all

#### Scenario: @j33.scenarios @R146 Missing pair
- **WHEN** a pair of the matrix runs no scenario
- **THEN** the suite fails and names the pair

#### Scenario: @j33.scenarios @R146 Scenario with no result
- **WHEN** the client of a pair ends without a result line for the group scenario
- **THEN** the suite fails and names the pair and that scenario

## ADDED Requirements

### Requirement: R158 Silent server

The suite SHALL run the JVM client, and the Scala.js client in Node.js and in Bun, against a server that stays silent. Against a server that sends nothing after the WebSocket opened, the start SHALL fail at the handshake timeout. Against a server that sends nothing after its handshake response, the connection SHALL end at the server timeout, and a cancelled invocation SHALL end at once. If a silent check fails or gives no result, then the suite SHALL fail and SHALL name the client and the check.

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
