# Design

## Context

`moonrockz/moon-lander` pins the SignalR protocol, payload codec, and hub specifications at
commit `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. In Scala 3 + Kyo (`moon-lander-scala`),
Slice J3.1 delivers the pure protocol core, payload codecs, typed hub contract/binding/addressing
layer, an in-memory Kyo hub session runtime, and reusable cross-platform black-box TCK suites on
JVM, Scala.js, and Scala Native. HTTP/WebSocket server & client transports (`signalr-server`,
`signalr-client`), HTTP credential extraction (`signalr-authentication`), and cross-runtime
ASP.NET Core / `@microsoft/signalr` peer execution (`signalr-compatibility`) stay deferred to
J3.2 and J3.3.

## Goals / Non-Goals

**Goals:**
- Wire-compatible ASP.NET Core SignalR JSON Hub Protocol v1 framing (`0x1E`), handshake,
  negotiate v0/v1/redirect/refused, messages 1–7, strict validation, and iterative depth/size limits.
- Idiomatic Scala 3 ADTs (`enum`, `opaque type`, `final case class`), Domain Modeling Made
  Functional (parse, don't validate; smart constructors; redacted secrets; unrepresentable invalid
  `Completion` states), and immutable collections (`Chunk`, `Vector`, `Map`).
- Pure, zero-I/O `moon-lander-signalr` compile classpath (`dependsOn(core)` only; no `kyo-core`).
- Format-neutral `HubValue` tree and composable `Codec[A]` / `Arguments[A]` matching
  System.Text.Json Web defaults (camelCase, numeric enums, Base64 bytes, 100-ns .NET-compatible
  ISO-8601 UTC timestamps, JS safe 64-bit integers, strict non-rounding number decoding).
- Typed `HubContract`, complete `HubBuilder`, inspectable `Target`, pure `Membership`, `Recorder`,
  Kyo `KeepAliveLoop`, and an in-memory Kyo `HubRuntime` / `HubSession` supporting lifecycle
  guards, sequential execution, streaming backpressure, bounded uploads with cleanup, slow-client
  eviction, and Kyo virtual-time (`Clock.withTimeControl`) keep-alive/timeout boundaries.
- Public reusable cross-platform TCK (`moon-lander-signalr-tck`) + `kyo-test-prop` property laws
  + JVM `cucumber-scala` acceptance scenarios (`@j31.*`, `@R110–R119`).

**Non-Goals:**
- Socket, HTTP, or WebSocket transport I/O (`signalr-server`, `signalr-client`).
- HTTP header/query token middleware (`signalr-authentication`).
- Spawning external .NET 10/11 or Node `@microsoft/signalr` peer processes (`signalr-compatibility`).
- MessagePack, SSE, Long Polling, stateful reconnect (types 8–9), or multi-node backplane.

## Decisions

### PROTO-1. Pure iterative JSON reader/writer, surrogate-safe UTF-8 framing, and bounds (Call)

Write a small, pure, zero-dependency RFC 8259 JSON parser and serializer inside
`moon-lander-signalr` instead of delegating to `ujson` or recursive parser combinators.

```scala
opaque type DepthLimit = Int // positive levels, default 64
opaque type SizeLimit = Int  // positive UTF-8 bytes, default 32768
opaque type CountLimit = Int // positive counts, defaults 128 (outgoing sends), 1 (parallel calls)

final case class FrameBuffer private (
    parts: List[String],
    pendingUnits: Int,
    pendingUtf8Bytes: Int,
    endsWithHighSurrogate: Boolean
):
  def push(chunk: String): (FrameBuffer, Vector[String])
