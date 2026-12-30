# signalr-hubs Specification

## ADDED Requirements

### Requirement: R155 Upload streams that wait for their handler

While a handler has not read the items of an upload stream, the hub session SHALL hold at most `maxUploadItems` of them and SHALL make the client wait for room without closing the connection. A call of a method that takes an upload stream SHALL start without waiting for another call. While the session waits for room, the client timeout SHALL NOT count, and the end of the transport SHALL end the session. When the client timeout ends a session, its Close message SHALL allow a reconnect.

#### Scenario: @j33.uploads @R155 Stream longer than the buffer
- **WHEN** a client sends 50 items of an upload stream at once to a hub whose buffer holds 2 items
- **THEN** the handler reads the 50 items in order, and the connection stays open

#### Scenario: @j33.uploads @R155 Busy handler and silent client
- **WHEN** an upload item waits for its handler while three client timeouts pass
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

### Requirement: R156 Upload streams that a method takes

A hub method SHALL declare the upload streams that it takes, and its handler SHALL be bound with the same number. The hub SHALL refuse a call with another number in its turn, with an error that names both numbers, and SHALL keep none of its items. Unanswered calls of a connection SHALL hold at most `maxUploadStreams` upload streams; the hub SHALL refuse a call beyond that and keep the connection open. A handler SHALL read only the upload stream of its own call, and none of it after its answer.

#### Scenario: @j33.uploads @R156 Stream for a method that takes none
- **WHEN** a client invokes a method that takes no upload stream with one stream ID and five items, while another call holds the only lane, and then invokes a method that takes one
- **THEN** the upload call completes first, and the other call completes in its turn with the error `An unexpected error occurred invoking 'hold' on the server. HubException: Client sent 1 stream(s), Hub method expects 0.`

#### Scenario: @j33.uploads @R156 Wrong number of streams for a method that takes one
- **WHEN** a client invokes a method that takes one upload stream with no stream ID, and then with two
- **THEN** each call completes with an error that names the number that the client sent and the number 1

#### Scenario: @j33.uploads @R156 More held streams than the limit
- **WHEN** a client sends three invocations with an upload stream each, and the end of each stream, to a hub that holds two upload streams and whose handlers have not answered
- **THEN** the third invocation completes with an error, the connection stays open, and an invocation that follows the answers of the first two completes

#### Scenario: @j33.uploads @R156 Stream ID that a call still reads
- **WHEN** a client uses the ID of an upload stream that ended again, with more items than a buffer holds, while the call that reads that stream has not answered
- **THEN** the new invocation completes with an error that names the stream, the first call gets none of the new items, and an invocation that follows completes

#### Scenario: @j33.uploads @R156 Cancelled call that held a stream
- **WHEN** a client cancels an invocation with an upload stream on a hub that holds one upload stream, and then sends another one
- **THEN** the second invocation completes

#### Scenario: @j33.uploads @R156 Handler bound with another number of streams
- **WHEN** a handler is bound for a method that takes one upload stream where the contract declares none, or for one that takes none where the contract declares one
- **THEN** the binding fails with an error that names the method and both numbers

#### Scenario: @j33.uploads @R156 Read of a stream that is not the one of the call
- **WHEN** a handler reads the upload stream of another call that holds an item, and reads its own stream after its call answered
- **THEN** both reads fail, neither gives a clean end of a stream, and the other call reads its item

#### Scenario: @j33.uploads @R156 Recorder and a stream that it was not given
- **WHEN** a handler under the recorder reads an upload stream that the recorder was not given
- **THEN** the read fails as it does in the runtime
