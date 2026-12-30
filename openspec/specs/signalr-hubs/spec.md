# signalr-hubs Specification

## Purpose

Define and execute typed real-time SignalR hubs in Scala 3 and Kyo with compile-time method contracts, complete handler binding, per-method authorization policies, inspectable target addressing, immutable group and user membership, unit-test recording, and an in-memory Kyo hub session runtime across JVM, Scala.js, and Scala Native.

## Requirements

### Requirement: R117 Typed hub contract, complete handler binding, and error boundaries

A `HubContract` SHALL declare a `HubName` and unique case-sensitive hub and client methods with typed argument and result codecs. Building a `Hub` SHALL fail with `BindError` naming missing, duplicate, or unknown handlers. Invalid arguments, unknown methods, wrong call kinds, or refused authorization policies SHALL complete with an error without closing the connection. Explicit `HubError` messages SHALL reach clients while unexpected errors return generic text when `detailedErrors` is false.

#### Scenario: @j31.hub @R117 Contract uniqueness and complete binding
- **WHEN** a contract adds duplicate `sendMessage`, allows `send` and `Send`, and a builder omits a declared hub method
- **THEN** duplicate registration fails with `ContractError`, distinct case names succeed, and `build` fails with `BindError.MissingHandlers`

#### Scenario: @j31.hub @R117 Invalid arguments, policy refusal, and error redaction
- **WHEN** a client sends wrong arguments, invokes an unauthorized method, or triggers an unexpected handler failure with `detailedErrors = false`
- **THEN** each returns a `Completion` error with safe text while keeping the connection open, and explicit `HubError` text passes through

### Requirement: R118 Target addressing, group membership, and client result calls

Handlers SHALL address client invocations via an inspectable `Target` ADT covering all, caller, others, connections, all-except, groups, group-except, others-in-group, and users. Pure `Membership` SHALL maintain groups only while non-empty, remove all group memberships on disconnect, and ignore leaving an unjoined group. `SingleClient.invoke` SHALL await a typed result, `ClientFailed`, or `Disconnected`. A `Recorder` SHALL allow unit testing handlers without open connections.

#### Scenario: @j31.hub @R118 Group and user addressing with disconnect cleanup
- **WHEN** Alice and Bob join `room1`, Alice sends to `othersInGroup(room1)` and to user `bob` with two connections, and Bob disconnects
- **THEN** only Bob receives the room broadcast, both of Bob's connections receive the user send, and post-disconnect sends exclude Bob

#### Scenario: @j31.hub @R118 Client result call and Recorder inspection
- **WHEN** a handler invokes a client call expecting a boolean result and a test runs the handler with a `Recorder`
- **THEN** the handler receives the typed result or `ClientCallError.Disconnected` and the `Recorder` exposes exact targets and encoded calls

### Requirement: R119 In-memory Kyo hub session lifecycle, ordering, and slow-client isolation

An in-memory Kyo hub session SHALL run `onConnected` after handshake and before any hub method, run `onDisconnected` once if and only if `onConnected` succeeded (before removing membership), run one connection's invocations sequentially by default, and deliver client sends in FIFO order. Hub-to-client sends SHALL enforce a bounded queue (`CountLimit`, default 128) closing slow peers with `SlowClient` without delaying healthy peers, while `onStream` backpressures and upload streams stay bounded.

#### Scenario: @j31.stream @R119 Lifecycle ordering, failure cleanup, and sequential execution
- **WHEN** one client completes handshake, sends two invocations where the first suspends, and closes, and another fails during `onConnected`
- **THEN** the first runs `onConnected`, invocation 1, invocation 2, and `onDisconnected(ClientClosed)`, while the second cleans up membership with zero `onDisconnected` calls

#### Scenario: @j31.hub @R119 Slow client eviction, streaming backpressure, and upload cleanup
- **WHEN** a hub broadcasts to all while connection B's send queue is full, and a healthy peer reads a stream exceeding the send queue bound
- **THEN** connection B closes with `SlowClient`, healthy peers receive the broadcast, and the streaming peer backpressures without `SlowClient` eviction

### Requirement: R533 End of a hub session

When a hub session closes, it SHALL cancel its open invocations, wait until each handler released what it holds, let a running `onConnected` end within a grace time, run `onDisconnected` after a success within a time limit, remove the membership, and free the connection ID. The program SHALL be able to set both times, which are 5 seconds by default. A stop or a drain SHALL close all sessions at the same time and SHALL return after each session ended, also when another path began the close.

#### Scenario: @j31.stream @R533 Close while a connect handler or a method handler runs
- **WHEN** a session closes at the moment its `onConnected` succeeds, or while a method handler holds a resource whose release suspends
- **THEN** `onDisconnected` runs once for the success, and it starts after the handler released the resource

#### Scenario: @j31.stream @R533 Connect handler that still runs
- **WHEN** the program stops the runtime while an `onConnected` handler still has steps to do, or waits for something that never comes
- **THEN** the first one finishes and its `onDisconnected` runs, and the second one is cancelled at 5,000 milliseconds with no `onDisconnected`

#### Scenario: @j31.stream @R533 Stop during a disconnect handler
- **WHEN** a client leaves, its `onDisconnected` still runs, and the program stops the runtime, or interrupts a first stop and then stops again
- **THEN** the stop returns after `onDisconnected` ended, no membership is left, and the pipe reports its cause

#### Scenario: @j31.stream @R533 Disconnect handler that does not end
- **WHEN** an `onDisconnected` handler waits for something that never comes, and the program stops the runtime
- **THEN** the stop still waits at 4,999 milliseconds and returns at 5,000 milliseconds, with the membership removed

#### Scenario: @j31.stream @R533 Times that the program sets
- **WHEN** a program sets 2 seconds for the connect handler and 7 seconds for the disconnect handler, and stops the runtime while one of the two handlers waits for something that never comes
- **THEN** the stop returns at 2,000 milliseconds for the connect handler and at 7,000 milliseconds for the disconnect handler, and not one millisecond before

#### Scenario: @j31.hub @R533 Caller that ends
- **WHEN** the fiber that opened a connection ends while the client is still connected
- **THEN** the session goes on to answer calls, and it ends when the client leaves or the runtime stops

### Requirement: R144 Hosted hub server

On the JVM, a program SHALL run a hub server as a hosted service of a Moon-Lander host. The service SHALL bind the server in the start phase and SHALL run the graceful drain in the stop phase within the drain time limit that the program gives. If the bind fails, then the host start SHALL fail with a fault that names the hub service, and the service SHALL give the program an event that names the address.

#### Scenario: @j32.drain @R144 Stop request
- **WHEN** the host gets a stop request while two clients are connected
- **THEN** each client gets a Close message, the disconnect handler runs for each, and the host stops with its normal stop reason

#### Scenario: @j32.endpoint @R144 Port in use
- **WHEN** the bind address of the server is in use at start
- **THEN** the host start fails with a start fault that names the hub service, and the program gets an event that names the address
