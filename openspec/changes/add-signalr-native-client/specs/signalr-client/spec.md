## RENAMED Requirements

- FROM: `### Requirement: R154 WebSocket over TLS on the JVM`
- TO: `### Requirement: R154 WebSocket over TLS on the JVM and Scala Native`

## MODIFIED Requirements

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
- **WHEN** a Scala Native program uses the connection core with a transport of its own on Linux, macOS or Windows
- **THEN** it builds and links without OpenSSL and without the network modules of Kyo

## ADDED Requirements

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
