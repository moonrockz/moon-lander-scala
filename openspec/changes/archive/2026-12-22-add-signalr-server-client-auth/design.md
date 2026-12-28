# Design

## Context

See [proposal.md](proposal.md) for motivation. This section records only what shapes the approach.

Observed in the repository at `origin/main` (`e00621d`):

- `moon-lander-signalr` is pure (`dependsOn(core)` only) and already holds `EndpointPath`, `ConnectionId`, redacted `ConnectionToken` and `AccessToken`, `Credentials`, `Identity`, `UserId`, `NegotiateResponse`, `NegotiatedConnection`, `ProtocolState` for both roles, `PeerProfile.acceptsCancel`, and pure `KeepAlive`.
- `moon-lander-hubs` exposes `HubRuntime.connect(connectionId, identity): FramePipe` with `sendChunk`, `receiveFrame`, `closeTransport`, and `awaitClosed`. `HubRuntime.stop` closes every session at once; there is no drain.
- A session serves its `protocolFrames` queue before `streamFrames` and `hubSends` (`HubRuntime.pollNext`), and `closeSession` puts the Close message in `protocolFrames`. A Close therefore overtakes stream items that are still queued.
- Method policies (`Identity => Boolean`) and the "not authorized" Completion already exist (R117), and so does the generic text for unexpected handler errors.

Observed in Kyo `1.0.0-RC7` (sources of `kyo-http` and `kyo-net`, and two loopback spikes: on the Windows ARM64 JVM of this host, and on Linux aarch64 under WSL on the same machine):

- `kyo-http`'s server sends `101 Switching Protocols` before the WebSocket handler runs (`UnsafeServerDispatch.dispatchWebSocket` calls `WebSocketCodec.acceptUpgrade` first), its handler type is sealed, and its filters skip WebSocket handlers. A handler cannot answer an upgrade with `400`, `401`, `403`, `404`, or `409`.
- `kyo-net` exposes `Transport.listen(host, port, backlog, config)(Connection => Unit)` with two byte channels per connection. It is the layer `kyo-http` itself is built on. A bind failure is a typed `NetBindException`. `Listener.close()` does not close accepted connections.
- Spike 1: the listener bound `127.0.0.1:0`, served a raw `404` to an upgrade request, and `HttpClient.webSocket` reported it as `HttpProtocolException` with the text `HttpWebSocket upgrade failed: expected 101, got: HTTP/1.1 404 Not Found`.
- Backends: on the JVM the plain `kyo-net` artifact runs the NIO backend on every OS. `io_uring`, `epoll`, and `kqueue` load only when a program adds the native classifier artifact for its platform (for example `linux-aarch64`); `-Dkyo.net.backend` forces one.
- Spike 2 (close behavior; Windows ARM64 NIO, and Linux aarch64 under WSL on NIO, `epoll`, and `io_uring`, with the open-descriptor count of the process as the measure):

  | Close | NIO (Windows, Linux) | `epoll` | `io_uring` |
  | --- | --- | --- | --- |
  | `Connection.close()` after 8 MiB were queued, client reads 700 ms later | all 8,388,608 bytes arrive | all bytes arrive (3 of 3 runs) | 7,340,032 bytes in 1 of 3 runs |
  | `Connection.close()`, client never reads | descriptor still held 300 ms later | still held | still held |
  | `outbound.close()` then `Connection.close()`, client never reads | descriptor released at once | released (3 of 3) | not released (3 of 3) |
  | 8 MiB, then two empty spans with `channelCapacity = 1`, then the hard close | all bytes arrive, descriptor released | same (2 of 2) | not run |
  | 64 KiB, two empty spans, hard close before the client reads | all 65,536 bytes arrive | same | not run |
- `kyo-http`'s client follows redirects, times out after 5 seconds, and bounds a WebSocket frame at 16 MiB by default. On Scala.js it loads Node.js builtins, so it cannot serve a browser client.

The pinned upstream packages (`pkgs/signalr/server`, `pkgs/signalr/client`, `pkgs/hubs/hosting`) keep routing, negotiations, responses, and admission as pure values and put sockets behind them. This design keeps that split.

## Goals / Non-Goals

**Goals:**

- Decide every request before any upgrade, in one place, so the status codes of R122, R126, R132, and R134 are real HTTP responses.
- Prove server, authentication, and client behavior on JVM, Scala.js, and Scala Native without sockets, under Kyo virtual time, and prove on a real loopback socket everything that only a socket can show.
- Keep `moon-lander-signalr` pure and keep each new Kyo dependency in the one module and target that needs it.
- Keep the socket adapters thin enough that a later Scala Native or Scala.js adapter is a new file, not a redesign.

**Non-Goals:**

- A general HTTP server. The listener serves one hub endpoint and an optional full-body fallback, nothing else: no chunked request bodies, no pipelining guarantees beyond sequential keep-alive, no HTTP/2, no TLS, no compression extensions, no CORS preflight handling.
- A network client transport for Scala.js or Scala Native (J3.3).
- Automatic reconnect, client upload streams, and transports other than WebSocket.
- Performance tuning beyond the allocation rules stated per decision.

## Decisions

The worked example is the J3.1 `chat` hub served at `http://127.0.0.1:5000/chat`. Ana's client holds the bearer token `t-ana`.

#### Journey of one connection

```mermaid
sequenceDiagram
    participant C as HubConnection (client core)
    participant T as ClientTransport
    participant L as HubServer (JVM listener)
    participant E as HubEndpoint (server core)
    participant R as HubRuntime
    C->>T: negotiate(http://127.0.0.1:5000/chat/negotiate?negotiateVersion=1, t-ana)
    T->>L: POST /chat/negotiate (Authorization: Bearer)
    L->>E: handle(HttpRequest)
    E->>E: admit, route, authenticate, authorize, new id + token
    E-->>L: Decision.Respond(200 negotiate JSON)
    L-->>T: 200
    C->>T: open(ws://127.0.0.1:5000/chat?id=token)
    T->>L: GET /chat?id=token (Upgrade)
    L->>E: handle(HttpRequest)
    E->>E: admit, route, attach(token) -> Found(ana)
    E-->>L: Decision.Upgrade(session)
    L-->>T: 101 Switching Protocols
    L->>R: session(TextSocket) -> connect(connectionId, identity)
    C->>R: handshake, invocations, streams (hub protocol text)
    Note over E,R: stop: drain(limit) -> Completion, Close, DrainReport
```

The prose below follows this order: architecture, the pure request model, the endpoint core, authentication, drain, the listener, the client, hosting, the TCK, and the differences from the source.

### ARCH-1. Transport-agnostic cores with thin socket adapters, in two new modules (Owner)

Add `moon-lander-signalr-server` and `moon-lander-signalr-client`. Each holds a core that never touches a socket and a small JVM adapter.

