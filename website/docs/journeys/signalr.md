---
sidebar_position: 11
---

# Speak SignalR JSON protocol and run a typed hub (J3.1)

A real-time chat hub accepts typed invocations from clients, validates arguments
at the wire boundary, routes messages to rooms and users, streams items with
backpressure, and enforces keep-alive and timeout boundaries. Use
`moon-lander-signalr` (pure, zero-I/O) and `moon-lander-hubs` (Kyo effect shell)
across JVM, Scala.js, and Scala Native.

Run the user-journey scenarios on the JVM with `mise run test:acceptance`.

## Define a typed hub contract

Declare methods once with parsed identifiers and `.NET` Web-default payload
codecs. Method names are unique per direction and case-sensitive.

```scala
import moonrockz.lander.signalr.*

val chatName = HubName.parse("chat").getOrElse(sys.error("hub"))
val joinRoom = HubMethod.call(
  MethodName.parse("joinRoom").getOrElse(sys.error("m")),
  Arguments.args1(Codec.string),
  Codec.unit
)
val post = HubMethod.call(
  MethodName.parse("post").getOrElse(sys.error("m")),
  Arguments.args2(Codec.string, Codec.string),
  Codec.unit
)
val receiveMessage = ClientMethod(
  MethodName.parse("receiveMessage").getOrElse(sys.error("m")),
  Arguments.args1(Codec.string)
)

val contract = (for
  c1 <- HubContract.create(chatName).server(joinRoom)
  c2 <- c1.server(post)
  c3 <- c2.client(receiveMessage)
yield c3).getOrElse(sys.error("contract"))
```

## Encode payloads with smart constructors

Default codecs match ASP.NET Core `System.Text.Json` Web defaults: camelCase
property names with case-insensitive reads, numeric enum ordinals (with explicit
`Codec.enumNames` opt-in), RFC 4648 Base64 bytes, 100-nanosecond UTC ISO-8601
`Timestamp` values (at most 7 fractional digits, years `0001..9999`), and
JavaScript-safe 64-bit integers (`±(2^53 - 1)`, with explicit `Codec.int64AsText`
and `Codec.uint64AsText` opt-in for full 64-bit range).

```scala
val userCodec = Codec.string.parse(UserId.parse, _.value)(using _.message)
val args = Arguments.args1(userCodec)
// Decoding [""] fails with CodecError.Rejected at path `arguments[0]`.
```

## Bind handlers and run a scoped hub

`Hub.bind(contract)` requires a handler for every declared hub method; missing
handlers fail with `BindError.MissingHandlers`. Raise `HubFailure.HubError` for
client-safe refusals; unexpected failures return generic text unless
`HubOptions(detailedErrors = true)` is enabled.

```scala
import kyo.{Hub as _, *}
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*

def startChat(contract: HubContract): HubRuntime < (Scope & Sync) =
  val hub = (for
    b1 <- Hub.bind(contract).on(joinRoom) { (ctx, room) =>
      val group = GroupName.parse(room).getOrElse(sys.error("group"))
      ctx.groups.add(ctx.connectionId, group)
    }
    b2 <- b1.on(post) { (ctx, args) =>
      val group = GroupName.parse(args._1).getOrElse(sys.error("group"))
      ctx.clients.othersInGroup(group).send(receiveMessage, args._2)
    }
    built <- b2.build
  yield built).getOrElse(sys.error("hub"))

  HubRuntime.start(hub)
```

Use `Recorder.init()` to unit-test hub handlers with zero open connections and
inspect exact `Target` values (`All`, `Caller`, `Others`, `Connections`,
`AllExcept`, `Groups`, `GroupExcept`, `OthersInGroup`, `Users`), sent calls, and
group changes.

## Protocol bounds, streaming, and virtual-time keep-alive

- **Framing and depth/size bounds:** `toFrame` gives a `HubFrame`, one encoded message
  with its separator. Use `.text` to write it to a transport. `FrameBuffer` splits `0x1E`-terminated
  messages across arbitrary chunks (including split UTF-16 surrogate pairs).
  `SizeLimit` (default 32,768 UTF-8 bytes) bounds each unframed message and any
  incomplete trailing fragment. `DepthLimit` (default 64 levels) rejects hostile
  nesting iteratively without call-stack recursion, and `HubValue.toJsonText`
  serializes deeply nested structures iteratively.
