# signalr-client Specification

## ADDED Requirements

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
