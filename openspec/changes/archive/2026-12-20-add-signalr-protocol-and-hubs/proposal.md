# SignalR Hub Protocol, Payload Codecs, and Typed Hubs (J3.1)

## Why

Real-time applications built on Moon-Lander need wire-compatible ASP.NET Core SignalR hub protocol framing, strict payload codecs, and typed server/client hub contracts before network transports and cross-runtime peer matrices land. Delivering a pure protocol core, neutral payload codec layer, typed hub dispatch/membership runtime, reusable black-box TCK, and JVM user-journey suite gives Scala 3 developers an end-to-end real-time hub journey across JVM, Scala.js, and Scala Native without waiting on HTTP/WebSocket transport bindings.

## What Changes

```mermaid
journey
    title J3.1 Speak SignalR JSON protocol and run a typed real-time hub
    section Protocol
      j31.handshake Negotiate and complete the JSON v1 handshake: 5: Developer
      j31.frame Frame, parse, and bound SignalR messages safely: 5: Developer
    section Codecs
      j31.codec Encode and decode typed payloads with smart constructors: 5: Developer
    section Hubs
      j31.hub Bind a typed hub contract and route messages to rooms and users: 5: Developer
      j31.stream Stream items, cancel work, and enforce virtual-time keep-alive: 4: Developer
```

- Add `moon-lander-signalr` (`modules/signalr`, JVM / Scala.js / Scala Native): pure, zero-I/O SignalR Hub Protocol v1 JSON framing (`0x1E` record separator) with cross-chunk surrogate-pair UTF-8 byte accounting, strict iterative depth/size-bounded JSON reader/writer, handshake and negotiate payloads with redacted `ConnectionToken` / `AccessToken` (including parse errors), message ADTs (types 1–7), immutable `ProtocolState` machine, pure `KeepAlive` timer decisions, `HubValue` neutral payload tree (with 100-ns .NET-compatible UTC `Timestamp`), .NET Web-default `Codec[A]` and positional `Arguments[A]`, and typed `HubContract` / `HubMethod` / `ClientMethod` / `ClientCall` descriptors.
- Add `moon-lander-hubs` (`modules/hubs`, JVM / Scala.js / Scala Native): complete `HubBuilder` / `Hub` handler binding with per-method authorization policies, inspectable `Target` addressing, immutable `Membership` tracking, `HubContext` / `CallerClients` / `Clients` / `SingleClient` / `GroupManager`, unit-test `Recorder`, Kyo `Clock` keep-alive loop (`KeepAliveLoop`), and an in-memory Kyo `HubRuntime` / `HubSession` enforcing `onConnected`/`onDisconnected` lifecycle rules, sequential invocation ordering, bounded streaming backpressure, upload stream bounds/cleanup, bounded per-connection outgoing send queues (`CountLimit`, default 128) with slow-client eviction, and virtual-time keep-alive/timeout boundaries.
- Add `moon-lander-signalr-tck` (`modules/signalr-tck`, JVM / Scala.js / Scala Native): public reusable black-box TCK contract suites (`SignalRProtocolContract`, `SignalRHubContract`) paired with module `kyo-test-prop` property laws (`SignalRLaws` and `CodecLaws` in `moon-lander-signalr`, `HubLaws` in `moon-lander-hubs`) covering framing, JSON depth/size bounds, message round-trips, smart constructors, safe-integer/strict-number codecs, hub addressing, and Kyo virtual-time timing boundaries.
- Extend `modules/acceptance` (JVM-only `cucumber-scala`): add `signalr.feature` (outside `features/tck/` and without `@tck`) and `SignalRSteps` covering `@j31.*` and `@R110–R119`.
- Document the journey in `website/docs/journeys/signalr.md`, wire `website/sidebars.ts` and `website/docs/journeys/roadmap.md`, and update `PORTING.md`, `openspec/port.yaml`, and `CONTEXT.md` (qualifying SignalR's **Hub completion** distinctly from `enclosing-host-controls`'s existing **Completion**).

