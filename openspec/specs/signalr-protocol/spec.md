# signalr-protocol Specification

## Purpose

Read, validate, and write ASP.NET Core SignalR Hub Protocol v1 JSON messages with `0x1E` record-separator framing, strict field and nesting-depth checks, handshake and negotiate payloads with redacted secrets, an immutable endpoint protocol state machine, and deterministic keep-alive/timeout transitions across JVM, Scala.js, and Scala Native.

## Requirements

### Requirement: R110 Record separator framing and bounds

A text chunk SHALL hold zero or more messages terminated by `0x1E`, yielding complete messages in order while retaining an incomplete trailing fragment with exact UTF-8 byte accounting across split surrogate pairs. Parsed JSON inputs SHALL enforce positive `DepthLimit` (default 64) without stack overflow on deep inputs or deep serialized values, and `SizeLimit` (default 32768 UTF-8 bytes) SHALL apply to each individual unframed message (excluding `0x1E`) and any incomplete trailing fragment.

#### Scenario: @j31.frame @R110 Split and batched frames with bounds
- **WHEN** two Ping messages arrive in one chunk, another Ping splits across two chunks, two 20,000-byte messages arrive in one chunk, and a 65-level nested JSON message arrives
- **THEN** the three Pings and both 20,000-byte messages succeed in order while the 65-level message fails with `MessageTooDeep(64)`

#### Scenario: @j31.frame @R110 Per-message size limit and non-positive limit rejection
- **WHEN** a single message exceeds `SizeLimit` in UTF-8 bytes (or an incomplete fragment exceeds `SizeLimit`), or a caller constructs `DepthLimit` or `SizeLimit` with zero or negative input
- **THEN** the oversized message or fragment fails with `MessageTooLarge` naming the limit and non-positive constructors return typed `LimitError`

### Requirement: R111 Handshake, negotiate payloads, and token privacy

The first message from a client SHALL be a JSON handshake request with protocol name and version `1`; the server SHALL reply `{}` for `json` or an error response and close otherwise, and SHALL close without a handshake response if a hub message arrives first. Negotiate responses SHALL parse version 0/1 connections, redirects, and refusals while ignoring unknown properties and redacting `ConnectionToken` and `AccessToken` from string, debug, parse-error, and JSON-syntax-error outputs.

#### Scenario: @j31.handshake @R111 JSON handshake and unsupported protocol refusal
- **WHEN** a server receives `{"protocol":"json","version":1}` with `0x1E` on one connection and `{"protocol":"messagepack","version":1}` with `0x1E` on another
- **THEN** the first replies `{}` with `0x1E` and opens, while the second replies with an error naming `messagepack` and closes

#### Scenario: @j31.handshake @R111 Negotiate parsing and token redaction on success and parse errors
- **WHEN** a negotiate v1 response with unknown properties is parsed and formatted, and an invalid `ConnectionToken` or truncated token-bearing negotiate JSON fails to parse
- **THEN** unknown properties are ignored, the connection ID is shown, and no string, debug, or error output contains raw token text

### Requirement: R112 Strict hub message types and parsed identifiers

The protocol SHALL support SignalR message types 1–7 (`Invocation`, `StreamItem`, `Completion`, `StreamInvocation`, `CancelInvocation`, `Ping`, `Close`) with strict field, type, and string-map `headers` checks (rejected on `Ping`). A `Completion` SHALL hold exactly one of `NoResult`, `Result`, or `Error`. All protocol identifiers SHALL be parsed domain types enforcing Unicode scalar value length limits, rejecting unpaired surrogates and disallowed characters.

#### Scenario: @j31.frame @R112 Strict validation and exclusive Completion outcome
- **WHEN** the reader parses a Completion holding both `result` and `error`, a Ping with an unknown field, or a message with `"type":8`
- **THEN** each fails with a typed `ProtocolError` naming the violated rule or unsupported type

#### Scenario: @j31.frame @R112 Invocation identifier Unicode scalar boundary
- **WHEN** a caller parses a 128-scalar invocation ID and a 129-scalar invocation ID
- **THEN** the 128-scalar ID succeeds and the 129-scalar ID fails with `IdentifierError` naming the 128-character limit

### Requirement: R113 Endpoint state machine, streaming, uploads, and cancellation

Client and server call IDs SHALL stay independent across opposite directions, while incoming `streamIds` SHALL NOT collide with each other, open incoming invocations, or open outgoing invocations. Duplicate open IDs, replies to unknown or finished IDs, a result after stream items, and replies to non-blocking calls SHALL emit `Violation`, `Close(allowReconnect = false)`, and `Closed`. `CancelInvocation` SHALL cancel open streams and regular calls and ignore unknown IDs.

#### Scenario: @j31.stream @R113 Streaming, uploads, and cancellation
- **WHEN** a client runs a `StreamInvocation`, uploads items on a declared stream ID, and cancels an open stream
- **THEN** items arrive in order, cancellation suppresses further items while allowing the final `Completion`, and unknown cancel IDs keep the connection open

#### Scenario: @j31.frame @R113 Namespace isolation and same-direction collision rejection
- **WHEN** client and server both use invocation ID `4`, then the client reuses open ID `4`, or sends a `streamId` matching an open server-started invocation ID
- **THEN** opposite-side reuse succeeds while same-side duplicate ID and same-direction `streamId` collision emit `Violation` and close the connection

### Requirement: R114 Keep-alive and timeout boundaries

A connection timer model SHALL enforce parsed positive `TimeLimit` boundaries for handshake timeout (default 15s), keep-alive interval (default 15s), and peer timeout (default 30s), prioritizing timeout over ping. The timer SHALL take the state of the connection from its protocol state, and SHALL NOT keep a record of the handshake of its own. Kyo virtual-time `Clock` verification SHALL prove no trigger immediately before each boundary and exact action at the boundary.

#### Scenario: @j31.stream @R114 Virtual-time keep-alive and timeout boundaries
- **WHEN** virtual time advances to 1 ms before and exactly at the handshake timeout, keep-alive interval, and peer timeout
- **THEN** no action fires before each deadline, ping fires at the keep-alive boundary, and timeout fires at the timeout boundary

#### Scenario: @j31.stream @R114 A connection whose protocol ended gets no ping
- **WHEN** the protocol of a connection has ended, for example because the client sent its handshake and its Close message in one text while `onConnected` still runs, and the keep-alive interval passes
- **THEN** the timer asks for no ping and sleeps on, and the peer timeout still ends the connection when the peer stays silent
