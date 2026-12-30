# signalr-client Specification

## ADDED Requirements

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

### Requirement: R154 WebSocket over TLS on the JVM

Where the hub URL has the scheme `https` or `wss`, the JVM client SHALL open the WebSocket over TLS, SHALL accept the server certificate only when the trust store of the platform trusts it, and SHALL verify that the certificate names the host of the URL. If the TLS handshake fails, then the open of the WebSocket SHALL fail before the upgrade request is sent, and the failure SHALL hold no token.

#### Scenario: @j33.secure @R154 Trusted certificate
- **WHEN** a JVM client opens a WebSocket at a `wss` URL whose server has a certificate that the client trusts for that host
- **THEN** the upgrade request reaches the server with the bearer token, and the client reads a message

#### Scenario: @j33.secure @R154 Unknown certificate
- **WHEN** a JVM client opens a WebSocket at a `wss` URL whose server has a certificate that signs itself
- **THEN** the open fails as an unreachable server, and the server gets no request

#### Scenario: @j33.secure @R154 Certificate for another host
- **WHEN** a JVM client opens a WebSocket at `wss://127.0.0.1` and the trusted certificate of the server names `other.test`
- **THEN** the open fails as an unreachable server, and the server gets no request
