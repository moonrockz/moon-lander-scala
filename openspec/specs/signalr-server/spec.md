# signalr-server Specification

## Purpose

Accept SignalR connections over HTTP and WebSocket at one hub endpoint, so that Moon-Lander clients and stock SignalR clients can reach a typed hub hosted by a Scala 3 and Kyo program. Every request is decided before any WebSocket upgrade, and the same decisions run without sockets on JVM, Scala.js, and Scala Native.

```text
POST /chat/negotiate?negotiateVersion=1   -> connectionId, connectionToken, transports
GET  /chat?id=<connectionToken>  (upgrade) -> WebSocket, then the handshake
GET  /chat?id=<connectionId>     (upgrade, negotiate version 0 only)
GET  /chat                       (upgrade) -> WebSocket with no negotiate
```

## Requirements

### Requirement: R120 Endpoint path routing

When a request arrives, the server SHALL route it against one hub endpoint path given as a parsed value: the endpoint path is the transport URL, and the endpoint path followed by `/negotiate` is the negotiate URL. The server SHALL compare the request path as sent, without percent-decoding. If the program gives no fallback, then the server SHALL reply `404 Not Found` to another path. If the negotiate URL gets a method other than `POST`, then the server SHALL reply `405 Method Not Allowed`.

#### Scenario: @j32.endpoint @R120 Request for another path
- **WHEN** the hub endpoint is `/chat`, the program gives no fallback, and a client sends `POST /news/negotiate`
- **THEN** the server replies `404 Not Found`

#### Scenario: @j32.endpoint @R120 Negotiate URL with another method
- **WHEN** a client sends `GET /chat/negotiate`
- **THEN** the server replies `405 Method Not Allowed` and makes no connection

#### Scenario: @j32.endpoint @R120 Trailing slash and case are significant
- **WHEN** the hub endpoint is `/chat` and a client sends `POST /Chat/negotiate` or `POST /chat/negotiate/`
- **THEN** the server treats each as another path

#### Scenario: @j32.endpoint @R120 Percent-encoded path
- **WHEN** the hub endpoint is `/chat` and a client sends `POST /%63hat/negotiate`
- **THEN** the server treats it as another path

### Requirement: R121 Negotiate response and unpredictable identifiers

When a `POST` reaches the negotiate URL, the server SHALL reply `200` with a JSON negotiate response holding a new connection ID and the `WebSockets` transport with the `Text` and `Binary` formats. A `negotiateVersion` of decimal digits that are not all zero SHALL get version 1 with a connection token that differs from the connection ID; any other value or no value SHALL get version 0 with no token. Each identifier SHALL hold at least 128 bits from a random source that is an input of the server.

#### Scenario: @j32.endpoint @R121 Negotiate version 1
- **WHEN** a client sends `POST /chat/negotiate?negotiateVersion=1`
- **THEN** the server replies `200` with `negotiateVersion` 1, a connection ID, a different connection token, and the `WebSockets` transport

#### Scenario: @j32.endpoint @R121 Version from a newer client
- **WHEN** a client sends `negotiateVersion=2`
- **THEN** the response has `negotiateVersion` 1 and a connection token

#### Scenario: @j32.endpoint @R121 No version
- **WHEN** a client sends `POST /chat/negotiate` with no version
- **THEN** the response has `negotiateVersion` 0, a connection ID, and no connection token

#### Scenario: @j32.endpoint @R121 Version that is not a positive number
- **WHEN** one client sends `negotiateVersion=abc` and another sends `negotiateVersion=0`
- **THEN** each response has `negotiateVersion` 0 and no connection token

#### Scenario: @j32.endpoint @R121 Fixed random source
- **WHEN** a test gives a random source with fixed bytes and a client negotiates version 1
- **THEN** the response holds exactly the connection ID and the token that those bytes give

#### Scenario: @j32.endpoint @R121 Secure random source
- **WHEN** two clients negotiate version 1 at a server with the secure random source
- **THEN** the two responses hold different connection IDs and different tokens

### Requirement: R122 WebSocket attach

When a WebSocket upgrade reaches the endpoint path, the server SHALL decide the attach before it upgrades. An `id` SHALL attach the negotiated connection with that token, or for a version 0 connection that connection ID; no `id` SHALL make a new connection. If no connection matches, then the server SHALL reply `404 Not Found`; if it has a WebSocket, `409 Conflict`. If a request for the endpoint path is not a WebSocket upgrade, then the server SHALL reply `400 Bad Request`.