```

- **Why:** SignalR requires four guarantees simultaneously: (1) reject duplicate JSON object keys,
  (2) inspect exact raw number lexemes so `1.0000000000000001` is not treated as an integer while
  `1e2` is `100` and 64-bit signed/unsigned integers never lose precision through IEEE-754 doubles,
  (3) reject nesting deeper than `DepthLimit` (default 64) before building deep ASTs, and
  (4) serialize arbitrarily deep `HubValue` trees (e.g., 3,000 nested arrays/maps) without call
  stack overflow on JVM, Scala.js, or Scala Native.
- **Surrogate-safe UTF-8 byte length & per-message `SizeLimit`:** `utf8Length(s)` scans UTF-16
  code units while coalescing valid surrogate pairs (`0xD800..0xDBFF` + `0xDC00..0xDFFF`) as 4
  UTF-8 bytes (lone surrogates count as 3-byte `U+FFFD` matching `String.getBytes(UTF_8)`).
  `FrameBuffer` tracks `endsWithHighSurrogate: Boolean` so a surrogate pair split across two chunks
  adjusts `pendingUtf8Bytes` by `-2` (`3 + 3 - 2 = 4`), preserving chunk-splitting associativity.
  `SizeLimit` applies to each individual unframed message (excluding `0x1E`) and immediately to
  any incomplete trailing fragment whose `pendingUtf8Bytes > limit` — NOT to a multi-message chunk.
- **Performance:** `FrameBuffer` appends chunks in O(1) without quadratic string concatenation;
  `utf8Length` allocates zero byte arrays; `DepthLimit`, `SizeLimit`, and `CountLimit` are
  zero-allocation `opaque type` wrappers over `Int`; both JSON parsing and serialization use
  explicit heap stacks.
- **Alternative considered:** Reusing `ujson` from `config`/`diagnostics`. Rejected because `ujson`
  recursively parses into `ujson.Value`, uses `Double` for all numbers, and overwrites duplicate keys.

### PROTO-2. Domain types, wire message ADTs, secret redaction, and glossary disambiguation (Owner)

Model all identifiers and secrets as parsed domain types, and model `HubMessage` and `Outcome` as
closed Scala 3 `enum`s so illegal wire states (such as a hub completion carrying both `result` and
`error`) are unrepresentable.

```scala
opaque type HubName = String      // 1..128 ASCII letters/digits/'-'/'_', starts with ASCII letter
opaque type MethodName = String   // 1..128 Unicode scalars, no control/whitespace/unpaired surrogates
opaque type InvocationId = String // 1..128 Unicode scalars, no control/unpaired surrogates
opaque type StreamId = String     // 1..128 Unicode scalars, no control/unpaired surrogates
opaque type ConnectionId = String // 1..256 Unicode scalars, no control/whitespace/unpaired surrogates
opaque type UserId = String       // 1..256 Unicode scalars, no control/unpaired surrogates
opaque type GroupName = String    // 1..256 Unicode scalars, no control/unpaired surrogates
opaque type EndpointPath = String // 1..256 chars, leading '/', non-empty unreserved segments

// Final classes with private constructors so `toString` ALWAYS returns "[REDACTED]"
// (Scala opaque types erase to String, so `s"$token"` would leak raw text!).
final class ConnectionToken private (private val raw: String):
  def expose: String = raw
  override def toString: String = "[REDACTED]"

final class AccessToken private (private val raw: String):
  def expose: String = raw
  override def toString: String = "[REDACTED]"

enum Outcome derives CanEqual:
  case NoResult
  case Result(value: HubValue)
  case Error(message: String)

enum HubMessage derives CanEqual:
  case Invocation(invocationId: Option[InvocationId], target: MethodName, arguments: Vector[HubValue], streamIds: Vector[StreamId], headers: Headers)
  case StreamItem(invocationId: InvocationId, item: HubValue, headers: Headers)
  case Completion(invocationId: InvocationId, outcome: Outcome, headers: Headers)
  case StreamInvocation(invocationId: InvocationId, target: MethodName, arguments: Vector[HubValue], streamIds: Vector[StreamId], headers: Headers)
  case CancelInvocation(invocationId: InvocationId, headers: Headers)
  case Ping
  case Close(error: Option[String], allowReconnect: Boolean, headers: Headers)
