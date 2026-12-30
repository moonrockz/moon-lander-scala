# signalr-hubs Specification

## ADDED Requirements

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
