## MODIFIED Requirements

### Requirement: R129 Network listener

On the JVM, and on Scala Native for Linux, the server SHALL bind a TCP address and serve HTTP/1.1 requests and RFC 6455 WebSocket connections for the endpoint. If the bind fails, then the start SHALL fail with a typed error that names the address. The listener SHALL reply `400 Bad Request` to a malformed request, accept only masked client frames, answer a Ping with a Pong, join the fragments of a text message up to a bound above the hub message size limit, and complete the close handshake.

#### Scenario: @j32.endpoint @R129 Address in use
- **WHEN** a program binds a second server to the address of a running server
- **THEN** the second start fails with a typed error that names the address

#### Scenario: @j32.attach @R129 Fragmented message with a Ping between
- **WHEN** a client sends a hub message as three masked text fragments with a Ping frame between them
- **THEN** the client gets a Pong, and its message is handled once

#### Scenario: @j32.attach @R129 Unmasked frame
- **WHEN** a client sends an unmasked frame
- **THEN** the listener closes that connection with a protocol error close code

#### Scenario: @j32.endpoint @R129 Malformed request
- **WHEN** a client sends a request line with no HTTP version, a header with a folded line, or two different `Content-Length` values
- **THEN** each gets `400 Bad Request` and its connection is closed

#### Scenario: @j32.endpoint @R129 Request body beyond the bound
- **WHEN** a client sends `Content-Length: 1000000` to a listener with the default body bound of 64 KiB
- **THEN** the listener replies `413 Content Too Large` without waiting for the body and closes the connection

#### Scenario: @j32.attach @R129 Two hub messages in one WebSocket message
- **WHEN** a client sends one WebSocket text message that holds two hub invocations, each with its record separator
- **THEN** the hub handles both invocations in order

#### Scenario: @j32.attach @R129 Hub message at the size limit on the wire
- **WHEN** a client sends a WebSocket text message that holds one 32768-byte hub message and its record separator
- **THEN** the hub reads the message, and the connection stays open

#### Scenario: @j32.attach @R129 WebSocket message beyond the bound
- **WHEN** a client sends fragments that pass the WebSocket message bound
- **THEN** the listener closes that connection with the close code for a message that is too big

#### Scenario: @j32.drain @R129 End of the server scope
- **WHEN** the scope of a bound server ends while two clients are connected
- **THEN** the listener stops, and both TCP connections end

#### Scenario: @j32.drain @R129 Port of a server that ended
- **WHEN** the scope of a bound server has ended, and a program binds the same address at once
- **THEN** the bind succeeds

#### Scenario: @j37.native @R129 Server in a Scala Native program
- **WHEN** a Scala Native program on Linux binds a hub to port 0 of the loopback address and a client negotiates, connects and invokes a method
- **THEN** the program reads the port that the system chose, and the client gets the result

## ADDED Requirements

### Requirement: R670 Network backend of the Scala Native listener

The Scala Native listener SHALL run on Linux, on `epoll`. Where the program chose no backend of `kyo-net` and did not use `kyo-net` before, the listener SHALL choose `epoll`. If `kyo-net` runs or would run on another backend, or the system is not Linux, then the start SHALL fail before it binds, with a typed error that names the cause.

#### Scenario: @j37.native @R670 No choice of the program
- **WHEN** a Scala Native program on Linux names no backend and binds a hub server, on a machine where `io_uring` can run
- **THEN** the server runs on `epoll`

#### Scenario: @j37.native @R670 Another backend by name
- **WHEN** the variable `KYO_NET_BACKEND` names `io_uring` and a Scala Native program binds a hub server
- **THEN** the start fails with the error for a backend that is not supported, and no port is bound

#### Scenario: @j37.native @R670 Server and client in one program
- **WHEN** a Scala Native program on Linux names no backend, binds a hub server and then connects a client to it
- **THEN** both run on `epoll`, and the client completes an invocation

### Requirement: R671 Memory under steady traffic

Where the program did not replace the `Clock`, a Scala Native listener SHALL hold no memory for a time limit that ended before its time, of a connection that ended or of one that is open.

#### Scenario: @j37.steady @R671 Many short sessions
- **WHEN** 20,000 clients each negotiate, open a WebSocket, complete the handshake, get one answer and leave, and the server has the heap limit of the load run
- **THEN** each client gets its answer, the server still runs, and it serves no connection at the end

#### Scenario: @j37.steady @R671 Many messages on few connections
- **WHEN** 50 clients make 100,000 invocations, and the server has the heap limit of the load run
- **THEN** each invocation gets its result, and the server still runs

#### Scenario: @j37.steady @R671 Timer of a limit that did not pass
- **WHEN** work under a time limit of the listener ends before the limit
- **THEN** the clock of the listener has no timer of that limit in its queue

#### Scenario: @j37.steady @R671 Clock of the caller
- **WHEN** a program binds a server under a clock of its own
- **THEN** each time limit of the listener follows that clock

### Requirement: R672 Cost of a pending connection

A negotiate request and a connect request SHALL NOT look at each negotiated connection that has no WebSocket. Apart from the connections whose timeout passed, which it removes, a request SHALL look at a number of them that does not depend on how many there are. The server SHALL keep nothing of a negotiated connection after its WebSocket ended.

#### Scenario: @j37.pending @R672 Many requests that no client follows
- **WHEN** 30,000 negotiate requests come, no WebSocket follows, and a Scala Native server has the heap limit of the load run
- **THEN** each request gets its answer, and the server still runs

#### Scenario: @j37.pending @R672 Expiry among many
- **WHEN** 200,000 negotiated connections are pending and the timeout of the first ones passes
- **THEN** exactly those are gone, and each other one still attaches

#### Scenario: @j37.pending @R672 Requests that come in another order than their times
- **WHEN** a connection of the time 105 is registered before one of the time 100, and the timeout of the second one passes
- **THEN** the second one is gone, and the first one still attaches
