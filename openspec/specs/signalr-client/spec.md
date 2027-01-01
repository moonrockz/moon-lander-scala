# signalr-client Specification

## Purpose

Connect a Scala 3 and Kyo program to a SignalR hub, a Moon-Lander hub or an ASP.NET Core hub, and call its methods with typed values. The connection logic runs on JVM, Scala.js, and Scala Native over a transport port; a network transport exists for the JVM.

```text
connect(url)  -> negotiate (unless skipped) -> WebSocket -> handshake -> Connected
invoke / send / stream  ->  Completion / StreamItem
on(client method)       <-  Invocation from the server
stop()        -> Close message -> Disconnected
```

## Requirements

### Requirement: R136 Connection start

When a program starts a connection, the client SHALL send a negotiate request, open a WebSocket with the connection token, and complete the JSON handshake. Where the program skips negotiation, the client SHALL open the WebSocket at once. A start SHALL end as connected or as a typed failure that names the failed step, also when a step does not end within the handshake timeout (default 15 seconds) on a clock that tests can replace. A hub URL SHALL be a parsed value.

#### Scenario: @j32.connect @R136 Start with negotiate
- **WHEN** a client starts a connection to `http://127.0.0.1:5000/chat`
- **THEN** it sends `POST /chat/negotiate?negotiateVersion=1`, opens `ws://127.0.0.1:5000/chat?id=<token>`, and completes the handshake

#### Scenario: @j32.connect @R136 Start with negotiation skipped
- **WHEN** a program skips negotiation and starts a connection to `https://example.test/chat`
- **THEN** the client sends no negotiate request and opens `wss://example.test/chat`

#### Scenario: @j32.connect @R136 Negotiate refused
- **WHEN** the negotiate response is `{"error":"not allowed"}`
- **THEN** the start fails with a negotiate failure that holds `not allowed`

#### Scenario: @j32.connect @R136 WebSocket refused
- **WHEN** the server replies `401 Unauthorized` to the WebSocket upgrade
- **THEN** the start fails with a WebSocket failure that holds the status 401

#### Scenario: @j32.connect @R136 Handshake error
- **WHEN** the server replies to the handshake with an error
- **THEN** the start fails with a handshake failure that holds the server text

#### Scenario: @j32.connect @R136 Server that does not answer the handshake
- **WHEN** the server opens the WebSocket and sends nothing for 15 seconds on the test clock
- **THEN** the start has not ended one millisecond before the timeout, and at the timeout it fails with a handshake failure that says the step timed out

#### Scenario: @j32.connect @R136 Hub URL that is not valid
- **WHEN** a program parses `ftp://example.test/chat`, a URL with a fragment, and a URL with user information
- **THEN** each parse returns a typed error that names the broken rule

### Requirement: R137 Negotiate redirect

When a negotiate response holds a redirect, the client SHALL negotiate again at its `url` and SHALL use its access token for the next requests. If the client meets more than 100 redirects, then the start SHALL fail with a typed failure.

#### Scenario: @j32.connect @R137 One redirect
- **WHEN** the negotiate response holds a `url` and an `accessToken`
- **THEN** the client negotiates at that URL with that token as its bearer token and connects there

#### Scenario: @j32.connect @R137 Redirect loop
- **WHEN** every negotiate response redirects to another URL
- **THEN** the client follows 100 redirects, and the start fails with a redirect failure at the next one

### Requirement: R138 Invocations from the client

While connected, the client SHALL invoke a hub method and wait for its typed result, send a non-blocking invocation that returns when the message is written, and start a stream that gives typed items. If a Completion holds an error, then the client SHALL fail the call with a typed hub error that holds the text of the server.

#### Scenario: @j32.call @R138 Invoke with a result
- **WHEN** a client invokes `add` with `(1, 2)` and the hub returns 3
- **THEN** the call gives 3

#### Scenario: @j32.call @R138 Hub error
- **WHEN** the Completion for an invocation holds the error `denied`
- **THEN** the call fails with a hub error that holds `denied`

#### Scenario: @j32.call @R138 Send with no response
- **WHEN** a client sends `log` as a non-blocking invocation
- **THEN** the Invocation has no invocation ID, and the call returns when the message is written