| Module (sbt id) | Shared sources (JVM, JS, Native) | JVM sources | New dependency |
| --- | --- | --- | --- |
| `moon-lander-signalr` (`signalr`) | `HttpRequest`, `HttpResponse`, `Route`, `Negotiations`, `Credentials.from`, `Redaction`, `HubUrl` | none | none |
| `moon-lander-hubs` (`hubs`) | `HubRuntime.drain`, `DrainReport` | none | none |
| `moon-lander-signalr-server` (`signalrServer`) | `HubEndpoint`, `ServerOptions`, `Decision`, `TextSocket`, `Entropy`, `ServerEvent`, `BindAddress`, `ServerError`, `wire.Http1`, `wire.WebSocketWire`, `wire.ByteLink`, `wire.ConnectionLoop` | `HubServer`, `SecureEntropy`, `HubHosting` | JVM: `kyo("kyo-net")`, `hosting` |
| `moon-lander-signalr-client` (`signalrClient`) | `HubConnection`, `ClientHandlers`, `ClientOptions`, `ClientTransport`, `ClientError` | `KyoHttpTransport` | JVM: `kyo("kyo-http")` |

- **Why:** the status-code rules of the source specs are decisions about a request value. Putting them in a core that takes `HttpRequest` and returns `Decision` makes them testable on every target and independent of the socket library.
- **Why two modules instead of growing `moon-lander-signalr` (as `openspec/port.yaml` first listed):** the pure module must not gain `kyo-core`, `kyo-net`, or `kyo-http`, and a client must not pull the listener.
- **Platform dependencies:** `hosting` and `kyo-net` are added with `.jvmConfigure` / `.jvmSettings`, so the Scala.js and Scala Native builds of `signalrServer` do not pull configuration and JSON-schema modules they do not use.
- **Alternative considered:** one `moon-lander-signalr-net` module for both sides. Rejected: a client would link server code paths and the JVM server would pull `kyo-http`.

### NET-1. The JVM listener owns a minimal HTTP/1.1 and RFC 6455 codec over `kyo-net` (Owner)

Write a strict HTTP/1.1 request-head parser, a response encoder, a WebSocket frame codec, and the per-connection loop as shared sources (`wire` package), and drive them from a `kyo-net` listener in JVM sources.