#### Scenario: @j32.attach @R122 Connect after negotiate
- **WHEN** a client negotiates version 1 and then opens a WebSocket with `?id=<connectionToken>`
- **THEN** the server attaches that connection, upgrades, and waits for the handshake

#### Scenario: @j32.attach @R122 Connect after negotiate version 0
- **WHEN** a client negotiates with no version and then opens a WebSocket with `?id=<connectionId>`
- **THEN** the server attaches that connection and waits for the handshake

#### Scenario: @j32.attach @R122 Connection ID of a version 1 connection
- **WHEN** a client negotiates version 1 and then opens a WebSocket with `?id=<connectionId>`
- **THEN** the server replies `404 Not Found` without upgrading

#### Scenario: @j32.attach @R122 Connect with no negotiate
- **WHEN** a client opens a WebSocket at `/chat` with no `id`
- **THEN** the server makes a new connection and waits for the handshake

#### Scenario: @j32.attach @R122 Unknown token
- **WHEN** a client opens a WebSocket with an `id` that no connection has
- **THEN** the server replies `404 Not Found` without upgrading

#### Scenario: @j32.attach @R122 Second WebSocket for one connection
- **WHEN** a connection already has a WebSocket and another upgrade gives the same token
- **THEN** the server replies `409 Conflict` without upgrading, and the attached connection keeps working

#### Scenario: @j32.attach @R122 Token after its WebSocket ended
- **WHEN** the WebSocket of a negotiated connection ends and a client opens a WebSocket with the same token
- **THEN** the server replies `404 Not Found`

#### Scenario: @j32.attach @R122 Request that is not an upgrade
- **WHEN** one client sends `GET /chat` with no WebSocket upgrade and another sends `DELETE /chat`
- **THEN** the server replies `400 Bad Request` to each, makes no connection, and does not call the authenticator

### Requirement: R123 Negotiated connections expire

While a negotiated connection has no WebSocket, the server SHALL keep it only until its negotiate timeout, a parsed time limit with a default of 15 seconds measured on a clock that tests can replace. When the timeout passes, the server SHALL remove the connection.

#### Scenario: @j32.attach @R123 WebSocket just before the timeout
- **WHEN** a client negotiates and opens its WebSocket 14.999 seconds later on the test clock
- **THEN** the server attaches the connection

#### Scenario: @j32.attach @R123 WebSocket at the timeout
- **WHEN** a client negotiates and opens its WebSocket 15 seconds later on the test clock
- **THEN** the server replies `404 Not Found`

### Requirement: R124 Transported session limits

While a connection is attached, each WebSocket text message SHALL carry hub protocol text to the hub session, and the session SHALL keep the limits of the in-memory hub runtime: a Ping after the keep-alive interval (default 15 seconds), a close after the client timeout (default 30 seconds) or the handshake timeout (default 15 seconds), the maximum message size (default 32768 bytes), and the maximum nesting depth (default 64).

#### Scenario: @j32.drain @R124 Idle and silent connections
- **WHEN** an attached connection completes the handshake and then sends nothing for 30 seconds on the test clock
- **THEN** the client receives one Ping at 15 seconds, and at 30 seconds the server closes the connection and the hub gets a disconnect with a timeout cause

#### Scenario: @j32.attach @R124 No handshake
- **WHEN** a client opens a WebSocket and sends nothing for 15 seconds on the test clock
- **THEN** the server closes the WebSocket and the hub sees no connection

#### Scenario: @j32.attach @R124 Message at and beyond the size limit
- **WHEN** a client sends a 32768-byte message and then a 32769-byte message
- **THEN** the server reads the first message and closes the connection with an error that names 32768 after the second

#### Scenario: @j32.attach @R124 Message beyond the depth limit
- **WHEN** a client sends a message 65 levels deep while another client is connected
- **THEN** the server closes the first connection with an error that names 64, and the other client still completes an invocation

#### Scenario: @j32.attach @R124 Custom depth limit
- **WHEN** a server sets the maximum nesting depth to 8 and a client sends a message 8 levels deep and then one 9 levels deep
- **THEN** the server handles the first message and closes the connection after the second with an error that names 8

#### Scenario: @j32.attach @R124 Binary message
- **WHEN** a client sends a binary WebSocket message on a connection that uses the JSON protocol
- **THEN** the server closes that connection with a protocol error