#### Scenario: @j32.call @R138 Stream of items
- **WHEN** a client starts the stream `countTo` with 3 and the hub emits 1, 2, 3 and completes
- **THEN** the stream gives 1, 2, 3 in order and then ends

#### Scenario: @j32.call @R138 Result that does not decode
- **WHEN** the hub completes an invocation that expects an integer with a text value
- **THEN** the call fails with a typed decode failure that names the value path, and the connection stays open

### Requirement: R139 Client methods

The client SHALL accept a handler for each client method of the contract before the connection starts. When the server invokes a method that has a handler, the client SHALL run the handler with the decoded arguments, and SHALL return the handler result when the server waits for one. If the server invokes a method with no handler, then the client SHALL keep the connection open and report the method name to the program.

#### Scenario: @j32.call @R139 Message from the server
- **WHEN** the server invokes `receiveMessage` with `("ana", "hi")`
- **THEN** the handler gets the user name `ana` and the text `hi`

#### Scenario: @j32.call @R139 Message at connect
- **WHEN** the hub invokes `receiveMessage` on a client from its connected handler
- **THEN** the client handler gets that message

#### Scenario: @j32.call @R139 Client result
- **WHEN** the hub invokes the client call `confirm` on one client and the handler returns `true`
- **THEN** the hub handler receives `true`

#### Scenario: @j32.call @R139 Method with no handler
- **WHEN** the server invokes `unknownMethod`
- **THEN** the client keeps the connection open and reports the method name

### Requirement: R140 Cancellation from the client

When the task that reads a stream is cancelled, the client SHALL send a CancelInvocation for the stream ID and ignore later items. When the task that waits for a non-streaming invocation is cancelled, the client SHALL send a CancelInvocation only where the program declares a Moon-Lander server or a server of .NET 11 or later.

#### Scenario: @j32.call @R140 Cancel a stream
- **WHEN** the task that reads a stream is cancelled after two items
- **THEN** the client sends a CancelInvocation for the stream ID, the hub handler is cancelled, and later items are ignored

#### Scenario: @j32.call @R140 Cancel an invocation at a .NET 10 server
- **WHEN** a program declares a .NET 10 server and cancels an invocation
- **THEN** the client sends no CancelInvocation and ignores the later Completion

#### Scenario: @j32.call @R140 Cancel an invocation at a Moon-Lander server
- **WHEN** a program declares a Moon-Lander server and cancels an invocation
- **THEN** the client sends a CancelInvocation for the invocation ID

### Requirement: R141 Client keep-alive, close, and disconnect

While connected, the client SHALL send a Ping when it sent no message for the keep-alive interval (default 15 seconds) and SHALL close the connection with a timeout when it got no message for the server timeout (default 30 seconds), on a clock that tests can replace. A stop SHALL send a Close message and end the WebSocket. When the connection ends, the client SHALL fail every open invocation with a disconnect error and give the program the error text and the reconnect hint.

#### Scenario: @j32.drain @R141 Silent server
- **WHEN** the server sends nothing for 30 seconds on the test clock
- **THEN** the client sent one Ping at 15 seconds, and at 30 seconds it closes the connection and reports a timeout

#### Scenario: @j32.drain @R141 Server closes with an error
- **WHEN** the server sends a Close with the error `restart` and permits a reconnect while one invocation is open
- **THEN** the invocation fails with a disconnect error, and the program gets `restart` and the reconnect hint

#### Scenario: @j32.drain @R141 Client stop
- **WHEN** a program stops a connected client
- **THEN** the server receives a Close message, the WebSocket ends, and the hub gets a disconnect with a client-closed cause

#### Scenario: @j32.drain @R141 Stop with a server that reads late
- **WHEN** a program stops a client, and a keep-alive time and the server timeout pass before the server reads
- **THEN** each open invocation fails at once, the WebSocket stays open until the Close message is written or the handshake timeout passes, and the cause stays stopped

#### Scenario: @j32.drain @R141 Start that ends just after the WebSocket opened
- **WHEN** an interrupt or the handshake timeout ends the start of a client after the transport opened its WebSocket, and before the connection has it
- **THEN** the WebSocket ends with the scope of the start

#### Scenario: @j32.drain @R141 Transport lost
- **WHEN** the WebSocket ends without a Close message while one invocation is open
- **THEN** the invocation fails with a disconnect error, and the program gets a transport cause with no reconnect hint