- **Why not `kyo-http`'s `HttpServer`:** it upgrades before any handler runs (see Context), so eight scenarios of R122, R126, R132, and R134 could only be imitated with a WebSocket close code after `101`. That also lets an unauthenticated peer complete an upgrade. Its router and body handling would additionally hide the R128 and R130 behaviors (`Content-Length` ownership, `HEAD`, slow clients) behind code this repository cannot test.
- **Why `kyo-net`:** it is the Kyo-native socket layer, already cross-published for JVM, Scala.js (Node), and Scala Native, and it hands each connection over as two byte channels, which maps directly onto Kyo fibers. Both spikes ran it on Windows and on Linux.
- **Why shared codecs and a shared loop:** parsers and frame codecs are law-testable (`kyo-test-prop`: frame round-trips, split-anywhere decoding, masking involution) on all three targets, and the loop's timeouts are testable under virtual time (SRV-2), even though only the JVM binds a socket in this slice.
- **Upstream:** reported to Kyo as [getkyo/kyo#2297](https://github.com/getkyo/kyo/issues/2297). If `kyo-http` gains a way to refuse an upgrade before `101`, the listener can move onto it behind `HubServer` without a change to `HubEndpoint`, the contracts, or a program.
- **Alternatives considered:** Netty, Undertow, or Jetty (rejected: large non-Kyo dependencies with their own threading); JDK `AsynchronousServerSocketChannel` (rejected: more bridging code, JVM-only forever); accept the `kyo-http` limitation and document a divergence (rejected: weakens the authentication contract).
- **Strictness:** the parser accepts origin-form targets, `HTTP/1.1` and `HTTP/1.0`, a bounded head (default 16 KiB), and a body only with a single valid `Content-Length` up to a bound (default 64 KiB). It rejects `Transfer-Encoding`, obsolete line folding, bare line feeds, conflicting `Content-Length` values, and control characters with `400`, and a `Content-Length` beyond the bound with `413`, then closes the connection. This keeps request smuggling out by refusing every ambiguous form rather than interpreting it.
- **Request bodies:** the loop reads a body to keep the connection in step and discards it. No handler sees a body: negotiate needs none, and the fallback gets the method, the path, the query, and the headers, as in the source.
- **`CONNECT`:** its target is authority-form, which the request model does not hold. The loop answers a `CONNECT` request line with `405` and closes, before a request value exists and so before the admission check. `HubEndpoint.handle` checks `Connect` first and gives the same `405`, so R126 and R127 hold in the same way in memory and on the wire.
- **A request that does not parse** (a target that is not origin-form, an invalid header) gets `400` from the loop and never reaches `handle`.

### NET-2. One client transport in this slice: `kyo-http` on the JVM (Owner)

- **JVM (`KyoHttpTransport`):** `HttpClient` for the negotiate `POST` and `HttpClient.webSocket(url, headers)` for the socket. It permits the bearer header on the upgrade (R142).
- **Scala.js and Scala Native:** no transport in this slice; the core and its contracts run there over `MemoryNetwork`, and a program can supply its own `ClientTransport`. A `fetch` / `WebSocket` transport moves to J3.3, where the peer matrix runs it against real hosts instead of doubles.
- **`kyo-http` settings the transport fixes:** `followRedirects = false` (a redirect is a negotiate result of R137, not an HTTP redirect, and following one would resend the bearer header to another host); the request timeout is set above `ClientOptions.handshakeTimeout`, so the core's clock decides every start step (CLI-1); the WebSocket frame bound stays at the `kyo-http` default of 16 MiB and is the "bound of its transport" of R143.
- **`open` over a loan-style API:** `HttpClient.webSocket(...)(f)` holds the socket only while `f` runs. `open` forks a scope-bound fiber that runs it; `f` completes a promise with a channel-backed `ClientSocket` and then bridges until either side closes. A failure before `f` starts completes the promise with a `TransportFailure`.
- **Refused upgrade:** `kyo-http` reports a non-`101` response only as text. The transport reads the status from `expected 101, got: HTTP/1.1 <status>` and gives `Rejected(Some(status))`, or `Rejected(None)` when the text does not match. One `KyoHttpTransportTest` case pins that text, so a Kyo upgrade that changes it fails a test instead of silently losing the status.
- **Alternative considered:** `java.net.http` on the JVM (rejected: callback bridging that `kyo-http` already provides, and no path to Native).

### REQ-1. Pure request, response, and route values in `moon-lander-signalr` (Call)

```scala
enum HttpMethod derives CanEqual:
  case Get, Head, Post, Put, Patch, Delete, Options, Connect, Trace
  case Other(token: String)

enum HttpRequestError derives CanEqual:
  case TargetNotOriginForm                 // does not start with '/'
  case InvalidHeaderName(name: String)
  case InvalidHeaderValue(name: String)

/** Parsed request head. Header names are lower case; a repeated name holds its values joined by ",", as in the source. */
final case class HttpRequest private (
    method: HttpMethod,
    path: String,                     // as sent, NOT percent-decoded; starts with '/'
    query: Vector[(String, String)],  // keys and values percent-decoded, in order
    headers: Vector[(String, String)]
) derives CanEqual:
  def header(name: String): Option[String]
  def queryValue(name: String): Option[String]   // first value of an exact, case-sensitive key
  def isWebSocketUpgrade: Boolean                // GET, Upgrade: websocket, Connection: upgrade, version 13, a key
  def redactedTarget: String

object HttpRequest:
  def parse(method: HttpMethod, target: String, headers: Vector[(String, String)] = Vector.empty)
      : Result[HttpRequestError, HttpRequest]

enum HttpResponseError derives CanEqual:
  case InvalidStatus(status: Int)
  case BodyNotAllowed(status: Int)
  case InvalidHeaderName(name: String)
  case InvalidHeaderValue(name: String)
  case ReservedHeader(name: String)   // connection, content-length, host, keep-alive, transfer-encoding, upgrade
  case DuplicateHeader(name: String)

final case class HttpResponse private (status: Int, headers: Vector[(String, String)], body: Chunk[Byte])
object HttpResponse:
  def make(status: Int, headers: Vector[(String, String)] = Vector.empty, body: Chunk[Byte] = Chunk.empty)
      : Result[HttpResponseError, HttpResponse]

enum Route derives CanEqual:
  case Negotiate(version: NegotiateVersion)
  case Connect(id: Option[String])
  case Other                          // not a hub path: fallback or 404
  case MethodNotAllowed               // the negotiate URL with a method other than POST

object Route:
  def of(endpoint: EndpointPath, request: HttpRequest): Route
```

- `Route.of` follows the source `route` function: the raw path is compared with the endpoint path and its negotiate URL; any method at the endpoint path is `Connect`; `negotiateVersion` is version 1 only for decimal digits that are not all zero, and version 0 otherwise.
- The path stays raw so that `/%63hat` is another path (R120) and a fallback sees exactly what the client sent. Query keys and values are decoded as in the source: `+` is a space, a text that does not percent-decode is kept as it is, and the first value of a key wins. Decoding therefore never fails.
- **Names:** `HttpRequest` and `HttpResponse` are the names a Scala developer expects; the source calls the second one `HttpReply`. `kyo-http` also has `kyo.HttpRequest`, `kyo.HttpResponse`, and `kyo.HttpMethod`. These values live in the `moon-lander-signalr` package and do not depend on `kyo-http`, so the names meet only in a file that imports both, which in this slice is `KyoHttpTransport`; it refers to the `kyo-http` types by qualified name.
- `HttpRequest.parse` is the single place where repeated headers are joined, so a request built by a test equals the one the listener builds (R126).
- `toString` of a request uses `redactedTarget` and shows the `authorization` header value as `[REDACTED]`. `toString` of a response shows the status and the body length only, because a negotiate response body holds a connection token (R135).

`Negotiations` is the pure registry behind R122 and R123:

```scala
enum Lookup derives CanEqual:
  case Found(connection: NegotiatedConnection, identity: Identity)
  case NotFound
  case InUse

final case class Negotiations private (/* pending and attached entries, timeout */):
  def add(connection: NegotiatedConnection, identity: Identity, nowMillis: Long): Negotiations
  def attach(id: String, nowMillis: Long): (Negotiations, Lookup)  // by token for v1, by connection ID for v0
  def expire(nowMillis: Long): Negotiations                        // pending entries with now - addedAt >= timeout
  def release(connectionId: ConnectionId): Negotiations            // its WebSocket ended: the entry is removed
  def pending: Int
```

A pending entry at exactly `addedAt + timeout` is expired; one millisecond earlier it attaches. An attached entry answers `InUse` until `release` removes it; afterwards its token answers `NotFound`.

`Redaction` and `HubUrl`:

```scala
object Redaction:
  val Mask = "[REDACTED]"
  def target(target: String): String                     // by key
  def text(text: String, secrets: Iterable[String]): String  // by value; empty secrets are skipped
  def secretsOf(request: HttpRequest): Vector[String]    // bearer token, every `id` and `access_token` value

final case class HubUrl private (secure: Boolean, host: String, port: Option[Int], path: String, query: Vector[(String, String)])
object HubUrl:
  def parse(text: String): Result[HubUrlError, HubUrl]   // http, https, ws, wss; no fragment, no user information
```

- **Redaction by key (`target`, `HubUrl.toString`, `HubUrlError`):** a query value is masked when its percent-decoded key equals `id` or `access_token` ignoring letter case. Every occurrence is masked, not only the first. The match is wider than `queryValue` on purpose: a key the server ignores can still hold a secret the client meant to send.
- **Redaction by value (`text`):** every reason, failure text, and event text has each secret of its request or connection replaced, in raw and in percent-encoded form. The server uses it for admission, authenticator, and fallback reasons; the client uses it for every `TransportFailure` text, with the access token and the connection token as secrets.
- `HubUrl` renders the negotiate URL (`…/negotiate?negotiateVersion=1`, keeping the query) and the WebSocket URL (`ws` or `wss`, plus `id` and optionally `access_token`).
- **Performance:** these are small immutable values built once per request. `Route.of` compares the path against two precomputed strings with no allocation on a match.

### SRV-1. `HubEndpoint`: one decision per request (Call)

```scala
enum Decision:
  case Respond(response: HttpResponse)
  case Upgrade(session: TextSocket => Unit < Async)

enum SocketEvent derives CanEqual:
  case Text(text: String)
  case Binary
  case Closed(code: Int, reason: String)

/** Server-side port to one upgraded WebSocket. */
trait TextSocket:
  def receive: SocketEvent < Async
  def send(text: String): Boolean < Async     // false once the socket is closed
  def close(code: Int, reason: String): Unit < Async

final class HubEndpoint:
  def handle(request: HttpRequest): Decision < Async
  def runtime: HubRuntime                      // `clients` and `groups` for sends from outside handlers
  def stop(drainLimit: TimeLimit): DrainReport < Async

object HubEndpoint:
  def start(hub: Hub, options: ServerOptions, entropy: Entropy): HubEndpoint < (Scope & Async)
```

`handle` applies a fixed order, and each step can end the request:

1. `CONNECT` (`405`, R127).
2. Admission check (`403`, R126).
3. `Route.of`. `Other` with no fallback is `404`; `MethodNotAllowed` is `405`.
4. Transport request: require `isWebSocketUpgrade` (`400`, R122) before any credential is read.
5. Draining (`503`, R125) for everything the server serves otherwise: negotiate requests, WebSocket upgrades, and fallback requests. Steps 3 and 4 come first, as in the source, so a drain does not change a `404`, `405`, or `400`.
6. `Other` with a fallback: call it, or `500` when it fails (R127).
7. For negotiate and for a transport request with no `id`: credentials (`401` for invalid token text), authenticator (`401`, or `500` when it fails), hub policy (`403`).
8. Negotiate: expire, draw identifiers, `add`, reply `200`.
9. Transport: expire, `attach` (`404`, `409`), then `Decision.Upgrade`.

The upgraded `session` connects a `FramePipe` and runs two fibers, socket to pipe and pipe to socket, until either side ends; it then releases the negotiation entry and closes the socket. A `Binary` event closes the session with a protocol error. Expiry is evaluated against `Clock.now` on each negotiate and attach, so no background timer exists and virtual time controls it exactly.

```scala
enum Admission derives CanEqual:
  case Admit
  case Deny(reason: String)

enum ServerEvent derives CanEqual:
  case Responded(method: HttpMethod, target: String, status: Int)          // target is redacted
  case Upgraded(target: String, connectionId: ConnectionId)
  case Refused(target: String, status: Int, reason: String)              // admission, authenticator, hub policy
  case FallbackFailed(target: String, reason: String)
  case BindFailed(address: BindAddress, detail: String)                  // from the hosted service (HOST-1)

final case class ServerOptions(
    endpoint: EndpointPath,
    hub: HubOptions = HubOptions.Default,
    negotiateTimeout: TimeLimit = SignalRTimeDefaults.NegotiateTimeout,   // 15 seconds
    closeGrace: TimeLimit = SignalRTimeDefaults.CloseGrace,               // 5 seconds
    authenticate: Option[Authenticator] = None,
    authorize: Identity => Boolean = _ => true,
    admit: HttpRequest => Admission = _ => Admission.Admit,
    fallback: Option[HttpRequest => HttpResponse < (Async & Abort[Throwable])] = None,
    onEvent: ServerEvent => Unit < Sync = _ => ()
)
```

Every `reason` passes through `Redaction.text` with `Redaction.secretsOf(request)` before it reaches `onEvent`; no reason is written to a response body (R126, R127, R135). A failing `onEvent` is contained and never changes a response.

`Entropy` is the random source of R121:

```scala
trait Entropy:
  def bytes(count: Int): Chunk[Byte] < Sync
object Entropy:
  def fixed(blocks: Chunk[Byte]*): Entropy    // returns the blocks in order; for tests

// JVM sources, a separate object because a companion cannot span source roots
object SecureEntropy extends Entropy          // java.security.SecureRandom
```

An identifier is 16 random bytes rendered as unpadded base64url (22 characters). The endpoint draws the connection ID and the token separately and redraws the token while it equals the ID.

- **Alternative considered:** a background sweeper fiber for expiry. Rejected: it adds a scope-bound fiber and a second clock path for no observable difference.
- **Alternative considered:** a limit on pending negotiations with `503` beyond it. Rejected: the source has none, and a small limit lets an unauthenticated peer lock every other client out of negotiate for one timeout. The registry is bounded by the request rate times the 15-second timeout; see Risks.

### AUTH-1. Authenticator and identity binding (Call)

```scala
final case class AuthRefused(reason: String) derives CanEqual
type Authenticator = Credentials => Identity < (Async & Abort[AuthRefused])

object Credentials:
  def from(request: HttpRequest): Result[IdentifierError, Credentials]   // bearer header first, then access_token
```

- The authenticator runs at negotiate and at a WebSocket upgrade with no `id`. The identity it gives is stored with the negotiated connection and reused at attach, so the token is presented once (R132).
- A token text that `AccessToken.parse` rejects gives `401` without calling the authenticator. A refusal gives `401`. An unexpected authenticator failure gives `500` with a redacted `Refused` event.
- `AccessToken.expose` is called in exactly one place per side: where the server hands credentials to the authenticator, and where a transport writes the header or query value.

### DRAIN-1. `HubRuntime.drain` (Call)

```scala
final case class DrainReport(connections: Int, cancelled: Int) derives CanEqual

// HubRuntime
def drain(limit: TimeLimit): DrainReport < Async
```

- **Open invocation:** an Invocation or StreamInvocation that a session accepted and whose handler has not finished, with or without an invocation ID, running or still queued behind the sequential worker. `activeInvocationsRef` omits queued and ID-less calls, so each session gains one counter that rises when a call is accepted and falls when its handler ends and its last message is queued.
- **Steps:** set the draining flag; from then on `connect` closes a new pipe with `ServerStopped`, and a new invocation completes with a "server is stopping" error without running its handler. Wait on `Clock` until every session has no open invocation and empty `streamFrames` and `hubSends` queues, or until the limit. At the limit, interrupt the remaining handlers and count them as `cancelled`. Then close every session with `Close(allowReconnect = true)` and count them as `connections`.
- **Order (R125):** because the wait includes the outbound queues, the Close of a drain that ends before the limit is queued after every stream item and Completion. At the limit the Close keeps the existing rule and passes queued stream items, which belong to cancelled invocations.
- **`HubRuntime.stop`** keeps its meaning (close now).
- **`HubEndpoint.stop`** sets its own draining flag first so step 5 of SRV-1 answers `503` for the whole drain, runs `runtime.drain`, and then waits for each session bridge to write its last messages and close its socket, for at most `closeGrace`; a socket that has not ended by then is closed without waiting.

### SRV-2. The JVM listener `HubServer` and the shared connection loop (Call)

```scala
final case class BindAddress private (host: String, port: Int)   // parse("127.0.0.1:5000"); port 0 asks the OS
enum ServerError derives CanEqual:
  case BindFailed(address: BindAddress, detail: String)
  case UnsupportedBackend(detail: String)   // a kyo-net backend other than NIO that the program did not force

final case class ListenerOptions(
    maxConnections: CountLimit = CountLimit.DefaultConnections,           // 1000
    maxRequestHead: SizeLimit = SizeLimit.DefaultRequestHead,             // 16 KiB
    maxRequestBody: SizeLimit = SizeLimit.DefaultRequestBody,             // 64 KiB
    maxWebSocketMessage: SizeLimit = SizeLimit.DefaultWebSocketMessage    // 1 MiB
)

final class HubServer:
  def address: BindAddress          // the bound address, with the real port
  def endpoint: HubEndpoint
  def stop(drainLimit: TimeLimit): DrainReport < Async

object HubServer:
  def bind(address: BindAddress, hub: Hub, options: ServerOptions, listener: ListenerOptions = ListenerOptions())
      : HubServer < (Scope & Async & Abort[ServerError])
```

The per-connection logic is a shared source that sees a connection only as a byte port:

```scala
/** One accepted connection, as bytes. */
trait ByteLink:
  def take: Maybe[Chunk[Byte]] < Async          // Absent at end of input
  def put(bytes: Chunk[Byte]): Boolean < Async  // returns when the link took the slice; false once closed
  def flushed: Boolean < Async                  // returns when every byte put so far was handed to the OS; false once closed
  def close: Unit < Async                       // ends the link now; bytes not yet handed to the OS are dropped

object ConnectionLoop:
  def run(link: ByteLink, endpoint: HubEndpoint, options: ListenerOptions, handshakeTimeout: TimeLimit): Unit < Async
```

`ConnectionLoop.run` reads bytes, feeds `wire.Http1`, calls `endpoint.handle`, and either writes the response in 64 KiB slices (and loops for keep-alive) or writes `101` and runs `wire.WebSocketWire` as a `TextSocket`. `HubServer` only binds, counts connections, and adapts a `kyo-net` `Connection` to `ByteLink`. `BindAddress` and `ServerError` are shared sources, because `ServerEvent` names them.

- **Slow clients (R130):** waiting for one complete request (from the accept or from the end of the previous response), each `put` of a response slice, each `put` of a WebSocket frame after the `101`, and every `flushed` run under the handshake timeout on `Clock`; a timeout calls `close`. An idle keep-alive connection is closed by the same rule, and a WebSocket client that stops reading loses its connection instead of holding a fiber and a place. Because the loop is a shared source over a port, `ConnectionLoopTest` proves the timeouts one millisecond before and at the limit under `Clock.withTimeControl` on all three targets, with an in-memory link whose reader can stall. `HubServerTest` adds socket cases that assert outcomes, not durations.
- **One close, after a confirmed write:** the loop never leaves a socket to a close it cannot observe. To end a connection after a response it awaits `flushed` and then calls `close`; on a timeout it calls `close` alone. On `kyo-net`, `close` is `outbound.close()` followed by `Connection.close()`, which releases the descriptor at once. `flushed` puts two empty spans: with `channelCapacity = 1` the write pump takes the next span only after it wrote the previous one in full, so the second put returns only when every response byte is with the OS (spike 2, last two rows). `Connection.close()` alone is not used: it keeps the descriptor of a client that never reads until that client resets.
- **Supported backends:** NIO, which the plain `kyo-net` artifact selects on every JVM OS, is the backend this slice supports and tests. `epoll` passed spike 2 and is expected to work but has no test in this slice. `io_uring` is not supported: in spike 2 it kept the descriptor of a stalled client after the hard close and once lost the tail of a response. A classifier artifact can also arrive through another dependency and select `io_uring` without a word, so `HubServer.bind` refuses to run on a backend it cannot vouch for: it fails with `ServerError.UnsupportedBackend` unless the selected transport is the NIO transport or the program forced `-Dkyo.net.backend=nio` or `epoll`. `kyo-net` has no public way to ask which backend runs, so the check is a pure function of the transport class name and the forced property; one test pins the class name of the NIO transport, so a Kyo upgrade that renames it fails that test instead of refusing every bind in production.
- **Upstream:** the close differences are reported to Kyo as [getkyo/kyo#2298](https://github.com/getkyo/kyo/issues/2298). A public abortive close and a flush signal there would replace the two empty spans and the backend check.
- **Buffered response bytes:** with `channelCapacity = 1`, at most about two 64 KiB slices plus the OS socket buffer are held for a client that does not read.
- **Clock and fibers:** `kyo-net` calls the accept handler outside any effect context. `HubServer.bind` captures the ambient `Clock` and starts each connection fiber with it, so the timeouts of a server bound inside `Clock.withTimeControl` follow that clock.
- **Connection limit:** an atomic counter; a connection beyond the limit is closed at accept with no response. A connection gives its place back just before its `close` call, whatever way the loop ends, so a client that sees a connection end always finds the place free.
- **Accepted connections and scope end:** `Listener.close()` leaves accepted connections open. `HubServer` keeps the open links in a set and closes each one when its scope ends (R129).
- **Unread input at a close:** when the listener closes a connection that still has unread client bytes (for example after a `400`), the OS can reset the connection and the client can lose the end of the response. The listener does not linger; the guide states the limit.
- **Client half-close:** `kyo-net` tears a connection down when the peer sends FIN. A client that shuts its output down before it reads the response can lose that response. Test clients keep their output open; the guide states the limit.
- **WebSocket rules (R129):** client frames must be masked; fragments are joined up to `maxWebSocketMessage`, which must exceed the hub message size limit so that the hub framing, not the listener, reports a hub message that is too large (R124) and one WebSocket message can carry several hub messages; a message over the bound closes with `1009`; Ping is answered with Pong; Close is echoed; reserved bits, unknown opcodes, oversized control frames, and invalid UTF-8 close the socket with `1002` or `1007`.
- **Unsafe boundary:** `kyo-net` is an `AllowUnsafe` API. The import is confined to `HubServer`'s JVM source; the cores, the codecs, and the loop stay safe.
- **Performance:** frame decode works on the received bytes and unmasks into one array per message; a text frame is decoded to `String` once. Responses are encoded to one head `Chunk` plus body slices without copying the body.

### CLI-1. `HubConnection` and typed failures (Call)

```scala
enum ClientError derives CanEqual:
  case NegotiateFailed(detail: String)
  case TooManyRedirects(limit: Int)
  case WebSocketFailed(status: Option[Int], detail: String)
  case HandshakeFailed(detail: String)
  case HubError(message: String)
  case DecodeFailed(error: CodecError)
  case Disconnected(info: CloseInfo)
  case Protocol(error: ProtocolError)

enum CloseCause derives CanEqual:
  case Stopped, ServerClosed, TimedOut
  case TransportLost(detail: String)
  case ProtocolViolation(detail: String)

final case class CloseInfo(cause: CloseCause, error: Option[String], allowReconnect: Boolean) derives CanEqual

final case class ClientOptions(
    skipNegotiation: Boolean = false,
    accessToken: Option[() => Option[AccessToken] < Async] = None,
    server: PeerProfile = PeerProfile.MoonLander,
    keepAliveInterval: TimeLimit = SignalRTimeDefaults.KeepAlive,
    serverTimeout: TimeLimit = SignalRTimeDefaults.ClientTimeout,
    handshakeTimeout: TimeLimit = SignalRTimeDefaults.HandshakeTimeout,
    maxMessageDepth: DepthLimit = DepthLimit.DefaultMessageDepth,
    maxMessageSize: Option[SizeLimit] = None,
    onUnhandled: MethodName => Unit < Sync = _ => ()
)

/** Immutable handler set, complete before the connection starts, so no early server call is missed. */
final class ClientHandlers:
  def on[A](method: ClientMethod[A])(handler: A => Unit < Async): ClientHandlers
  def onCall[A, R](call: ClientCall[A, R])(handler: A => R < (Async & Abort[String])): ClientHandlers

enum TransportFailure derives CanEqual:
  case Unreachable(detail: String)            // no response: refused connection, DNS, TLS
  case Rejected(status: Option[Int])          // an HTTP response that is not 200 (negotiate) or 101 (WebSocket)
  case Malformed(detail: String)              // a response that is not usable

/** The body is parsed by the core under its depth limit. `toString` shows the status and the body length only (R135). */
final class NegotiateHttpResponse(val status: Int, val body: String)

enum ClientSocketEvent derives CanEqual:
  case Text(text: String)
  case Closed(code: Option[Int])              // None: the socket ended with no close frame

trait ClientSocket:
  def receive: ClientSocketEvent < Async
  def send(text: String): Boolean < Async     // false once closed
  def close: Unit < Async

trait ClientTransport:
  def headerAuthorization: Boolean            // false: the core puts the token in `access_token`
  def negotiate(url: HubUrl, bearer: Option[AccessToken]): NegotiateHttpResponse < (Async & Abort[TransportFailure])
  def open(url: HubUrl, bearer: Option[AccessToken]): ClientSocket < (Scope & Async & Abort[TransportFailure])

final class HubConnection:
  def connectionId: Option[ConnectionId]
  def invoke[A, R](method: HubMethod[A, R], arguments: A): R < (Async & Abort[ClientError])
  def send[A, R](method: HubMethod[A, R], arguments: A): Unit < (Async & Abort[ClientError])
  def stream[A, R](method: HubMethod[A, R], arguments: A): Stream[R, Async & Abort[ClientError]]
  def stop: Unit < Async
  def closed: CloseInfo < Async

object HubConnection:
  def connect(url: HubUrl, handlers: ClientHandlers = ClientHandlers.empty, options: ClientOptions = ClientOptions())(
      using transport: ClientTransport
  ): HubConnection < (Scope & Async & Abort[ClientError])
```

- One receive fiber owns the `ProtocolState` (client role) and a map from invocation ID to a pending promise or stream channel. Calls go through `ProtocolState.call`, so the protocol rules of R110–R114 are reused, not rewritten.
- **Start steps and time (R136):** each negotiate request, and the WebSocket open together with the handshake response, run under `options.handshakeTimeout` on `Clock`. A step that passes it fails as `NegotiateFailed`, `WebSocketFailed`, or `HandshakeFailed` with a "timed out" detail. The transport has no clock of its own that fires earlier (NET-2).
- **Transport values are typed, not text:** the transport takes a `HubUrl`, so a raw URL with a token never exists as a `String` outside the transport's own request call. The core turns a `TransportFailure` into a `ClientError` and passes every `detail` through `Redaction.text` with the access token and the connection token (R135).
- **Cancellation (R140):** `invoke` and `stream` register cleanup that runs when the calling fiber is interrupted before completion. Cleanup removes the pending entry and sends `CancelInvocation` when `options.server.acceptsCancel(kind)` holds.
- **Close (R141):** every way a connection ends resolves `closed` exactly once and fails each pending entry with `Disconnected(info)`. Leaving the `Scope` stops the connection.
- **Ergonomics:** handlers are given once as a value instead of registered on a live connection, which removes the "invocation arrived before `on`" race (R139, "Message at connect") and keeps the connection immutable from the caller's view.

### CLI-2. Reuse `KeepAliveLoop` from `moon-lander-hubs` (Call)

The client depends on `hubs` for `KeepAliveLoop` and `KeepAliveSignal` (both public) instead of copying them. The loop holds the hard-won Scala.js virtual-time behavior (`interruptAwait` before re-arming) from J3.1.

- **Alternative considered:** move the loop into a third shared module. Rejected for this slice: a module for two files, and no browser bundle exists yet whose size the dependency could hurt. J3.3 measures a linked client bundle when it adds the Scala.js transport and revisits this.

### HOST-1. Hosted hub service (Call)

`HubHosting.service(name, address, hub, options, drainLimit)` (JVM sources) returns a `moon-lander-hosting` `Service[S]` whose start hook binds the `HubServer` inside the run scope and whose stop hook calls `stop(drainLimit)` and logs the `DrainReport` (R144). A bind failure fails the start hook, so the host reports its existing `Fault.Hook(name, Phase.Start)`, which names the service. That fault has no place for an address and this slice does not change `moon-lander-hosting`, so the service first gives `ServerEvent.BindFailed(address, detail)` to `options.onEvent`. It follows the scoped-hook pattern of `EventServices` in `moon-lander-eventing`.

### TCK-1. Contracts, the fixture, and where each requirement is proven (Owner)

`moon-lander-signalr-tck` gains three contracts and one fixture type with two implementations:

```scala
enum Exchange:
  case Responded(status: Int, headers: Vector[(String, String)], body: Chunk[Byte])
  case Upgraded(socket: ClientSocket)

/** One served hub: a typed client path and a raw path for requests a typed client never sends. */
trait Served:
  def endpoint: HubEndpoint
  def url: HubUrl
  def transport: ClientTransport
  def exchange(request: HttpRequest, body: Chunk[Byte] = Chunk.empty): Exchange < (Scope & Async)

trait NetworkFixture:
  def serve(hub: Hub, options: ServerOptions, entropy: Entropy): Served < (Scope & Async)

object MemoryNetwork extends NetworkFixture   // shared sources: `exchange` calls `endpoint.handle`
// JVM test sources of the TCK: LiveNetwork binds a HubServer; `exchange` writes the request to a socket
```

`exchange` is what lets a contract send `POST /news/negotiate`, a `CONNECT`, a denied `Origin`, or an upgrade with an unknown token through either implementation. It takes a request value, which already holds repeated headers joined, so two header lines of one name are sent only by `HubServerTest`. `LiveNetwork` reuses the raw socket client of `HubServerTest` through a `test->test` dependency of `signalrTck` (JVM) on `signalrServer` (JVM).

| Contract | Runs on | Clock |
| --- | --- | --- |
| `SignalRServerContract` (R120–R127; R128 is proven by `RequestTest`, `RequestLaws`, and the `HEAD` cases of the listener tests) | `MemoryNetwork`, three targets | `Clock.withTimeControl` for R123–R125 |
| `SignalRAuthContract` (R131–R135) | `MemoryNetwork`, three targets | none |
| `SignalRClientContract` (R136–R143) | `MemoryNetwork` and a scripted `ClientTransport`, three targets | `Clock.withTimeControl` for R136 and R141 |
| `SignalRNetworkContract` | any `NetworkFixture`: `MemoryNetwork` on three targets, `LiveNetwork` on the JVM | none; no case of it depends on time |

Evidence per requirement. "Memory" is a contract over `MemoryNetwork` or a pure test on three targets. "Wire" is a real loopback socket on the JVM.

| Requirement | Memory | Wire |
| --- | --- | --- |
| R120 routing | all scenarios | `404`, `405`, and `/%63hat` through `LiveNetwork.exchange` |
| R121 negotiate | all scenarios, fixed entropy | version 1 and version 0 responses; two `SecureEntropy` negotiations differ |
| R122 attach | all scenarios | `400`, `404`, `409` as responses with no `101`; attach by token |
| R123 expiry | both boundary scenarios | none: expiry is decided inside `handle` against `Clock`; a socket adds no rule |
| R124 session limits | all scenarios | size cases only (see R129); the timers are memory-only |
| R125 drain | all scenarios | `503` while a gated invocation is open, then Completion and Close; no time assertion |
| R126 admission | all scenarios | `403` with no `101` through `LiveNetwork.exchange`; two `Origin` header lines arrive as one joined value in `HubServerTest`, because a request value already holds the joined form |
| R127 fallback | all scenarios | page and hub at one address; `CONNECT` request line gets `405` |
| R128 response value | pure tests | `HEAD` then `GET` on one connection |
| R129 listener | `WireLaws`, `ConnectionLoopTest` over an in-memory link | every scenario in `HubServerTest` |
| R130 slow clients | every timeout one millisecond before and at the limit in `ConnectionLoopTest` | outcomes in `HubServerTest` on NIO; on Linux also the open-descriptor count of the process while the client stays silent, read inside a bounded retry window because the count is process-wide |
| R131 credentials | all scenarios | bearer header and `access_token` query |
| R132 authenticator | all scenarios | `401` with no `101`; identity bound at negotiate |
| R133 user addressing | all scenarios | acceptance feature |
| R134 policies | all scenarios | `403` with no `101` |
| R135 redaction | all scenarios, `RequestLaws` | event target of a real request; failure text of a refused `KyoHttpTransport` upgrade |
| R136 start | all scenarios | start with negotiate, start with negotiation skipped, refused upgrade status |
| R137 redirect | all scenarios (scripted transport) | none |
| R138 invocations | all scenarios | invoke, send, stream |
| R139 client methods | all scenarios | message from the server, client result |
| R140 cancellation | all scenarios | none |
| R141 keep-alive and close | all scenarios | client stop only; the timers are memory-only |
| R142 access token | all scenarios (scripted transport for the query path) | bearer header on the upgrade, no `access_token` in the URL |
| R143 limits | all scenarios | none |
| R144 hosted service | none: `hosting` is a JVM dependency of this module | both scenarios in `HubHostingTest` |

Rows that say "none" under Wire are named as memory-only evidence in `PORTING.md` and `openspec/port.yaml`. Every "Wire" entry runs on the NIO backend. Scala Native evidence is a compile on this host and a run in CI; `PORTING.md` says "run in CI" only after that CI run passed.

- Laws: `RequestLaws` (target split, route totality, response validation, and redaction never leaks a secret value, with generated percent-encoded, mixed-case, and repeated keys), `NegotiationsLaws` (attach-once, expiry boundary, release removes), `HubUrlLaws`, and `WireLaws` (frame round-trip, split-anywhere decoding, masking involution, head parser never accepts a rejected form).
- Acceptance: `signalr_network.feature` runs the chat journey over a loopback `HubServer` and a `KyoHttpTransport` client: page and hub at one address, bearer token accepted and refused, invoke, stream, send to a user, and drain.

### PORT-1. Differences from the source (Call)

The server and client specs follow the source rules for routing, negotiate versions, the order of the upgrade check and authentication, and drain statuses. These are the differences, and `PORTING.md` records each one:

| Topic | Source | This port | Why |
| --- | --- | --- | --- |
| Connection limit | A connection beyond the limit waits to be accepted | It is closed at accept (R130) | `kyo-net` accepts through a callback and gives no way to pause accepting |
| Response type name | `HttpReply`, `HttpReplyError` | `HttpResponse`, `HttpResponseError` | The common name in Scala and HTTP libraries |
| Hosted bind failure | The host error names the service and the address | The host fault names the service; the address goes to the event callback (R144) | `Fault.Hook` holds a name and a phase, and `moon-lander-hosting` does not change in this slice |
| Request body | Size not specified | Bounded at 64 KiB by default, `413` beyond it (R129) | A bound the listener can state and test |
| Authenticator failure | Only a refusal exists | An unexpected failure gives `500` (R132) | A Kyo effect can fail outside its typed refusal |
| Invalid token text | Not specified | `401` without the authenticator (R131) | `AccessToken` is a parsed value in J3.1 |
| Client handlers | Registered on a connection | Given as a value before the start (R139) | Removes the race with early server calls |
| Start step timeout | Not specified for negotiate and open | Each start step is bounded (R136) | A transport that never answers must not hang a start |
| Server targets | Native and wasm under Moonrun, `moonx` policy | JVM listener; cores on three targets | The `moonx` policy has no Scala equivalent; only "a failed bind names the address" is kept (R129) |
| Client targets | Native and js (browser, Node.js, Bun) | JVM transport; core on three targets | The Scala.js transport and its three hosts move to J3.3 |
| Detailed errors | Server requirement | Already R117 in `signalr-hubs` | Delivered in J3.1 at the hub runtime |

## As built

The implementation differs from the sketches above in these points. The requirements did not change.

| Area | Sketch | As built | Why |
| --- | --- | --- | --- |
| Names | `Admission`; TCK `Exchange` | `RequestAdmission`; TCK `Answer` | `kyo.Admission` and `kyo.Exchange` exist and `kyo.*` is imported everywhere |
| Names on the JVM | `import moonrockz.lander.signalr.*` | Named imports of `Codec`, `HttpMethod`, `HttpRequest`, `HttpResponse` where `kyo-http` is on the class path | `kyo-http` puts types of those names into `kyo.*` |
| Client errors | `ClientError.Protocol` | Dropped; `ClientError.EncodeFailed` added; `HubError(text)` | A protocol violation ends the connection and shows as close information; an argument that does not encode is a call failure |
| Client transport | `open` needs `Scope` | `open` has no `Scope`; the caller ends the socket with `close` | The connection owns the socket for longer than the scope of a start |
| Request values | Four public fields | `HttpRequest` holds a private fifth field for the raw target; `HttpMethod.name`; `HubUrlError` and `BindAddressError` enums | Events mask the target without a second parse; failures name the rule that broke |
| Time limits | Not stated | `Deadline.within` in `moon-lander-hubs` | One helper arms the timer before the work starts. Work that ends exactly at the limit can go either way, so tests check one millisecond before and at the limit |
| Shared promises | `promise.get` | `promise.uninterruptible.map(_.get)` in `HubConnection.closed`, `FramePipe.awaitClosed`, the listener write lock, `HubEndpoint.stop` and `KyoSocket.close` | In Kyo RC7 an interrupt of a fiber that waits on a promise completes that promise with the interrupt for every other waiter. Four regression tests fail without the masked wait |
| Hub runtime | Unchanged | `FramePipe.protocolViolation`, `HubRuntime.openInvocations`, `HubRuntime.drain` with `DrainReport` | The listener reports a wire violation to the session; drain counts what it cancelled |
| Listener | The status of a head beyond the bound is not stated | `431`; an HTTP/1.1 request without exactly one `Host` gets `400`; `HubServer.bind(..., entropy)` | The status says which bound broke; tests bind with fixed entropy |
| Upgrade | Not stated | `Decision.Upgrade.session` runs once on a fiber that lives as long as the server | A session outlives the request that started it and ends in `stop` |
| Entropy | Not stated | `Entropy.fixed` cycles; weak entropy gives `500` | Contracts negotiate more than once |
| Close | Not stated | The WebSocket closes with code 1000 after the hub Close message; the wait for the peer's close is bounded by `handshakeTimeout`; `HubConnection.stop` records its cause before it writes Close | A peer that never closes must not hold a connection; a stop must not race the server's Close |
| `KyoHttpTransport` | Request timeout above the handshake timeout | `timeout = Duration.Infinity`, a rendezvous WebSocket buffer, a `closeWait` (5 seconds), and one fiber that waits for the peer's close for the life of the socket. `close` contains `kyo-http` failures and always ends the loan | The core's clock decides every start step; a buffered frame is lost when `kyo-http` closes its channel; an interrupted close must not fail the next close |
| Client streams | Not stated | Items of a server stream are buffered without a bound | The protocol has no flow control from client to server for a server stream |
| Hosted service (HOST-1) | A stop hook calls `stop(drainLimit)` and logs the drain report | `HubHosting.service` drains at the `Lifetime.Stopping` event of the host and gives the drain report and the bound server to the callbacks `drained` and `started` | `moon-lander-hosting` has no logger dependency; the pattern is the one of `EventServices` |
| Laws | `NegotiationsLaws`, `HubUrlLaws` | Both sets live in `RequestLaws` | One law suite per module |
| TCK helpers | Not listed | `TestSocket`, `RawPeer`, `Requests`, `ScriptedTransport`, `MemoryLink.serverSide`, `Waits` (with `poll` for a real clock); sample hub methods `nap` and `gated` | Contracts for a real clock cannot advance time, and drain needs an invocation that stays open |
| Acceptance tags | Every requirement of a step on its scenario | Each scenario carries only the requirements it exercises; `CucumberAcceptanceTest` checks that R120–R144 all appear | A tag is a claim of evidence |
| Forced close | `stop` closes a socket that is still open after `closeGrace` | `TextSocket.abort` ends the socket with no close handshake; `stop` calls it. On the wire it closes the link, which ends a write that waits for a client that does not read. The memory socket gives its client an end with no close code, as a network does | `close` on the wire queues a Close frame behind the write that waits, so the socket stayed open for the handshake timeout |
| Policy failure | Not stated | A hub policy that throws refuses the request with `500` and a `Refused` event | The policy is program code, as the authenticator is |
| Header values | No control character | Also no character beyond U+00FF, in `HttpResponse.make` and `HttpRequest.parse`; the encoder writes `?` for one that arrives anyway | A header is written as one byte for each character, and the low byte of U+010A is a line feed |
| Client end of connection | The receive fiber ends the connection | The cause is recorded before a Close message is written, in `stop` and in the receive loop, and the keep-alive fiber ends a connection whose cause is recorded and whose writer was interrupted or waits | A server that does not read must not hold the end of the connection back |
| Loops | Recursion inside `for` | The reader and dispatch loops of `HubRuntime` and the receive and keep-alive loops of `HubConnection` make the next turn their last step | A turn inside a `for` that ends in `yield` keeps one continuation for each turn: measured at about 100 bytes for each message, about 200 MiB after two million |
| `Deadline.within` | Not stated | Work that ended between the timeout and the interrupt keeps its result | A socket that opened at that instant would have nobody to close it |

Defects of J3.1 that this slice corrected in `moon-lander-hubs`: with more than one call at a time, a second stream that waited for a slow client lost its wake-up (`streamSpaceRef` held one promise); the reader loop kept one continuation for each chunk; a reader of the outgoing queue checked for a frame and for the close in two steps, so it could miss a frame queued just before the close (a stress test of 3,000 refused handshakes lost one in one run of three); a cancelled invocation was not interrupted (`interruptDiscard` with no argument is a function value); `FramePipe.awaitClosed` lost the disconnect cause when its waiter was interrupted; one R119 case of `HubRuntimeTest` raced its own assertion.

## Risks / Trade-offs

| Risk | Mitigation |
| --- | --- |
| Owning an HTTP/1.1 parser invites smuggling and parsing bugs | Refuse every ambiguous form with `400` and close (NET-1); `WireLaws` plus negative cases in `HubServerTest`; no chunked bodies, no pipelined interpretation |
| `kyo-net` is a release-candidate `AllowUnsafe` API and may change | Confined to one JVM source file behind `HubServer`; the cores, the loop, and all contracts do not see it |
| The listener is correct on NIO and `epoll` but not on `io_uring` (spike 2) | The plain `kyo-net` artifact runs NIO on every JVM OS, the module adds no native classifier, and `bind` refuses a backend that is neither NIO nor forced. The guide and `PORTING.md` state the supported backends. The first task group repeats the close cases on a real socket before more is built on them |
| A Kyo upgrade changes the write pump, so two empty spans no longer confirm a write | `HubServerTest` keeps the "64 KiB, hard close before the client reads" case and the descriptor-count case; both fail if the confirmation breaks |
| `kyo-net` logs its backend choice at WARN when it falls back to NIO, which is every JVM run with the plain artifact | Documented in the guide; it is a Kyo log line, not a failure |
| The negotiation registry has no count limit | An entry lives 15 seconds and holds two identifiers and an identity; growth is bounded by the request rate. The connection limit bounds concurrent sockets, and an admission check or a proxy can rate-limit negotiate. Recorded in the guide |
| No CORS support: a browser page of another origin cannot send the negotiate `POST` with a bearer header | Out of scope; serve the page and the hub at one origin (R127), or skip negotiation. The admission check sees `Origin` |
| A stalled client holds about 128 KiB of response bytes until the timeout | Stated in SRV-2; bounded by the connection limit |
| No TLS in the listener | Documented; deploy behind a TLS-terminating proxy; `wss` works for clients |
| Token lookup in `Negotiations` is a hash-map lookup, not constant time | Tokens hold 128 random bits and live 15 seconds unattached; guessing by timing is not practical |
| The client depends on `hubs` | CLI-2; revisited in J3.3 with a measured bundle |
| No JS or Native network evidence in this slice | Stated in the proposal, `PORTING.md`, and `port.yaml`; cores are proven there in memory, sockets are JVM-only |

## Open Questions

- Should a later slice move `KeepAliveLoop` into a shared module once a browser bundle is measured? This does not change J3.2.
- Should J3.3 add the Scala Native listener by adapting a `kyo-net` connection to `ByteLink` in Native sources once a Linux CI job links Native tests? This does not change J3.2.
