# signalr-hubs Specification

## ADDED Requirements

### Requirement: R155 Upload streams that wait for their handler

While a handler has not read the items of an upload stream, the hub session SHALL hold at most `maxUploadItems` of them and SHALL make the client wait for room without closing the connection. A call with an upload stream SHALL start without waiting for another call. While the session waits for room, the client timeout SHALL NOT count, and the end of the transport SHALL end the session. When the client timeout ends a session, its Close message SHALL allow a reconnect.

#### Scenario: @j33.uploads @R155 Stream longer than the buffer
- **WHEN** a client sends 50 items of an upload stream at once to a hub whose buffer holds 2 items
- **THEN** the handler reads the 50 items in order, and the connection stays open

#### Scenario: @j33.uploads @R155 Busy handler and silent client
- **WHEN** an upload item waits for its handler while five client timeouts pass
- **THEN** the connection stays open, and after the handler ended the silent client is timed out with a Close message that allows a reconnect

#### Scenario: @j33.uploads @R155 Client that goes away
- **WHEN** the transport of a client ends while its upload item waits for a handler
- **THEN** the session ends as closed by the client, and the handler is cancelled

#### Scenario: @j33.uploads @R155 Two uploads whose items interleave
- **WHEN** a client starts two invocations with an upload stream each on a hub that runs one call at a time, and sends the items of the second one first
- **THEN** both handlers read their items, and both invocations complete

#### Scenario: @j33.uploads @R155 Upload beside a call that holds the lane
- **WHEN** a client invokes a method with an upload stream while another call of its connection runs
- **THEN** the upload call completes while the other call still runs

#### Scenario: @j33.uploads @R155 Handler that still reads when the connection ends
- **WHEN** the transport of a client ends while a handler reads an upload stream that has not ended
- **THEN** the read fails, and the handler sees no clean end of the stream

#### Scenario: @j33.uploads @R155 Stop of the runtime
- **WHEN** the runtime stops while an upload item waits for a handler
- **THEN** the session ends as stopped by the server, and the handler is cancelled
