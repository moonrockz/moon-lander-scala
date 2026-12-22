# SignalR Server, Client, and Authentication over HTTP and WebSocket (J3.2)

## Why

J3.1 delivered the SignalR protocol, payload codecs, and an in-memory Kyo `HubRuntime`, but no program can yet reach a hub over a network: there is no negotiate endpoint, no WebSocket transport, no client, and no way to decide who a connection belongs to. A developer who binds a typed `chat` hub today can only drive it through `FramePipe` in the same process. J3.2 closes that gap so a JVM program serves the hub at `http://127.0.0.1:5000/chat`, a typed Scala client connects with a bearer token and calls it, and an operator drains it gracefully.

## What Changes

```mermaid
journey
    title J3.2 Serve a SignalR hub over HTTP and WebSocket and call it from a typed client
    section Serve
      j32.endpoint Route hub, negotiate, and fallback requests at one endpoint: 5: Developer
      j32.attach Attach WebSocket connections and expire unused negotiations: 5: Developer
      j32.guard Admit, authenticate, and authorize connections with redacted secrets: 5: Developer, Operator
    section Connect
      j32.connect Start a typed client connection with negotiate and handshake: 5: Developer
      j32.call Invoke, stream, cancel, and handle client methods: 5: Developer
    section Operate
      j32.drain Keep connections alive and drain the server gracefully: 4: Operator
```

- Extend `moon-lander-signalr` (pure, JVM / Scala.js / Scala Native) with transport-neutral request values: `HttpRequest`, validated `HttpResponse`, `Route`, the pure `Negotiations` registry, `Credentials` extraction (bearer header before `access_token` query), request-target redaction, and `HubUrl`.
- Extend `moon-lander-hubs` (JVM / Scala.js / Scala Native) with `HubRuntime.drain`, which refuses new connections and invocations, waits for open invocations and their queued messages up to a time limit, and reports a `DrainReport`.
- Add `moon-lander-signalr-server` (`modules/signalr-server`): a transport-agnostic `HubEndpoint` core on JVM / Scala.js / Scala Native that decides every request before any upgrade (routing, negotiate, attach, admission, authentication, hub policy, fallback, drain), plus shared HTTP/1.1 and RFC 6455 WebSocket codecs with a per-connection loop that is testable under virtual time, a JVM network listener (`HubServer`) that runs them over `kyo-net`, and a JVM `moon-lander-hosting` service adapter.
- Add `moon-lander-signalr-client` (`modules/signalr-client`): a typed `HubConnection` core on JVM / Scala.js / Scala Native over a `ClientTransport` port (negotiate, redirects, handshake, invoke / send / stream, client methods, cancellation, keep-alive, close, access-token provider, message limits), with a JVM transport on `kyo-http`.
- Extend `moon-lander-signalr-tck` with `SignalRServerContract`, `SignalRAuthContract`, and `SignalRClientContract`, driven through an in-memory `MemoryNetwork` that connects the client core to the endpoint core without sockets, so the contracts run on all three targets under Kyo virtual time. `SignalRNetworkContract` runs a second time on the JVM through a real loopback `HubServer`.
- Extend `modules/acceptance` (JVM-only `cucumber-scala`) with `signalr_network.feature` and steps that run a real loopback server and client (`@j32.*`, `@R120–R144`), outside `features/tck/` and without `@tck`.
- Add the guide `website/docs/journeys/signalr-network.md`, wire `website/sidebars.ts` and `website/docs/journeys/roadmap.md`, and update `PORTING.md`, `openspec/port.yaml`, and `CONTEXT.md`.

### Out of Scope

- Live compatibility runs against ASP.NET Core, the .NET client, and `@microsoft/signalr` (`signalr-compatibility`, J3.3). J3.2 proves the Scala server against the Scala client only.
- A network listener on Scala.js or Scala Native, and a network client transport on Scala.js or Scala Native. The cores cross-compile and run their contracts there in memory; the socket adapters are JVM only. The `fetch` / `WebSocket` transport of the source "Client targets" requirement moves to J3.3, where the peer matrix runs it in a browser, Node.js, and Bun against a real server.
- TLS termination in the listener. The listener serves plain HTTP; `https` and `wss` are client-side only.
- CORS. The listener answers no preflight request; a page and its hub share one origin, and the admission check sees the `Origin` header.
- MessagePack, Server-Sent Events, Long Polling, stateful reconnect, automatic client reconnect, and multi-node backplanes.
- The MoonBit `moonx` network policy of the source `Server targets` requirement. The Scala listener keeps only its observable rule: a failed bind names the address.

## Capabilities

### New Capabilities

- `signalr-server`: One hub endpoint over HTTP and WebSocket: routing, negotiate, connection attach and expiry, transported session limits, admission, fallback responses, graceful drain, and the JVM network listener.
- `signalr-authentication`: Credentials from the request, an injected authenticator, identity-based hub and method policies, and token redaction in logs, events, and errors.
- `signalr-client`: A typed hub connection: start with negotiate and redirects, invocations and streams, client methods, cancellation, keep-alive, close, access tokens, and message limits.

### Modified Capabilities

- `signalr-hubs`: adds the hosted hub server requirement (R144), which `openspec/port.yaml` left open for J3.2. `HubRuntime.drain` is specified by the graceful drain requirement of `signalr-server`; R117–R119 do not change.

## Tracking

Wave J3 Slice J3.2 ports `openspec/specs/signalr-server`, `openspec/specs/signalr-client`, and `openspec/specs/signalr-authentication` from `moonrockz/moon-lander` at the `PORTING.md` pin `1b9e87dd62a36c3e6bf9245c921b497106ef0ee7`. Requirement IDs are `R120–R144`, continuing after J3.1 (`R110–R119`). The differences from the source are listed in decision PORT-1 of [design.md](design.md). `signalr-compatibility` stays `not-started` for J3.3.

## Impact

- New cross-compiled sbt modules (JVM, Scala.js, Scala Native; `CrossType.Pure` with `.jvm` / `.js` platform sources; `TestCountPlugin` enabled):
  - `signalrServer` (`moon-lander-signalr-server`): depends on `hubs` and `kyo("kyo-core")`. The JVM adds `kyo("kyo-net")` for the listener and `hosting` for the hosted service. The endpoint core, the codecs, and the connection loop are shared sources; the listener, secure entropy, and the hosted service are JVM sources.
  - `signalrClient` (`moon-lander-signalr-client`): depends on `hubs` (for `KeepAliveLoop`) and `kyo("kyo-core")`. The JVM adds `kyo("kyo-http")` for the transport.
- `moon-lander-signalr` stays pure: it still depends only on `core`, with no `kyo-core` and no I/O.
- `moon-lander-signalr-tck` adds dependencies on `signalrServer` and `signalrClient`; its JVM tests also use the test sources of `signalrServer` for the raw socket client.
- `acceptance` adds `signalrServer.jvm` and `signalrClient.jvm`.
- `build.sbt` adds both modules to the root aggregate and to `checkTestCounts`; `.config/mise/config.toml` adds them to `test:jvm`, `test:js`, and `test:native`.
- New external artifacts: `io.getkyo:kyo-net` and `io.getkyo:kyo-http` at the pinned Kyo `1.0.0-RC7`, both added through `kyo(...)`.
- `openspec/port.yaml` moves `signalr-server`, `signalr-client`, and `signalr-authentication` to `partial` with accurate `modules:` lists.
- `conformance/lock.json`, `conformance/reference.json`, `modules/acceptance/src/test/resources/features/tck/`, and `scripts/qualification/` remain untouched.