### Requirement: R125 Graceful drain

When the server stops, it SHALL refuse new connections and new invocations and wait for the open invocations until the drain time limit. It SHALL then send a Close message to each connection after the messages of completed invocations, end the connections, and report how many connections it closed and how many invocations it cancelled at the limit. While it drains, the server SHALL reply `503 Service Unavailable` to each negotiate, transport, and fallback request that it serves otherwise.

#### Scenario: @j32.drain @R125 Stop with an open invocation
- **WHEN** the server stops while one invocation runs and it completes one millisecond before the drain time limit on the test clock
- **THEN** the client gets the Completion and then a Close message, and the report counts one connection and zero cancelled invocations

#### Scenario: @j32.drain @R125 Drain time limit
- **WHEN** an invocation still runs at the drain time limit on the test clock
- **THEN** the server cancels the invocation, sends the Close message, ends the connection, and reports one cancelled invocation

#### Scenario: @j32.drain @R125 Stream that completes during a drain
- **WHEN** the server stops while a stream invocation has two items left and the stream completes before the drain time limit
- **THEN** the client gets the two items, then the Completion, then the Close message

#### Scenario: @j32.drain @R125 Requests during a drain
- **WHEN** the server waits for an open invocation during a stop and clients send a negotiate request, a WebSocket upgrade, and a fallback request
- **THEN** each gets `503 Service Unavailable`, and the fallback is not called

#### Scenario: @j32.drain @R125 Unknown path during a drain
- **WHEN** the server has no fallback, waits for an open invocation during a stop, and a client requests another path
- **THEN** the server replies `404 Not Found`

#### Scenario: @j32.drain @R125 Request that is not an upgrade during a drain
- **WHEN** the server waits for an open invocation during a stop and a client sends `GET /chat` with no WebSocket upgrade
- **THEN** the server replies `400 Bad Request`

#### Scenario: @j32.drain @R125 New invocation during a drain
- **WHEN** a connected client invokes a method while the server waits for another open invocation during a stop
- **THEN** the new invocation completes with an error that says the server is stopping, and its handler does not run

### Requirement: R126 Request admission

Where the program gives an admission check, the server SHALL pass it each request other than a `CONNECT` request before routing, authentication, and the WebSocket upgrade, for hub paths and other paths. If the check denies a request, then the server SHALL reply `403 Forbidden`, SHALL give the program the reason as an event with secrets replaced, and SHALL NOT send the reason to the client.

#### Scenario: @j32.guard @R126 WebSocket from another origin
- **WHEN** the check denies the origin `https://other.example` and a page of that origin opens a WebSocket to the hub
- **THEN** the server replies `403 Forbidden` without upgrading, and no connection starts

#### Scenario: @j32.guard @R126 Repeated header
- **WHEN** a client sends the header `Origin` two times
- **THEN** the check gets one value that joins the two values with a comma, equal to a request value that a test makes with the same headers

#### Scenario: @j32.guard @R126 Denial before authentication and before the fallback
- **WHEN** the check denies a negotiate request and a request for a fallback path
- **THEN** both get `403 Forbidden`, the authenticator is not called, and the fallback is not called

#### Scenario: @j32.guard @R126 Secret in a reason
- **WHEN** the check denies a request that has a bearer token and puts the header text in its reason
- **THEN** the event holds the reason with the token replaced, and the response body does not hold the reason

### Requirement: R127 Fallback for other paths

Where the program gives a fallback, the server SHALL pass it each request for a path that is not of the hub, with the method, the path, the query values, and the headers, and SHALL send its response. The server SHALL NOT pass it a request for a hub URL. The server SHALL reply `405 Method Not Allowed` to each `CONNECT` request. If the fallback fails, then the server SHALL reply `500 Internal Server Error` with no detail and give the program the reason as an event with secrets replaced.

#### Scenario: @j32.endpoint @R127 A page and its hub
- **WHEN** the hub endpoint is `/chat`, the fallback gives a page for `/`, and a client requests `/` and then connects to `/chat` at the same address
- **THEN** the client gets the page with its headers, and its hub calls succeed

#### Scenario: @j32.endpoint @R127 CONNECT request
- **WHEN** a client sends a `CONNECT` request and the program gives a fallback and an admission check that denies every request
- **THEN** the server replies `405 Method Not Allowed` and calls neither the admission check nor the fallback