### Out of Scope

- HTTP negotiate endpoint, WebSocket upgrade server, fallback HTTP routing, request admission, and hosted server lifecycle (`signalr-server` — deferred to J3.2).
- Network WebSocket/HTTP SignalR client, redirect following over HTTP, and browser/Node/Native transport drivers (`signalr-client` — deferred to J3.2).
- HTTP bearer/query credential extraction and server authenticator middleware (`signalr-authentication` — deferred to J3.3; core `Identity`, `UserId`, `AccessToken` redaction, and per-method policies ship in J3.1).
- Cross-runtime compatibility runner against real ASP.NET Core .NET 10/11 and `@microsoft/signalr` processes (`signalr-compatibility` — deferred to J3.3).
- MessagePack hub protocol, Server-Sent Events, Long Polling, stateful reconnect (type 8/9), and multi-node backplane scale-out.

## Capabilities

### New Capabilities

- `signalr-protocol`: Pure SignalR Hub Protocol v1 JSON framing, iterative depth/size limits, handshake and negotiate payloads, strict message types (1–7), immutable endpoint state machine, and keep-alive/timeout boundaries.
- `signalr-payload-codecs`: Format-neutral `HubValue` payload tree, .NET Web-default `Codec[A]` and `Arguments[A]` composition, smart-constructor decoding with path-bearing errors, safe JS integers, and strict non-rounding number rules.
- `signalr-hubs`: Typed `HubContract` and complete `HubBuilder` binding, inspectable `Target` addressing, immutable `Membership`, `Recorder`, and in-memory Kyo `HubRuntime` session lifecycle, ordering, and slow-client isolation.

### Modified Capabilities

None.

## Tracking

Wave J3 Slice J3.1 ports core contracts from `moonrockz/moon-lander`
`openspec/specs/signalr-protocol`, `openspec/specs/signalr-payload-codecs`, and
`openspec/specs/signalr-hubs` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`.
Requirement IDs start at `R110` (`R110–R119`) to avoid collisions with parallel J1 Qualification
(`R85–R89`) and Wave J2.3 (`R90–R109`) work.

## Impact

- New cross-compiled sbt modules (JVM, Scala.js, Scala Native; `CrossType.Pure`, `TestCountPlugin` enabled):
  - `signalr` (`moon-lander-signalr`): depends ONLY on `core` (inheriting `kyo-data` and `kyo-prelude`, with NO `kyo-core` and zero I/O or fiber scheduling on its compile classpath).
  - `hubs` (`moon-lander-hubs`): depends on `signalr` and `kyo("kyo-core")`. `Target`, `Membership`, and `BindError` stay pure; `Hub`, `HubContext`, `Recorder`, `KeepAliveLoop`, and `HubRuntime` use explicit Kyo effects (`Async`, `Abort`, `Clock`, `Scope`, `Sync`).
  - `signalrTck` (`moon-lander-signalr-tck`): depends on `signalr`, `hubs`, and `kyo("kyo-test-api")`, with shared `kyo-test-runner` / `kyo-test-prop` test settings.
- Existing JVM-only `acceptance` module adds `signalr.jvm` and `hubs.jvm` dependencies plus `signalr.feature` and `SignalRSteps`.
- `.config/mise/config.toml` adds `signalr*`, `hubs*`, and `signalrTck*` to `test:jvm`, `test:js`, and `test:native`.
- `openspec/port.yaml` updates `signalr-protocol`, `signalr-payload-codecs`, and `signalr-hubs` to `partial` with accurate `modules:` lists (`signalr-payload-codecs` adds `moon-lander-signalr-tck`; `signalr-hubs` adds `moon-lander-signalr` and `moon-lander-signalr-tck`).
- `conformance/lock.json`, `conformance/reference.json`, `modules/acceptance/src/test/resources/features/tck/`, and `scripts/qualification/` remain untouched.