```

- **Unicode scalar counting:** Identifier smart constructors iterate Unicode code points
  (coalescing surrogate pairs, rejecting lone UTF-16 surrogates as `CharNotAllowed`) so character
  limits match upstream MoonBit scalar counts identically on JVM, Scala.js, and Scala Native.
- **Secret redaction across values AND errors:** `ConnectionToken` and `AccessToken` are `final class`es
  whose `toString` always returns `"[REDACTED]"`. Furthermore, `ConnectionToken.parse` and
  `AccessToken.parse` always populate `IdentifierError.text` with `"[REDACTED]"` (never the raw
  input), and `ProtocolError.InvalidJson` reports structural syntax reason and character offset
  without echoing raw JSON input slices so truncated token-bearing negotiate payloads never leak.
- **Wire encoding note:** SignalR Hub Protocol is an external wire standard that mandates
  `{"type":1,...}` with numeric discriminators (1–7) and record separator `0x1E`; codecs document
  this external format requirement explicitly.
- **Glossary disambiguation (`CONTEXT.md`):** `enclosing-host-controls` already owns the
  **Completion** glossary term in `CONTEXT.md`. SignalR's glossary entry in `CONTEXT.md` is
  qualified as **Hub completion (`HubMessage.Completion`)** so both entries stay unambiguous.
- **Divergence from MoonBit `TimeLimit`:** Reuse `moonrockz.lander.core.TimeLimit` directly for
  keep-alive, client timeout, handshake timeout, and drain intervals rather than defining a
  duplicate `TimeLimit` type in `signalr`.

### PROTO-3. Immutable endpoint state machine, same-direction ID disjointness, and keep-alive (Call)

Keep `ProtocolState` and `KeepAlive` as pure, immutable state machines in `moon-lander-signalr`
(zero `kyo-core` dependency), and place the Kyo `Clock` runner (`KeepAliveLoop`) in
`moon-lander-hubs`.

```mermaid
stateDiagram-v2
  [*] --> Handshake
  Handshake --> Open: Valid JSON v1 handshake
  Handshake --> Closed: Refused / invalid / hub message before handshake
  Open --> Open: Invocation / StreamInvocation / StreamItem / Completion / Cancel / Ping
  Open --> Closed: Peer Close / Local Close / Protocol Violation (sends Close)
```

- `ProtocolState.receive(chunk: String): (ProtocolState, Vector[Output])` never throws; every
  framing, size, depth, JSON, field, or state violation emits `Output.Violation(err)`,
  `Output.Send(Close(..., allowReconnect = false).toFrame)`, and `Output.Closed`.
- **Namespace & same-direction collision rules:**
  - Client-chosen and server-chosen `InvocationId`s remain independent across opposite call
    directions (`Server.received` and `Server.started` may both hold `"4"`).
  - Because `StreamItem` (type 2) and `Completion` (type 3) share the `"invocationId"` wire field
    for both replies to `started` calls and upload items/completions for `uploadsIn` in the same
    wire direction, incoming `streamIds` MUST NOT collide with each other, with the peer's open
    `received` `invocationId`s, OR with this endpoint's open `started` `invocationId`s (emitting
    `Violation(StreamIdInUse)`). Likewise, an incoming `Invocation`/`StreamInvocation` `invocationId`
    MUST NOT collide with an open `uploadsIn` stream ID (`Violation(InvocationIdInUse)`).
  - Outgoing ID allocation in `ProtocolState.call` uses decimal counters for clients and `"s<n>"`
    for servers, advancing past any ID currently open in `started`, `uploadsOut`, or `uploadsIn`.
- `KeepAlive` operates on epoch milliseconds (`Long`) with `TimeLimit` defaults (15s keep-alive,
  30s peer timeout, 15s handshake timeout). `KeepAlive.action(nowMillis)` prioritizes
  `HandshakeTimedOut` (pre-handshake) and `TimedOut` over `SendPing`.
- `KeepAliveLoop` (in `moon-lander-hubs`) drives `KeepAlive` against Kyo `Clock.now` and
  `Async.sleep`, verified in TCK tests with `Clock.withTimeControl` at `deadline - 1.millis` and
  exact `deadline`.

### CODEC-1. Neutral `HubValue` tree, 100-ns .NET `Timestamp`, and composable `Codec[A]` (Call)

Model payloads via a format-neutral `HubValue` ADT with exact signed/unsigned 64-bit integers
(`HubValue.Int64(Long)`, `HubValue.UInt64(Long)` treated as unsigned via `java.lang.Long.compareUnsigned`
/ `toUnsignedString`, portable across JVM, Scala.js, and Scala Native), `FiniteDouble`,
`Chunk[Byte]`, .NET-compatible UTC `Timestamp`, `Vector[HubValue]`, and insertion-ordered
unique-key `HubMap`.

- **100-ns .NET `Timestamp` invariants:** `Timestamp` stores UTC `unixSeconds: Long` and
  `nanoseconds: Int` in `0..999_999_900` restricted to multiples of `100` (100-nanosecond .NET
  ticks, at most 7 fractional digits) within `0001-01-01T00:00:00Z..9999-12-31T23:59:59.9999999Z`.
  `Timestamp.parse` accepts RFC 3339 / ISO-8601 strings with mandatory `Z` or `±HH:MM` offset,
  rejects `> 7` fractional digits with `TimestampRule.TooPrecise`, normalizes to UTC, and formats
  canonically with `Z` and trailing fractional zeros trimmed.

```scala
final case class Codec[A] private (
    encodeFn: (A, ValuePath) => Result[CodecError, HubValue],
    decodeFn: (HubValue, ValuePath) => Result[CodecError, A],
    absentDefault: Option[A] = None,
    hasNoResult: Boolean = false
):
  def encode(value: A, path: ValuePath = ValuePath.Root): Result[CodecError, HubValue]
  def decode(value: HubValue, path: ValuePath = ValuePath.Root): Result[CodecError, A]
  def map[B](from: A => B, to: B => A): Codec[B]
  def parse[B, E](parseFn: A => Result[E, B], toRaw: B => A)(using render: E => String = _.toString): Codec[B]
