## MODIFIED Requirements

### Requirement: R144 Hosted hub server

On the JVM, and on Scala Native for Linux, a program SHALL run a hub server as a hosted service of a Moon-Lander host. The service SHALL bind the server in the start phase and SHALL run the graceful drain in the stop phase within the drain time limit that the program gives. If the bind fails, then the host start SHALL fail with a fault that names the hub service, and the service SHALL give the program an event that names the address.

#### Scenario: @j32.drain @R144 Stop request
- **WHEN** the host gets a stop request while two clients are connected
- **THEN** each client gets a Close message, the disconnect handler runs for each, and the host stops with its normal stop reason

#### Scenario: @j32.endpoint @R144 Port in use
- **WHEN** the bind address of the server is in use at start
- **THEN** the host start fails with a start fault that names the hub service, and the program gets an event that names the address

#### Scenario: @j37.host @R144 Signal to a Scala Native program
- **WHEN** a Scala Native program runs a hub server as a hosted service on Linux, a client is connected, and the process gets SIGTERM
- **THEN** the client gets a Close message, and the process ends with the exit code 0
