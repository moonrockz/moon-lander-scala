# signalr-client Specification

## ADDED Requirements

### Requirement: R153 Upload streams from the client

When the program invokes a hub method that has an upload stream, the client SHALL send the stream ID with the invocation, each item as a stream item, and the end of the stream as a completion. While upload items wait for the socket, the client SHALL hold at most 32 of them for one connection and SHALL make the producer wait. When the invocation ends or the connection closes, the client SHALL stop the producer and SHALL forget the stream.

#### Scenario: @j33.uploads @R153 Sum of an upload stream
- **WHEN** a client invokes `sum(5)` with an upload stream of the numbers 1 to 200
- **THEN** the result is 20105

#### Scenario: @j33.uploads @R153 Invocation that ends first
- **WHEN** the server completes the invocation with an error while the upload stream still has items
- **THEN** the producer stops, and the client sends no further item of that stream

#### Scenario: @j33.uploads @R153 Slow socket
- **WHEN** the socket takes no message while a producer has 100 items
- **THEN** the producer waits after 32 items