### Requirement: R142 Access token and transports

Where the program gives an access token function, the client SHALL call it before each negotiate request and before each WebSocket start. The client SHALL send the token as a bearer header for negotiate. For the WebSocket it SHALL use the bearer header where the transport permits one, and the `access_token` query value otherwise. The client SHALL bound each call of the function with the handshake timeout. If the function gives no answer in time or fails, then the start SHALL fail at that step.

#### Scenario: @j32.connect @R142 Transport that permits headers
- **WHEN** a JVM client starts a WebSocket with a token
- **THEN** the upgrade request holds `Authorization: Bearer <token>` and the URL holds no `access_token`

#### Scenario: @j32.connect @R142 Transport without headers
- **WHEN** a client whose transport permits no WebSocket header, such as the Scala.js transport, starts a WebSocket with a token
- **THEN** the WebSocket URL holds the token in `access_token`, and the upgrade holds no bearer header

#### Scenario: @j32.connect @R142 Token asked for each request
- **WHEN** a client negotiates, is redirected once, and opens the WebSocket
- **THEN** the token function ran before the first negotiate request and the redirect token is used afterwards

#### Scenario: @j32.connect @R142 Token function that gives no answer
- **WHEN** the token function of a client gives no answer for 15 seconds before a negotiate request or before a WebSocket start
- **THEN** the start fails at 15 seconds, not one millisecond before, with the failure of that step, and the client sent no request

#### Scenario: @j32.connect @R142 Token function that fails
- **WHEN** the token function of a client fails with an error whose text holds a token
- **THEN** the start fails with the failure of that step, which names the type of the error and holds no text of it

### Requirement: R143 Client message depth and size limits

The client SHALL enforce a maximum nesting depth (default 64 levels) on negotiate responses, handshake responses, and hub messages from the server, and SHALL accept an optional maximum size for received messages. Where the program sets no maximum size, the client SHALL apply only the bound of its transport. If a received message exceeds a limit, then the client SHALL close the connection with a protocol error that names the limit.

#### Scenario: @j32.call @R143 Deep message closes the client connection
- **WHEN** a server sends a Completion 65 levels deep to a client with default options
- **THEN** the client closes the connection without a stack overflow and reports a protocol error that names the 64-level limit

#### Scenario: @j32.call @R143 Optional client message size limit
- **WHEN** a client sets a maximum message size and receives a larger message
- **THEN** the client closes the connection and reports a protocol error that names the byte limit

### Requirement: R152 Fragmented WebSocket messages

When a hub message arrives in more than one WebSocket fragment, the client SHALL join the fragments and SHALL handle the message as one text. The client SHALL bound a received message over all its fragments, and if a message passes the bound, then the client SHALL end the WebSocket with the close code `1009`. When the server sends no Close frame, a close SHALL end within the close wait. If a read was interrupted, then the next read SHALL end the WebSocket.

#### Scenario: @j33.fragments @R152 Message in two fragments
- **WHEN** a server sends one message as a text frame without the final flag and a continuation frame with it
- **THEN** the client gets the joined text as one message, and the connection stays open

#### Scenario: @j33.fragments @R152 Control frame between fragments
- **WHEN** a server sends a Ping between the two fragments of a message
- **THEN** the client answers with a Pong that holds the payload of the Ping, and gets the joined text

#### Scenario: @j33.fragments @R152 Fragments beyond the bound
- **WHEN** two fragments of five and of four bytes arrive at a client whose message bound is eight bytes
- **THEN** the client sends a Close frame with the code `1009`, and the WebSocket ends

#### Scenario: @j33.fragments @R152 Read that was interrupted
- **WHEN** the fiber that reads is interrupted after the first fragment of a message, and the program reads again
- **THEN** the WebSocket ends, and the program gets no text that lacks its first fragment

#### Scenario: @j33.fragments @R152 Server that never answers a close
- **WHEN** the program closes a connection and the server sends no Close frame
- **THEN** the close ends at the close wait, the connection to the server is freed, and each later read reports the end

### Requirement: R154 WebSocket over TLS on the JVM and Scala Native

Where the hub URL has the scheme `https` or `wss`, the JVM client and the Scala Native client SHALL open the WebSocket over TLS, SHALL accept the server certificate only when the trust store of the JVM, or on Scala Native the certificate files of OpenSSL and of the system, trust it, and SHALL verify that the certificate names the host of the URL. If the TLS handshake fails, then the open of the WebSocket SHALL fail before the upgrade request is sent, and the failure SHALL hold no token.

