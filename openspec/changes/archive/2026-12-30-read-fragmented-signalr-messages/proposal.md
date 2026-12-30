# Read Fragmented SignalR Messages on the JVM Client (J3.3, stage A)

## Why

The JVM client of J3.2 cannot hold a connection to an ASP.NET Core hub. ASP.NET Core sends a hub message of a few kilobytes in two WebSocket frames, and the WebSocket of `kyo-http` 1.0.0-RC7 ends the socket on the second one (getkyo/kyo#2302). A trial of 2026-12-30 showed it: against ASP.NET Core 10 and 11 the client completed an invoke and lost its socket on a stream of 200 items and on an echo of 2 kB. A developer who connects the Scala client to a .NET service today gets a "transport lost" close on the first large answer.

This is the first of three stages of J3.3. It fixes the client so that the compatibility suite of stage B has a JVM client that can pass.

## What Changes

```mermaid
journey
    title J3.3 stage A Read a hub message that an ASP.NET Core hub sends in fragments
    section Connect
      j33.fragments Read a hub message that arrives in WebSocket fragments: 5: Developer
      j33.secure Connect the WebSocket with TLS to an https hub URL: 4: Developer, Operator
```

- Change `moon-lander-signalr` (pure, JVM / Scala.js / Scala Native): the RFC 6455 frame codec `wire.WebSocketWire`, with SHA-1 and the accept key, moves here from `moon-lander-signalr-server`, so the client and the listener read and write frames with one codec. The module stays free of I/O and of `kyo-core`.
- Change `moon-lander-signalr-client` (JVM / Scala.js / Scala Native):
  - Add `wire.WireSocket`, a shared source: a client WebSocket over a byte link (`wire.ClientLink`) with the opening handshake (`wire.Upgrade`), text messages in one frame or in fragments, Ping answers, and the close handshake.
  - Replace `KyoHttpTransport` with `KyoNetTransport` on the JVM. `kyo-http` still sends the negotiate request; the WebSocket is `WireSocket` over a `kyo-net` connection, with TLS for an `https` or `wss` URL. **BREAKING** for a program that names `KyoHttpTransport`.
  - The connection core (`HubConnection`) does not change.
- Change `moon-lander-signalr-server`: it imports the codec from its new place. Its behaviour does not change.
- Update `website/docs/journeys/signalr-network.md`, `PORTING.md` and `openspec/port.yaml`.

### Out of Scope

- The compatibility suite with real peers, client upload streams, and the Scala.js transport. They are stages B and C of J3.3 (`openspec/changes/add-signalr-compatibility` on its own branch).
- A client transport on Scala Native. `WireSocket` compiles and runs its tests there, but nothing binds it to a socket.
- A trust store of the program for TLS, client certificates, and an HTTP proxy for the WebSocket.
- A change to `kyo-http`. The defect is reported upstream and nothing here waits for it.
- `conformance/lock.json`, `conformance/reference.json`, `modules/acceptance/src/test/resources/features/tck/`, and `scripts/qualification/`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `signalr-client`: adds fragmented WebSocket messages (R152) and the WebSocket over TLS on the JVM (R154). R136–R143 do not change.

## Tracking

J3.3 ports `openspec/specs/signalr-compatibility` from `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Stage A ports no source requirement: the source client reads fragments through its platform WebSocket, and its specification does not state it. R152 and R154 state what the Scala client now owns. Requirement IDs R145–R151 and R153 belong to stages B and C. Issue: moonrockz/moon-lander-scala#38. The upstream defect is getkyo/kyo#2302; issue #29 (the `kyo-http` client workarounds) closes with this change.

## Impact

- `modules/signalr`: new package `moonrockz.lander.signalr.wire` with `WebSocketWire` and its unit test. No new dependency.
- `modules/signalr-server`: `wire.WebSocketWire` and `Http1.acceptKey` leave; `Http1`, `ConnectionLoop` and the tests import the codec. `WireLaws` stays and still holds the frame laws.
- `modules/signalr-client`: new shared package `moonrockz.lander.signalr.client.wire` (`ClientLink`, `WireEntropy`, `Upgrade`, `HandshakeKey`, `WireSocket`); JVM `KyoNetTransport` replaces `KyoHttpTransport` and `KyoHttpTransportTest`. `build.sbt` adds `kyo("kyo-net")` to the JVM side of `signalrClient` beside `kyo("kyo-http")`.
- `modules/signalr-tck` and `modules/acceptance`: `LiveNetwork` and `SignalRNetworkSteps` name `KyoNetTransport`.
- `scripts/standards/known-flags.txt`: the flag of `KyoHttpTransport` leaves with the file. The new code has no boolean flag.
