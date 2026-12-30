# signalr-client Specification

## ADDED Requirements

### Requirement: R153 Upload streams from the client

When the program invokes a hub method that has an upload stream, the client SHALL send the stream ID with the invocation, each item as a stream item, and the end of the stream as a completion. The client SHALL take the next item from the program only when the socket took the item before. When the invocation ends or the connection closes, the client SHALL take no further item and SHALL forget the stream.

#### Scenario: @j33.uploads @R153 Sum of an upload stream
- **WHEN** a client invokes `total(5)` with an upload stream of the numbers 1 to 200
- **THEN** the result is 20105

#### Scenario: @j33.uploads @R153 Invocation that ends first
- **WHEN** the server completes the invocation with an error while the upload stream still has items
- **THEN** the client takes no further item of the stream, and the connection stays open

#### Scenario: @j33.uploads @R153 Slow socket
- **WHEN** the socket takes no message while a program has three items for an upload stream
- **THEN** the client takes at most one item, and when the socket takes messages again the items follow the invocation in order