- **Secret redaction:** `ConnectionToken` and `AccessToken` always render as
  `[REDACTED]` in `toString` and parse errors; `ProtocolError.InvalidJson`
  reports structural reason and offset without echoing raw input slices.
- **Lifecycle, ordering, and slow peers:** `onConnected` runs after handshake
  and before any hub call; `onDisconnected` runs once if and only if
  `onConnected` succeeded. A close first cancels the running handlers and waits
  until they released what they hold, then runs `onDisconnected`, then removes the
  membership. A close lets an `onConnected` that still runs finish.
  As in ASP.NET Core, the hub adds a connection just after it answers the
  handshake, so a message that it sends at that moment can miss the new client.
  A client that made one call and has the answer is surely added.
  `HubRuntime.stop` closes all sessions at the same time and returns after each of
  them ended. [Set the time of the connect and disconnect handlers](#set-the-time-of-the-connect-and-disconnect-handlers)
  tells how long it waits. Per-connection
  invocations run sequentially by default (`CountLimit.DefaultParallelCalls = 1`).
  An invocation of a method that takes an upload stream is the exception: it
  starts at once, so the session can read its items. `maxUploadStreams` bounds
  the streams that such calls hold.
  Broadcast sends use a bounded queue (`CountLimit.DefaultOutgoingMessages = 128`)
  that closes stalled peers with `DisconnectCause.SlowClient` without delaying
  healthy peers, while `onStream` applies bounded backpressure.
- **Keep-alive:** `ConnectionTimes` + `KeepAliveLoop` enforce handshake timeout (15s),
  keep-alive ping interval (15s), and peer timeout (30s) against Kyo `Clock`,
  verified deterministically via `Clock.withTimeControl`. The timer reads the state of
  the connection from `ProtocolState`, so a connection that ended gets no ping.

### Set the time of the connect and disconnect handlers

Two options of `HubOptions` limit how long a close waits for these handlers. A
handler that passes its time is cancelled.

| Option | Default | Limits |
| --- | --- | --- |
| `onConnectedGrace` | 5 seconds | An `onConnected` that still runs when its session closes. Past the limit it did not succeed, so `onDisconnected` does not run |
| `onDisconnectedTimeout` | 5 seconds | Each `onDisconnected`. The membership is removed in any case |

```scala
val patient = HubOptions(
  onDisconnectedTimeout = TimeLimit.ofSeconds(20).getOrElse(sys.error("limit"))
)
```

SignalR does not ask for these times. Its hub protocol gives none, and ASP.NET Core
waits for both handlers with no limit. The default is the fixed time that
Moon-Lander gives its disconnect handler. The defaults for the handshake, the Ping and a silent peer in the list
above are those of ASP.NET Core, and `handshakeTimeout`, `keepAliveInterval` and
`clientTimeout` set them.

A stop of the runtime can take the sum of the two times, for a client that leaves
while its slow `onConnected` still runs. Give a host a shutdown time limit above that.

## Verify an implementation

Depend on `moon-lander-signalr-tck` in test scope and extend
`SignalRProtocolContract` and `SignalRHubContract`:

```scala
import moonrockz.lander.signalr.tck.*

class MyProtocolTck extends SignalRProtocolContract:
  override val driver: SignalRProtocolDriver = new SignalRProtocolDriver {}

class MyHubTck extends SignalRHubContract:
  override val driver: SignalRHubDriver = new SignalRHubDriver {}
```

Run the cross-platform suites with:

```bash
sbt "signalrJVM/testFull; hubsJVM/testFull; signalrTckJVM/testFull"
sbt "signalrJS/testFull; hubsJS/testFull; signalrTckJS/testFull"
sbt "signalrNative/testFull; hubsNative/testFull; signalrTckNative/testFull"
```

## Scope and parity boundaries

Slice J3.1 covers `signalr-protocol`, `signalr-payload-codecs`, and core
`signalr-hubs` (in-memory `HubRuntime` over `FramePipe`). HTTP negotiate and
WebSocket transport server (`signalr-server`), network client (`signalr-client`),
and HTTP bearer/query credential extraction (`signalr-authentication`) are
[J3.2](signalr-network.md). Live ASP.NET Core `.NET 10` / `.NET 11` and
`@microsoft/signalr` peer runs (`signalr-compatibility`) are
[J3.3](signalr-compatibility.md).