```

- **Smart constructors:** `Codec.parse` routes raw decoded values through domain smart constructors,
  wrapping failures in `CodecError.Rejected(path, detail, cause)` so decode errors carry exact
  paths like `arguments[0]` or `$.userName`.
- **.NET Web defaults:** `Codec.field` defaults property names via `camelCase`, decodes keys via
  exact match then ASCII case-insensitive fallback, encodes enums as 0-based `Int` ordinals by
  default (`Codec.enumeration`, `Codec.enumNumbers`) with explicit `Codec.enumNames` opt-in,
  Base64 bytes via a pure cross-platform RFC 4648 codec (no `java.util.Base64` needed for portability
  across JS/Native), and UTC ISO-8601 timestamps.
- **Safe JS integers:** `Codec.int64` and `Codec.uint64` reject values outside `-(2^53 - 1)..(2^53 - 1)`
  (and `0..(2^53 - 1)` for unsigned) on both encode and decode; `Codec.int64AsText` and
  `Codec.uint64AsText` opt into full 64-bit decimal-string encoding (while also decoding JSON numbers).

### HUB-1. Typed `HubContract`, `HubBuilder`, addressing, and Kyo `HubRuntime` (Owner)

Separate pure contract/membership/target data from Kyo effectful execution:
- `HubContract` (in `moon-lander-signalr`) holds `HubName`, unique case-sensitive hub methods
  (`HubMethod[A, R]`) and client methods (`ClientMethod[A]`, `ClientCall[A, R]`).
- `HubBuilder` (in `moon-lander-hubs`) binds typed Kyo handlers:
  - `.on(method, policy)(handler: (HubContext, A) => R < (Async & Abort[HubFailure]))`
  - `.onStream(method, policy)(handler: (HubContext, A, R => Unit < (Async & Abort[HubFailure])) => Unit < (Async & Abort[HubFailure]))`
  - `.onConnected(handler: HubContext => Unit < (Async & Abort[HubFailure]))`
  - `.onDisconnected(handler: (HubContext, DisconnectCause) => Unit < Async)`
  - `.build: Result[BindError, Hub]` verifies every declared hub method is bound, rejecting
    missing, duplicate, or undeclared methods.
- `HubFailure` distinguishes `HubError(clientMessage)` (always sent to the client in `Completion.Error`)
  from `Unexpected(detail)` (redacted to generic text when `detailedErrors = false`).
- `Target` is a closed immutable `enum`; `Membership` is a pure immutable structure; `Recorder`
  provides a zero-network unit test `HubContext` capturing `Sent` messages and `GroupChange` events
  and replaying canned `Outcome` / upload streams.
- `HubRuntime` / `HubSession` runs connections in a Kyo `Scope` over in-memory framed text pipes:
  - **Lifecycle guard:** Performs handshake via `ProtocolState.server`, registers connection in
    `Membership`, runs `onConnected` before dispatching calls. `onDisconnected` runs once **if and
    only if `onConnected` completed without failure**, observing active groups before
    `Membership.disconnect`. Handshake failure/timeout or `onConnected` `HubFailure` sends `Close`
    and cleans up `Membership` with zero `onDisconnected` calls.
  - **Ordering & queues:** Executes one connection's calls sequentially by default (`CountLimit`,
    default 1) in arrival order. Hub-to-client sends (`Clients.*` / `SingleClient.*`) enqueue into
    a bounded non-blocking send queue (`CountLimit.defaultOutgoingMessages = 128`) whose overflow
    closes that connection with `DisconnectCause.SlowClient` without blocking other peers.
    `onStream` `emit` uses bounded backpressure so fast producers suspend instead of triggering
    `SlowClient` eviction, and protocol `Completion`/`Ping`/`Close` frames are never dropped by
    broadcast queue saturation.
  - **Upload stream bounds & cleanup:** Bounds open incoming upload streams per connection
    (default 1,024) and buffered items per upload stream (default 64), closing on abuse and
    discarding unread upload queues as soon as the owning invocation completes or cancels.
  - **Keep-alive:** Drives handshake, keep-alive, and peer timeouts via `KeepAliveLoop` and Kyo `Clock`.

### TCK-1. Reusable black-box TCK and property laws (Call)

Ship `moon-lander-signalr-tck` with two abstract `kyo-test` contract traits plus law suites:
- `SignalRProtocolContract`: black-box contract over a `SignalRProtocolDriver` verifying framing
  (batched, split, mid-surrogate-pair chunks, per-message UTF-8 byte limits), `DepthLimit` (64 vs
  65, brackets in strings, 3,000-level serialization), handshake acceptance/refusal/pre-handshake
  close, negotiate v0/v1/redirect/refused and token redaction on both values and parse errors, all
  7 message types, strict unknown/missing/wrong fields, Completion exclusivity, invocation ID
  Unicode scalar boundaries (128/129), same-direction `streamId` vs `started` collision rejection,
  streaming/uploads/cancellation, and Kyo virtual-time keep-alive/timeout boundaries
  (`Clock.withTimeControl`).
- `SignalRHubContract`: black-box contract over a `SignalRHubDriver` verifying `HubContract`
  uniqueness, `HubBuilder` completeness, invalid arguments/unknown method/wrong kind/policy refusal
  keeping connections open, `HubError` vs redacted unexpected errors, all 9 `Target` variants,
  group lifecycle & disconnect cleanup, `SingleClient.invoke` result/error/disconnect, `Recorder`,
  `onConnected` failure / handshake timeout skipping `onDisconnected`, sequential invocation order,
  `onStream` backpressure without `SlowClient` eviction, slow-client eviction on broadcasts without
  delaying healthy peers, unread upload cleanup, and virtual-time session timeouts.
- `kyo-test-prop` law suites (`SignalRLaws` and `CodecLaws` in `moon-lander-signalr`, `HubLaws` in
  `moon-lander-hubs`): chunk-splitting framing
  associativity (including split surrogate pairs), `utf8Length` agreement, `HubMessage` JSON
  round-trip, `DepthLimit`/`SizeLimit`/identifier smart-constructor laws (including token error
  redaction), `HubValue`/100-ns `Timestamp`/`Codec` round-trip/safe-integer/strict-number laws,
  and `Membership` join/leave/disconnect invariants across JVM, Scala.js, and Scala Native.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Hand-rolled RFC 8259 JSON parser could miss edge cases (escapes, surrogate pairs, number syntax) | Enforce strict RFC 8259 grammar tests + `kyo-test-prop` round-trip laws over Unicode, control chars, escapes, and boundary numbers on all 3 targets. |
| `opaque type` secret tokens would leak raw text via erased `toString` | Represent `ConnectionToken` and `AccessToken` as `final class`es overriding `toString`, `equals`, and `hashCode`, and redact parse errors and JSON syntax errors. |
| Deep `HubValue` equality or hashing on JVM/JS/Native could stack-overflow | Keep `HubValue` parsing/serialization strictly iterative; test 3,000-level `toJsonText` across all 3 targets. |
| In-memory Kyo `HubRuntime` does not prove live TCP/WebSocket interoperability with ASP.NET Core | Document partial parity honestly in `PORTING.md`, `openspec/port.yaml`, and `website/docs/journeys/signalr.md`; reserve wire peer matrix for J3.2/J3.3. |