#### Scenario: @j33.secure @R154 Trusted certificate
- **WHEN** a JVM client opens a WebSocket at a `wss` URL whose server has a certificate that the client trusts for that host
- **THEN** the upgrade request reaches the server with the bearer token, and the client reads a message

#### Scenario: @j33.secure @R154 Unknown certificate
- **WHEN** a JVM client opens a WebSocket at a `wss` URL whose server has a certificate that signs itself
- **THEN** the open fails as an unreachable server, and the server gets no request

#### Scenario: @j33.secure @R154 Certificate for another host
- **WHEN** a JVM client opens a WebSocket at `wss://127.0.0.1` and the trusted certificate of the server names `other.test`
- **THEN** the open fails as an unreachable server, and the server gets no request

#### Scenario: @j36.secure @R154 Trusted certificate on Scala Native
- **WHEN** a Scala Native client opens a WebSocket at a `wss` URL, and the certificate files of OpenSSL and of the system, with the one that `SSL_CERT_FILE` adds, hold the certificate of the server for that host
- **THEN** the upgrade request reaches the server with the bearer token, and the client reads a message

#### Scenario: @j36.secure @R154 Certificates that Scala Native refuses
- **WHEN** a Scala Native client opens a WebSocket at a `wss` URL whose server has a certificate that signs itself, or a trusted one that names another host
- **THEN** each open fails as an unreachable server, and the server gets no request

### Requirement: R153 Upload streams from the client

When the program invokes a hub method that has an upload stream, the client SHALL send the stream ID with the invocation, each item as a stream item, and the end of the stream as a completion. The client SHALL take the next item from the program only when the socket took the item before. When the invocation ends before the stream, or the source of the items fails, the client SHALL take no further item and SHALL end the stream with an error.

#### Scenario: @j33.uploads @R153 Sum of an upload stream
- **WHEN** a client invokes `total(5)` with an upload stream of the numbers 1 to 200
- **THEN** the result is 20105

#### Scenario: @j33.uploads @R153 Invocation that ends first
- **WHEN** the server completes the invocation with an error while the upload stream still has items
- **THEN** the client takes no further item of the stream, sends the end of the stream with an error, and the connection stays open

#### Scenario: @j33.uploads @R153 Caller that is interrupted
- **WHEN** the fiber that waits for the result of an invocation with an upload stream is interrupted
- **THEN** the client releases the source of the items and then sends the end of the stream with an error

#### Scenario: @j33.uploads @R153 Caller that is interrupted at any step
- **WHEN** the fibers that invoke 3000 calls with an upload stream are interrupted, each after another number of steps
- **THEN** each stream that an invocation on the wire names has one end, behind its invocation and its items, and no call stays open

#### Scenario: @j33.uploads @R153 Source that fails
- **WHEN** the source of the items throws after its first item
- **THEN** the client sends the end of the stream with an error that holds nothing of what was thrown, and no clean end

#### Scenario: @j33.uploads @R153 Slow socket
- **WHEN** the socket takes no message after the invocation while a program has three items for an upload stream
- **THEN** the client takes one item and no second one, and when the socket takes messages again the items follow the invocation in order

### Requirement: R151 Client targets

The client SHALL run on the JVM, on Scala.js, and on Scala Native for Linux. On Scala.js one linked program SHALL run in Chromium, in Node.js and in Bun. The Scala.js transport SHALL reach its host only through `fetch` and `WebSocket`, and SHALL need no module of Node.js.

#### Scenario: @j33.browser @R151 Same program on three hosts
- **WHEN** one linked Scala.js client program runs the scenario list in Chromium, in Node.js and in Bun against one server of this port
- **THEN** each scenario that the pair supports passes on each host

#### Scenario: @j33.web @R151 Host with only the two globals
- **WHEN** the Scala.js transport negotiates and opens a WebSocket through a host of the test, while the globals `fetch` and `WebSocket` of the runtime fail each call
- **THEN** the connection starts, and no global was called

#### Scenario: @j36.native @R151 Scala Native program
- **WHEN** a Scala Native client program runs the scenario list on Linux against one server of this port
- **THEN** each scenario that the pair supports passes