#### Scenario: @j32.guard @R127 Failure of the fallback
- **WHEN** the fallback fails with a text that holds the access token of the request
- **THEN** the client gets `500` with no detail, and the event holds the reason with the token replaced

### Requirement: R128 Fallback response value

A fallback response SHALL be a parsed value with a status from 200 to 599, headers, and a full body. If a program makes a response with a status outside that range, a line break in a header name or value, a repeated header name, a body with a status that permits none, or a header that the server sets, then the program SHALL get a typed error that names the broken rule. The server SHALL set `Content-Length` itself and SHALL send no body for a `HEAD` request or with the statuses 204, 205, and 304.

#### Scenario: @j32.endpoint @R128 Response that is not valid
- **WHEN** a program makes responses with the status 199, with a line break in a header value, and with a body for the status 204
- **THEN** each construction returns a typed error that names the broken rule

#### Scenario: @j32.endpoint @R128 Header that the server sets
- **WHEN** a program makes responses with the header `Content-Length`, `Connection`, `Host`, `Keep-Alive`, `Transfer-Encoding`, or `Upgrade` in any letter case
- **THEN** each construction returns a typed error that names the header

#### Scenario: @j32.endpoint @R128 HEAD request
- **WHEN** a client sends `HEAD /` and then `GET /` on one connection
- **THEN** the first response has the `Content-Length` of the page and no body, and the second response has the page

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

### Requirement: R130 Slow HTTP clients and the connection limit

The listener SHALL serve at most its connection limit (default 1000) of TCP connections and SHALL close a connection beyond the limit at accept. If a client does not send its next complete request, or does not take the next 64 KiB of a response or the next WebSocket message, within the handshake timeout, then the listener SHALL close that connection without waiting for it, so that it holds no place of the limit. A response that the listener wrote in full SHALL reach a client that reads it late.

#### Scenario: @j32.guard @R130 Client that does not send its body
- **WHEN** a client sends `Content-Length: 1000` with no body
- **THEN** its connection is open one millisecond before the handshake timeout on the test clock and closed at the timeout, also when the admission check denies the request

#### Scenario: @j32.guard @R130 Client that does not read a large page
- **WHEN** the connection limit is 1, a client requests a page of 64 MiB and reads nothing, and the handshake timeout ends
- **THEN** the listener closes that connection, the client reads less than the page, and a client that connects afterwards gets its page

#### Scenario: @j32.guard @R130 Connection beyond the limit
- **WHEN** the connection limit is 1, one client holds a WebSocket, and a second client connects
- **THEN** the listener closes the second connection with no response, and the first keeps working

#### Scenario: @j32.guard @R130 Idle connection
- **WHEN** a client connects and sends nothing, and another client gets a response and then sends nothing
- **THEN** each connection is open one millisecond before the handshake timeout on the test clock and closed at the timeout

#### Scenario: @j32.guard @R130 WebSocket client that does not read
- **WHEN** an attached client stops reading and the hub sends it a message that the listener cannot write
- **THEN** the connection is open one millisecond before the handshake timeout on the test clock and closed at the timeout, and the hub gets a disconnect

#### Scenario: @j32.guard @R130 Client that reads a large response slowly
- **WHEN** a client requests a page of 8 MiB and starts to read one millisecond before the handshake timeout on the test clock
- **THEN** the client reads the full page

#### Scenario: @j32.guard @R130 Response that was written before the close
- **WHEN** the connection limit is 1, a client asks for a page of 16 KiB with `Connection: close`, and it reads nothing until a second client was served
- **THEN** the first client reads the full page

### Requirement: R603 Close after a refusal

After the listener refused a request or a WebSocket frame, it SHALL read and drop what the client still sends until the client ends its side or the linger time (default 1 second) passes, and only then SHALL it close the connection. So no reset removes the status or the close code before the client reads it.

#### Scenario: @j32.guard @R603 Refused client that still sends
- **WHEN** a client sends a request body or a WebSocket message beyond its bound, sends more after the refusal, and the linger time is 2 seconds
- **THEN** its connection is open one millisecond before the linger time on the test clock and closed at the linger time

#### Scenario: @j32.guard @R603 Refused client that reads late
- **WHEN** a client sends a request body or a WebSocket message beyond its bound over TCP, reads only 100 milliseconds after the refusal arrived, and then closes
- **THEN** it reads the status `413` or the close code for a message that is too big, and the listener ends the connection without waiting for the linger time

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
