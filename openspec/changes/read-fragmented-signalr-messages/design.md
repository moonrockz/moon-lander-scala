# Design

## Context

See [proposal.md](proposal.md) for motivation. This section records only what shapes the approach.

Observed in the repository at `origin/main` (`81bc9b7`):

- The listener owns an RFC 6455 codec, `wire.WebSocketWire`, with `decode` for either side (`expectMasked`), `encode` with or without a masking key, and `Assembler`, which joins the fragments of a message up to a bound. It is pure and lives in `moon-lander-signalr-server`.
- `HubConnection` keeps one fiber in `ClientSocket.receive` for the whole life of the socket, and calls `ClientSocket.close` while that fiber still reads ("it says goodbye while the WebSocket is open and still read").
- `ClientSocket` promises: `send` from several fibers, one fiber in `receive`, and after `close` or the end of the peer, `receive` gives `Closed` and `send` gives `false`. `ClientTransport` promises that an interrupt of `negotiate` or `open` frees what the step holds.
- `KyoHttpTransport` carries three workarounds for the WebSocket of `kyo-http` (issue #29).

Observed on 2026-12-30, on Windows 11 ARM64 with .NET runtimes 10.0.16 and 11.0.1:

1. ASP.NET Core sends one hub message in two WebSocket frames when it crosses a buffer segment. A raw socket saw `fin=0 opcode=1 len=38` and then `fin=1 opcode=0 len=3804` for an echo of 2 kB, from both runtimes.
2. `kyo-http` 1.0.0-RC7 gives the first frame as a whole text and ends the socket on the second ("Unknown opcode: 0"). A reproduction on a plain socket server is in getkyo/kyo#2302. The code is the same on Kyo `main` (`838c240268`).
3. `kyo-net` 1.0.0-RC7 has `Transport.connect` and `Transport.connectTls`, and it is the layer under `kyo-http`. A scratch client on it, with `WebSocketWire`, read the same echo from both hubs and completed the close handshake.
4. With the transport of this change, the J3.2 client passed eleven checks against both hubs by hand: start, invoke, a text with non-ASCII characters, send, a stream of 200 items, a broadcast, a client result, an unknown method, invalid arguments, a stream cancel, and stop; also with an echo of 10 kB.

## Goals / Non-Goals

**Goals:**

- The JVM client reads a message in fragments and keeps its connection.
- One frame codec for the listener and the client, with its tests.
- The WebSocket of the client has one state, and each end of it frees the connection.
- TLS for the WebSocket is proven, because the transport no longer gets it from `kyo-http`.

**Non-Goals:**

- A transport on Scala.js or Scala Native, client uploads, and the compatibility suite.
- A trust store of the program, a proxy, WebSocket extensions and subprotocols.

## Decisions

### NET-3. The WebSocket of the JVM client runs on `kyo-net` with our codec (Owner, decided 2026-12-30)

| Option | Result |
| --- | --- |
| Our own client over `kyo-net` (chosen) | Stays on Kyo, as the listener does (J3.2, NET-1). One codec for both sides. We own the handshake, masking, Ping answers and the close handshake. |
| `java.net.http` of the JDK | Reads fragments, and was verified. Needs JDK 21 for a clean shutdown, and bridges JDK threads to Kyo. |
| Wait for a fix of `kyo-http` | The JVM client stays broken against ASP.NET Core until a Kyo release. |

`kyo-http` still sends the negotiate request, because the defect does not touch `HttpClient`.

### WIRE-1. The frame codec moves to `moon-lander-signalr` (Call)

`WebSocketWire` moves to `moonrockz.lander.signalr.wire`, with `Sha1` and `acceptKey` (which were in `Http1`). The codec needs only `Chunk` and `Maybe`, which the module already has, so the module stays pure. `WebSocketWireTest` moves with it. `WireLaws` stays in the server module, because it also holds the laws of `Http1`, and it still runs the frame laws.

Alternative: put the codec in `moon-lander-hubs`. That module is the hub runtime and has `kyo-core`; a pure codec does not belong to it.

### SOCK-1. `WireSocket`: one state, and `receive` is the reader (Call)

```scala
/** The bytes of one connection, as a client sees them. */
trait ClientLink:
  def take: Maybe[Chunk[Byte]] < Async // `Absent` once the connection ended
  def put(bytes: Chunk[Byte]): Boolean < Async // the bytes of one call stay together
  def flushed: Boolean < Async
  def close: Unit < Sync

enum Phase derives CanEqual:
  case Handshaking
  case Open
  case Closing
  case Ended(code: Option[Int])

object WireSocket:
  def open(
      link: ClientLink, url: HubUrl, bearer: Option[AccessToken], entropy: WireEntropy,
      closeWait: TimeLimit, maxMessage: SizeLimit, maxHead: SizeLimit = SizeLimit.DefaultRequestHead
  ): ClientSocket < (Async & Abort[TransportFailure])
```

| State | Holds | Steps |
| --- | --- | --- |
| `Handshaking` | The link; no caller has the socket | The answer `101` with the right accept key moves to `Open`. Another status, a broken rule, the end of the connection, and an interrupt move to `Ended` and close the link. |
| `Open` | The link | `close` moves to `Closing` and sends a Close frame. A Close frame of the server moves to `Ended` and is answered with the same code. A broken rule, a binary message and a message above the bound move to `Ended` and send a Close frame with the code of the rule. The end of the connection moves to `Ended`. |
| `Closing` | The link | The Close frame of the server, the end of the connection, and the close wait move to `Ended`. |
| `Ended(code)` | Nothing; the link is closed | None. `receive` gives `Closed(code)` each time, and `send` gives `false`. |

The state is one `AtomicRef[Phase]`. Each step into `Ended` is one `getAndUpdate` that keeps an earlier `Ended`, and the step that follows closes the link and wakes a waiting `close`. There is no flag. A socket cannot be `Open` with a closed link, because only the move to `Ended` closes it.

`receive` reads the link itself, because the connection core keeps one fiber there. It holds the bytes that are not a whole frame yet and the `Assembler` between two calls. So there is no reader fiber to start and to end. `close` waits for that fiber to see the Close frame of the server, for the close wait at most, and then ends the socket itself; a `receive` that waits in `take` then gets `Absent` and reports the end. A program that keeps no fiber in `receive` pays the whole close wait.

`send` writes one masked text frame. `ClientLink.put` keeps the bytes of one call together, so sends of several fibers need no lock: each frame is one call.

The opening handshake (`Upgrade`) is pure. A `101` answer must have `Upgrade: websocket`, `Connection` with `upgrade`, one `Sec-WebSocket-Accept` with the right value, and no extension and no subprotocol, because the client asks for none. A failure names the broken rule (`Upgrade.Fault`) and holds no byte of the answer or of the request. `HandshakeKey` is a type that only sixteen bytes make.

A text and a handshake key do not travel as plain strings beyond the existing `ClientSocket.send(text: String)` and `Codec` types: `HandshakeKey`, `Upgrade.Fault`, `Phase` and `SizeLimit` state their rules.

### LINK-1. The `kyo-net` link exists before its connection (Call)

```scala
enum State:
  case Connecting(attempt: Fiber[Connection, Abort[NetException]])
  case Connected(connection: Connection)
  case Closed
```

`NetLink.await` makes the link in `Connecting` and waits for the connection. An interrupt of that wait closes the link: the attempt is interrupted, and a connection that still arrives is closed when it does. `connected` takes the connection only from `Connecting`. So no path leaves a connection without an owner, and no flag records who has it.

The link uses a channel capacity of 1, so `flushed` (two empty spans) means what it means in the listener. The transport refuses a `kyo-net` backend other than NIO, or `epoll` forced by name, for the reason the listener does: a close does not free the descriptor at once on `io_uring`.

### TLS-1. TLS comes from `kyo-net`, with the trust of the platform (Call)

A URL with `https` or `wss` connects through `Transport.connectTls` with `NetTlsConfig.default`: the trust store of the platform and host name verification. The public constructor has no TLS option. A test passes its own `NetTlsConfig` through a constructor that is private to the module, to trust a certificate that `keytool` makes for it.

`kyo-http` decides the trust of an `https` negotiate request, as in J3.2. The two settings cannot differ in a program today, because neither is an option.

### EVID-1. Where each requirement is proven (Owner)

| Requirement | JVM, Scala.js, Scala Native (`WireSocketTest`, `UpgradeTest`, in memory) | JVM only (`KyoNetTransportTest`, real sockets) |
| --- | --- | --- |
| R152 fragments | Two fragments; bytes one at a time; a Ping between fragments; the bound over all fragments; a close that the server never answers | Two fragments on a socket whose server writes frame bytes by hand |
| R154 TLS | Not applicable | A trusted certificate connects; an unknown one and one for another host fail before any request |
| R136, R141 (unchanged text) | Refused upgrade, broken handshake rules, interrupt of the handshake, both close orders, a server that reads nothing | Refused upgrade with its status; a port with no listener |

`LiveSignalRNetworkTckTest` and `signalr_network.feature` run the whole J3.2 client contract through `KyoNetTransport` against `HubServer`. Scala Native runs in CI.

### PORT-1. Differences from the source (Call)

1. The source client uses the WebSocket of its platform. On the JVM this client reads and writes frames itself over `kyo-net`.
2. The source has no stated bound for one received WebSocket message. Here `maxMessage` (1 MiB) bounds a message over all its fragments, and a larger one ends the socket with the close code `1009`.

## Performance and ergonomics

- A program writes `given ClientTransport = KyoNetTransport()` where it wrote `KyoHttpTransport()`.
- `receive` keeps the bytes of at most one unfinished frame and the fragments of one message. A text is decoded from UTF-8 once, after the join.
- `send` allocates one frame for each text. Nothing is copied between a frame and the link except the masking, which RFC 6455 demands of a client.
- The link has a channel capacity of 1 in each direction, so a slow program slows the server through TCP, and a slow server slows `send`.

## Risks / Trade-offs

- [We own a WebSocket client] → It is small, pure where it can be, and shares its codec with the listener. Six mutations each failed a test.
- [Both sides now share one codec, so a codec defect could hide] → `WebSocketWireTest` holds frame bytes of RFC 6455, and the server of `KyoNetTransportTest` writes and reads frame bytes by hand and takes SHA-1 and Base64 from the JDK. Stage B adds real peers in CI.
- [The run against ASP.NET Core was by hand] → It is recorded as a trial, not as parity. Stage B automates it.
- [`epoll` is allowed but was not run] → As for the listener, where the J3.2 spike ran it on Linux. The transport test pins the NIO class name.
- [A custom trust store is missing] → Stated in the guide. It needs one option that sets both `kyo-http` and `kyo-net`.

## Open Questions

None.