#### Scenario: @j36.native @R151 Program with the connection core only
- **WHEN** a Scala Native program uses the connection core with a transport of its own on Linux or Windows
- **THEN** it builds and links without OpenSSL and without the network modules of Kyo

### Requirement: R157 Transport of the web platform

The Scala.js transport SHALL send negotiate with `fetch` and open the socket with `WebSocket`, with the token in `access_token`. A start that fails SHALL end as a typed failure that holds no URL and no token. After the end of a socket, each read SHALL give the end and each write SHALL be refused. If the wait for the open is interrupted, or a message is not text, then the transport SHALL close the socket. A `close` SHALL end the socket at once, with no wait for the server.

#### Scenario: @j33.web @R157 Token of the WebSocket
- **WHEN** a Scala.js client with a token function starts a connection
- **THEN** the negotiate request holds `Authorization: Bearer <token>`, and the WebSocket URL holds the token in `access_token`

#### Scenario: @j33.web @R157 WebSocket that does not open
- **WHEN** the server refuses the upgrade with the status 401, or no server listens
- **THEN** the start fails with the failure of the WebSocket step, which holds no status and no part of the URL

#### Scenario: @j33.web @R157 Negotiate that is rejected
- **WHEN** `fetch` is rejected with an error whose message holds the URL
- **THEN** the start fails with a failure that names the type of the error and holds no part of the URL

#### Scenario: @j33.web @R157 Socket that the server closed
- **WHEN** the server closes the WebSocket with the code 1000, and the client reads two times and writes
- **THEN** both reads give the end with the code 1000, and the write is refused

#### Scenario: @j33.web @R157 Open that is interrupted
- **WHEN** the fiber that waits for the WebSocket to open is interrupted, before the host opened the socket or right after
- **THEN** the transport closes the WebSocket

#### Scenario: @j33.web @R157 Binary message
- **WHEN** the server sends a binary message
- **THEN** the transport closes the WebSocket with the code 1000, and the reader gets the end

#### Scenario: @j33.web @R157 Close toward a server that answers nothing
- **WHEN** the client closes a WebSocket whose server sends no Close frame
- **THEN** the reader gets the end at once

#### Scenario: @j33.web @R157 Write to a slow server
- **WHEN** more than 1 MiB of a WebSocket waits unsent and the client writes
- **THEN** the write waits until less waits, and is refused when the socket ends meanwhile

#### Scenario: @j33.web @R157 Negotiate that is interrupted
- **WHEN** the fiber that waits for the negotiate response is interrupted, and the response arrives later
- **THEN** the transport drops the response

### Requirement: R613 Network backend of the Scala Native client

The Scala Native client SHALL run its connections on Linux, on `epoll`. Where the program chose no backend of `kyo-net` and did not use `kyo-net` before, the client SHALL choose `epoll`. If `kyo-net` runs or would run on another backend, or the system is not Linux, then negotiate and the open of the WebSocket SHALL fail before they connect, and the failure SHALL name the cause.

#### Scenario: @j36.native @R613 No choice of the program
- **WHEN** a Scala Native program on Linux names no backend and starts a connection, on a machine where `io_uring` can run
- **THEN** the connection runs on `epoll`

#### Scenario: @j36.native @R613 HTTP call before the connection
- **WHEN** a Scala Native program without liburing calls `HttpClient` on Linux, names no backend, and then starts a connection
- **THEN** the connection runs on `epoll`

#### Scenario: @j36.native @R613 HTTP call before the connection where io_uring runs
- **WHEN** a Scala Native program with liburing calls `HttpClient` on a Linux machine where `io_uring` can run, names no backend, and then starts a connection
- **THEN** the start fails as an unreachable server with the cause `UnsupportedNetBackend`

#### Scenario: @j36.native @R613 Another backend by name
- **WHEN** the variable `KYO_NET_BACKEND` names `io_uring` and a Scala Native program starts a connection, with or without liburing
- **THEN** the start fails as an unreachable server with the cause `UnsupportedNetBackend`, and no connection is made

#### Scenario: @j36.native @R613 System that is not Linux
- **WHEN** a Scala Native program on macOS negotiates and opens a WebSocket
- **THEN** each of the two fails as an unreachable server with the cause `UnsupportedNetBackend`, and no connection is made
