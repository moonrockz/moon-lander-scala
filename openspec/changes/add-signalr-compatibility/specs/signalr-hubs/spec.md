# signalr-hubs Specification

## ADDED Requirements

### Requirement: R155 Upload streams that wait for their handler

While a handler has not read the items of an upload stream, the hub session SHALL hold at most `maxUploadItems` of them and SHALL make the client wait for room without closing the connection. While the session waits for that room, the client timeout SHALL NOT count, and the end of the transport SHALL end the session. When the client timeout ends a session, its Close message SHALL allow a reconnect.

#### Scenario: @j33.uploads @R155 Stream longer than the buffer
- **WHEN** a client sends 50 items of an upload stream at once to a hub whose buffer holds 2 items
- **THEN** the handler reads the 50 items in order, and the connection stays open

#### Scenario: @j33.uploads @R155 Busy handler and silent client
- **WHEN** an upload item waits for its handler while five client timeouts pass
- **THEN** the connection stays open, and after the handler ended the silent client is timed out with a Close message that allows a reconnect

#### Scenario: @j33.uploads @R155 Client that goes away
- **WHEN** the transport of a client ends while its upload item waits for a handler
- **THEN** the session ends as closed by the client, and the handler is cancelled
