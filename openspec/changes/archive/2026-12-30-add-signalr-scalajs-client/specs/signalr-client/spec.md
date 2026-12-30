# signalr-client Specification

## ADDED Requirements

### Requirement: R151 Client targets

The client SHALL run on the JVM and on Scala.js. On Scala.js one linked program SHALL run in Chromium, in Node.js and in Bun. The Scala.js transport SHALL reach its host only through `fetch` and `WebSocket`, and SHALL need no module of Node.js.

#### Scenario: @j33.browser @R151 Same program on three hosts
- **WHEN** one linked Scala.js client program runs the scenario list in Chromium, in Node.js and in Bun against one server of this port
- **THEN** each scenario that the pair supports passes on each host

#### Scenario: @j33.web @R151 Host with only the two globals
- **WHEN** the Scala.js transport negotiates and opens a WebSocket through a host of the test, while the globals `fetch` and `WebSocket` of the runtime fail each call
- **THEN** the connection starts, and no global was called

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

## MODIFIED Requirements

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
