---
sidebar_position: 12
---

# Serve a hub over HTTP and connect a typed client (J3.2)

A chat hub from [J3.1](signalr.md) gets an address. A server answers the SignalR
negotiate request, upgrades the connection to a WebSocket, and runs the hub
session on it. A typed client connects to that address, calls hub methods, and
handles the calls of the server. Use `moon-lander-signalr-server` and
`moon-lander-signalr-client`.

Run the user-journey scenarios on the JVM with `mise run test:acceptance`.

## What runs where

| Part | JVM | Scala.js | Scala Native |
| --- | --- | --- | --- |
| `HubEndpoint`: one request in, one response or one upgrade out | yes | yes | yes |
| `HubConnection`: the typed client over a `ClientTransport` | yes | yes | yes |
| `HubServer`: the TCP listener for HTTP/1.1 and WebSocket | yes | no | Linux |
| `KyoNetTransport`: the client transport on `kyo-http` and `kyo-net` | yes | no | Linux |
| `FetchTransport`: the client transport on `fetch` and `WebSocket` | no | yes | no |

`HubEndpoint` and `HubConnection` hold the SignalR rules and do no network I/O.
Where a row says no, you give them a transport of your own: a function from a
request to `HubEndpoint.handle` on the server side, and a `ClientTransport` on
the client side. `ClientTransport.open` gives a socket that belongs to the scope
of its caller: make it with `Scope.acquireRelease`, so an interrupt or a timeout
cannot leave it open.

## Serve a hub and call it

Bind a hub to an address, connect a client to it, and invoke a method. The
server and the connection end with the scope.

```scala
import kyo.{Hub as _, *}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.{Codec, HttpRequest, HttpResponse}
import moonrockz.lander.signalr.client.*
import moonrockz.lander.signalr.server.*

val add = HubMethod.call(
  MethodName.parse("add").getOrElse(sys.error("method")),
  Arguments.args2(Codec.int, Codec.int),
  Codec.int
)

val hub = (for
  contract <- HubContract.create(HubName.parse("chat").getOrElse(sys.error("hub"))).server(add)
  bound <- Hub.bind(contract).on(add)((_, numbers) => numbers._1 + numbers._2)
  built <- bound.build
yield built).getOrElse(sys.error("hub"))

val address = BindAddress.of("127.0.0.1", 0).getOrElse(sys.error("address"))
val options = ServerOptions(EndpointPath.parse("/chat").getOrElse(sys.error("path")))

val sum: Int < (Scope & Async & Abort[ServerError] & Abort[ClientError]) =
  for
    server <- HubServer.bind(address, hub, options)
    url = HubUrl.parse(s"http://${server.address}/chat").getOrElse(sys.error("url"))
    connection <- HubConnection.connect(url)(using KyoNetTransport())
    result <- connection.invoke(add, (1, 2))
  yield result // 3
```

Port `0` asks the operating system for a free port; `server.address` holds the
port it chose.

`kyo-http` has its own `kyo.Codec`, `kyo.HttpRequest`, `kyo.HttpResponse`, and
`kyo.HttpMethod`. A JVM file that imports both `kyo.*` and
`moonrockz.lander.signalr.*` with `kyo-http` on the class path must import the
names it uses from `moonrockz.lander.signalr` one by one, as the example does
for `Codec`.

## Route requests at one endpoint

`ServerOptions` names the endpoint path. The hub owns three URLs under it, and
every other path goes to the fallback, or gets `404` when there is none.

| Request | Answer |
| --- | --- |
| `POST /chat/negotiate` | `200` with a connection ID and, for `negotiateVersion=1`, a connection token |
| Any other method at `/chat/negotiate` | `405` |
| `GET /chat` with a WebSocket upgrade | `101`, then the hub session |
| Any other request at `/chat` | `400` |
| `CONNECT` | `405`, before the admission check and the fallback |
| Any other path | The fallback response, or `404` |

The path is compared as the client sent it. `/Chat`, `/chat/`, and `/%63hat`
are other paths.

A negotiated connection attaches by its token for version 1 and by its
connection ID for version 0. A token attaches once: a second WebSocket for the
same connection gets `409`. An unknown or expired token gets `404`. A
negotiation that no WebSocket used expires after `negotiateTimeout`, which is
15 seconds by default. A client can also open the WebSocket with no `id` and
no negotiate request.

Each refusal is an HTTP response. The server sends `101` only for a request it
admitted, authenticated, and authorized, so a refused client never holds an
open WebSocket.

## Serve pages beside the hub

A fallback serves each request that is not for the hub, such as the page that
hosts a browser client. It gets the method, the path, the query, and the
headers. The listener reads a request body to keep the connection in step and
drops it.

```scala
val page = HttpResponse
  .make(200, Vector("Content-Type" -> "text/html"), Utf8.encode("<h1>chat</h1>"))
  .getOrElse(sys.error("page"))

val notFound = HttpResponse.make(404, Vector.empty, Chunk.empty).getOrElse(sys.error("page"))

val withPage = options.copy(fallback = Some(request => if request.path == "/" then page else notFound))
```

`HttpResponse.make` refuses a status outside `200–599`, a body for a status
that permits none, a header name or value that is not valid, a header given
twice, and a header that the listener owns, such as `Content-Length`. A header
value holds no line break, no control character other than a tab, and no
character beyond U+00FF; percent-encode other text before you put it in a
header such as `Location`. A `HEAD` request gets the head of the `GET`
response and no body. A fallback that fails gives `500` with no detail, and the reason reaches
`onEvent` as `ServerEvent.FallbackFailed`.

## Admit requests

The admission check sees every request other than `CONNECT` before routing, so
it guards negotiate, the upgrade, and the fallback alike. Use it to check the
`Origin` header of a browser. A denied request gets `403` with an empty body.

```scala
val guarded = options.copy(admit =
  request =>
    if request.header("origin").forall(_ == "https://chat.example") then RequestAdmission.Admit
    else RequestAdmission.Deny("The origin is not allowed.")
)
```

A header that a client sent more than once arrives as one value joined with a
comma. The reason of a denial goes to `onEvent` and never to the client.

The listener has no CORS handling, and a fallback cannot add it: the endpoint
answers each request at the hub path itself, so the preflight `OPTIONS`
request of a negotiate `POST` gets `405`. Serve the page and the hub at one
origin, put a proxy that answers the preflight in front of the server, or let
the browser client skip negotiation.

## Authenticate and authorize connections

An authenticator decides who a connection belongs to. It runs for each
negotiate request and for each WebSocket upgrade with no `id`. A negotiated
connection keeps the identity of its negotiate request, so the authenticator
runs once for it.

```scala
val ana = UserId.parse("ana").getOrElse(sys.error("user"))

val authenticate: Authenticator = credentials =>
  credentials.token.map(_.expose) match
    case Some("ana-token") => Identity.user(ana, Vector("role" -> "admin"))
    case Some(_) => Abort.fail(AuthRefused("The token is unknown."))
    case None => Identity.Anonymous

val secured = options.copy(
  authenticate = Some(authenticate),
  authorize = _.userId.isDefined
)
```

The token comes from the `Authorization: Bearer` header first and from the
`access_token` query value second.

| Case | Status |
| --- | --- |
| The authenticator refuses | `401` |
| The token text is not a valid token value | `401`, and the authenticator is not called |
| The authenticator fails in another way | `500` with no detail |
| `authorize` gives `false` for the identity | `403` |
| `authorize` throws | `500` with no detail |

`authorize` is the policy of the hub. A method can have its own policy:
`on(method, policy = _.hasClaim("role", "admin"))`. A caller that the method
policy refuses gets a Completion with an error, and its connection stays open.

A handler reads the user of its caller from `context.userId` and sends to each
connection of a user with `context.clients.user(userId)`.

### Tokens stay inside the authenticator

`AccessToken` and `ConnectionToken` show a mask in `toString`. `expose` gives
the text, and the authenticator is the one place of a program that needs it.
The library itself reads the text only to write a token on the wire.

- A `ServerEvent` holds the request target with each `id` and `access_token`
  value replaced by the mask.
- A reason that holds a token of its request reaches `onEvent` with the token
  replaced.
- No response body holds a reason.
- A text that a client sends after the handshake reaches the hub with each
  token of its request replaced: the error of a Close message, of a client
  result, or of an upload stream, the error of a client result or an upload
  item that does not decode, and the detail of a protocol violation. This
  holds also when a codec of the program throws.
- No text of a `ClientError` or a `CloseInfo` holds an access token or a
  connection token, also when the server sends a token back in an error
  after the handshake.

## Watch what the server does

`onEvent` gets one `ServerEvent` for each response, upgrade, refusal, and
fallback failure. A handler that fails changes no response.

```scala
val observed = options.copy(onEvent = event => Sync.defer(println(event)))
```

## Connect a typed client

`HubConnection.connect` negotiates, follows up to 100 redirects, opens the
WebSocket, and completes the JSON handshake. It gives the connection only
after the handshake, and the connection stops when its scope ends.

```scala
val handlers = ClientHandlers.empty
  .on(receiveMessage)(message => Sync.defer(println(message)))
  .onCall(confirm)(text => text == "sure?")

val token = AccessToken.parse("ana-token").getOrElse(sys.error("token"))

val connection: HubConnection < (Scope & Async & Abort[ClientError]) =
  HubConnection.connect(
    url,
    handlers,
    ClientOptions(accessToken = Some(() => Some(token)))
  )(using KyoNetTransport())
```

The handlers are a value that is complete before the start, so no early call
of the server is missed. Handlers of one connection run one after another, in
the order the server sent the calls.

`accessToken` runs before each negotiate request and before the WebSocket
start. A transport that can send headers on the upgrade, such as
`KyoNetTransport`, sends the token as a bearer header and puts it in no URL.
A negotiate redirect that holds its own token replaces the token of the
program from then on. A redirect with no token keeps the token function, so
the host of the redirect URL gets the token of the program, as with the .NET
and JavaScript clients. Connect only to a hub that you trust to redirect.

`skipNegotiation = true` opens the WebSocket at the hub URL at once. The
connection then has no connection ID.

Each negotiate request, and the WebSocket start together with the handshake
response, must end within `handshakeTimeout`, which is 15 seconds by default.
The same limit holds for each call of `accessToken`. A token function that
gives no answer in that time, or that fails, fails the start with the failure
of the step that needed the token. That failure names the type of the error
and never its text, because the text can hold a token.

When the time passes, the client interrupts the call of `accessToken`. An
interrupt in Kyo completes the promise that the interrupted call waits on. So
a token function that waits on a promise it shares, such as one refresh for
several connections, must wait through `uninterruptible`, or one start that
times out ends the refresh for each of them.
A start failure names its step: `NegotiateFailed`, `TooManyRedirects`,
`WebSocketFailed` with the HTTP status of a refused upgrade, or
`HandshakeFailed`.

## Invoke, send, and stream

```scala
val calls: Unit < (Async & Abort[ClientError]) =
  for
    sum <- connection.invoke(add, (1, 2)) // waits for the typed result
    _ <- connection.send(log, "hi") // returns when the message is written
    items <- connection.stream(countTo, 3).run // Chunk(1, 2, 3)
  yield ()
```

| Failure | Meaning |
| --- | --- |
| `HubError(text)` | The hub completed the call with an error |
| `EncodeFailed(error)` | The arguments do not encode; nothing was sent |
| `DecodeFailed(error)` | A result or a stream item does not decode; the connection stays open |
| `Disconnected(info)` | The connection ended before the call completed |

An interrupt of the fiber that waits in `invoke`, or that reads a stream,
cancels the call. The client sends a `CancelInvocation` for a stream. For a
non-streaming invocation it sends one only where the declared server accepts
that: set `ClientOptions.server` to `PeerProfile.DotNet10` for a server that
does not. A late answer to a cancelled call is ignored.

A client method with no handler is reported to `ClientOptions.onUnhandled`
by name, and a client call with no handler gets an error result. The
connection stays open in both cases.

### Send an upload stream

A hub method can read a stream of items from the client. Declare it with
`UploadMethod`, which names the type of the items, and bind its `method` in the
hub. Only a method that you declare this way takes a stream. The handler reads
the stream with `readUpload`, which gives `None` at the end.

```scala
val total: UploadMethod[Int, Int, Int] =
  UploadMethod.call(method("total"), Arguments.args1(Codec.int), Codec.int, Codec.int)

// In the hub: contract.server(total.method), and
builder.on(total.method) { (context, start) =>
  context.uploads.headOption match
    case None => Abort.fail(HubFailure.HubError("The call has no upload stream."))
    case Some(stream) =>
      def read(sum: Int): Int < (Async & Abort[HubFailure]) =
        context.readUpload(stream, Codec.int).map {
          case Some(number) => read(sum + number)
          case None => sum
        }
      read(start)
}

// In the client: 5 plus the numbers 1 to 200 gives 20105.
connection.invoke(total, 5, Stream.init(1 to 200))
```

The client sends one item at a time. It takes the next item from your stream
only when the socket took the one before, so a slow server slows your stream and
no item waits in the client.

| What ends the upload | What the client does |
| --- | --- |
| Your stream ends | Sends the end of the upload |
| The hub answers the call before your stream ends | Takes no further item, and ends the upload with an error |
| The calling fiber is interrupted | Releases your stream, and then ends the upload with an error |
| Your stream throws | Ends the upload with an error that holds nothing of what was thrown |
| An item does not encode | Ends the upload with an error that holds nothing of the item |
| The connection ends | Takes no further item |

The server holds `maxUploadItems` items (64) of a stream that its handler has
not read. A client that sends more waits for room and is not closed. While it
waits, the server reads no other message of that connection and does not count
the client timeout. A method has one upload stream in this slice.

A call of a method that takes an upload stream starts at once, beside the other
calls of its connection. `parallelCalls` does not count it. Read the upload
before you wait for anything else from the same client: a handler that waits
for a client result while it leaves a full upload unread stops its connection,
because the server reads the result only after the items.

`maxUploadStreams` (1024) bounds these calls in two ways:

| What the client does | What the server does |
| --- | --- |
| Has more upload streams open at one time than the limit | Closes the connection |
| Starts a call while calls that have not answered hold as many streams as the limit | Answers that call with an error, and keeps the connection open |
| Uses the ID of a stream again while the call that reads it has not answered | Answers that call with an error, and keeps the connection open |
| Sends a stream to a method that takes none, or none to a method that takes one | Answers that call with an error in its turn, and keeps none of its items |

A call holds its stream from its start until its answer goes out, also when the
client ended the stream before. After that end the client can use the ID for
another stream, and the server gives nothing of that stream to the first call.
The error for a wrong number of streams names both numbers:
`An unexpected error occurred invoking 'add' on the server. HubException: Client sent 1 stream(s), Hub method expects 0.`
ASP.NET Core 10 and 11 gave this text for one stream too many or too few. For
two streams to a method that takes one they gave a general failure text.

`readUpload` gives `None` only for a stream that the client ended. It fails in
each other case:

| The handler reads | `readUpload` fails with |
| --- | --- |
| Its stream, after the client ended it with an error | The error text of the client |
| Its stream, after the connection ended before the stream did | `HubRuntime.UploadCutShort` |
| Its stream, after its own call answered | `HubRuntime.UploadCutShort` |
| A stream that its call does not have | `HubRuntime.noUploadStream(stream)` |

`Recorder` fails the read of a stream that it was not given in the same way.
Bind the `method` of the `UploadMethod` that the contract declares: `on` refuses
a method that takes another number of upload streams with
`BindError.OtherUploads`.

## Keep-alive, limits, and close

| Setting | Default | Effect |
| --- | --- | --- |
| `keepAliveInterval` | 15 seconds | The client sends a Ping when it sent nothing for this long |
| `serverTimeout` | 30 seconds | The connection ends as `TimedOut` when the server sent nothing for this long |
| `maxMessageDepth` | 64 levels | A deeper message ends the connection as `ProtocolViolation` |
| `maxMessageSize` | no limit | A larger message ends the connection as `ProtocolViolation` |

`connection.closed` waits for the end of a connection and says how it ended.

| Cause | When |
| --- | --- |
| `Stopped` | The program called `stop`, or the scope ended |
| `ServerClosed` | The server sent a Close message; `error` and `allowReconnect` come from it |
| `TimedOut` | The server sent nothing within `serverTimeout` |
| `TransportLost(detail)` | The WebSocket ended with no Close message |
| `ProtocolViolation(detail)` | The server broke the hub protocol or a limit of the client |

`connection.stop` fails each open call at once, writes a Close message, and then
ends the WebSocket. A server that does not read holds the stop for
`handshakeTimeout` at most; after that the WebSocket ends without the message. An
interrupt of the fiber that waits in `stop` does not take the stop back.

The client does not reconnect by itself. `allowReconnect` tells a program
whether the server permits a new connection. The server permits it when it
stops, and when it closes a client that was silent for the client timeout.

The server has the same kind of limits in `ServerOptions.hub`: a message over
`maxMessageSize` (32768 bytes) or `maxMessageDepth` (64 levels) closes its
connection with an error that names the limit, and other connections keep
working.

## Stop gracefully

`server.stop(drainLimit)` drains the hub:

1. From now on a negotiate request, a WebSocket upgrade, and a fallback request
   get `503`.
2. Open invocations get `drainLimit` to finish. An invocation that still runs
   at the limit is cancelled.
3. Each client gets its last Completion and then a Close message that permits
   a reconnect.
4. Each session has `closeGrace` (5 seconds) to write its last messages. A
   socket that is still open after that, such as one of a client that does not
   read, is closed with no close handshake.

The call gives a `DrainReport` with the number of closed connections and the
number of cancelled invocations. The listener itself runs until its scope
ends.

## Run the server as a hosted service

`HubHosting.service` makes a `moon-lander-hosting` service from a hub server, on
the JVM and on Scala Native for Linux. Its start hook binds the address, and the service drains the hub
when the host starts to stop.

```scala
import moonrockz.lander.hosting.*

val service = HubHosting.service[Unit](
  ServiceName.parse("chat-hub").getOrElse(sys.error("service")),
  address,
  hub,
  options,
  drainLimit = TimeLimit.ofSeconds(10).getOrElse(sys.error("limit")),
  started = server => Sync.defer(println(s"listening on ${server.address}"))
)

val plan = ServicePlan.empty[Unit].add(service).getOrElse(sys.error("plan"))
```

Give a `drainLimit` below the shutdown time limit of the host, which bounds
the whole stop. After the drain limit the connect and disconnect handlers still
have the [times of `options.hub`](signalr.md#set-the-time-of-the-connect-and-disconnect-handlers),
so leave room for them. When the address cannot be bound, the host start fails with
`Fault.Hook(name, Phase.Start)`, which names the service, and `onEvent` gets
`ServerEvent.BindFailed`, which names the address.

## Run it over the network

### Bind and listener bounds

`HubServer.bind(address, hub, options, listener)` fails with
`ServerError.BindFailed`, which names the address, when the address is in use.

| `ListenerOptions` | Default | Beyond the bound |
| --- | --- | --- |
| `maxConnections` | 1000 | The connection is closed at accept, with no response |
| `maxRequestHead` | 16 KiB | `431`, and the connection is closed |
| `maxRequestBody` | 64 KiB | `413`, and the connection is closed |
| `maxWebSocketMessage` | 1 MiB | Close code `1009` |

`ListenerOptions.linger` (1 second) is the time that the listener still reads
and drops what a client sends after a refusal, such as `413` or `1009`. A close
with unread input resets the connection, and a reset can remove the answer
before the client reads it. The connection ends earlier when the client closes
its side. Until then it holds its place of `maxConnections`.

Keep `maxWebSocketMessage` above the message size limit of the hub. The
listener closes a larger WebSocket message with `1009` before the hub sees it,
so with a smaller bound the client gets no hub Close message that names the
hub limit.

A request that is not strict HTTP/1.1 gets `400` and its connection is closed:
`Transfer-Encoding`, two different `Content-Length` values, a line fold, a
bare line feed, or a request with no single `Host` header.

### Slow clients

One time limit, `ServerOptions.hub.handshakeTimeout` (15 seconds), bounds each
wait of the listener on a client: for a complete request, for the client to
take a part of a response, and for the client to take a WebSocket frame. A
client that passes the limit loses its connection, so a silent or stalled
client holds no fiber and no place of the connection limit for longer.

### Small machines

On a machine with fewer than four processors, start the JVM with
`-Dkyo.scheduler.minWorkers=2`, or a Scala Native program with
`KYO_SCHEDULER_MINWORKERS=2` in its environment. The scheduler of Kyo can
otherwise go down to one worker thread, and the network poll of `kyo-net` can
hold that thread. The server then answers late. In 24 runs of the JVM on two
processors with one worker as the minimum, five had a request that waited more
than 900 ms, and the longest wait was 4.5 seconds. In 23 runs with two workers as
the minimum, the longest wait was 306 ms.

For the same reason, do not block the thread of a fiber, for example with a
read from a `java.net.Socket`. Give blocking work a thread of its own.

### Backends of `kyo-net`

On the JVM the listener supports the NIO backend, which the plain `kyo-net`
artifact selects on every operating system. For Scala Native see
[below](#the-listener-on-scala-native). `bind` fails with
`ServerError.UnsupportedBackend` on any other backend, unless the program
forced one by name with `-Dkyo.net.backend=nio` or `-Dkyo.net.backend=epoll`.

A native classifier artifact of `kyo-net` on the class path, also one that
comes through another dependency, selects `io_uring` or `epoll` without a
word. If your build has one, force `nio`. `io_uring` is not supported: in the
tests of this port it kept the descriptor of a stalled client after a close.

`kyo-net` logs its backend choice at `WARN` when it uses NIO. That line is not
a failure.

### The listener on Scala Native

The module [signalr-server-net](../modules/signalr-server-net.md) has `HubServer`
and `HubHosting` for Scala Native on Linux. They behave as on the JVM, apart from
these points:

- **Linux only.** On macOS `bind` fails with `ServerError.UnsupportedBackend` and
  takes no port, because the published `kyo-net` 1.0.0-RC7 opens no connection
  there ([getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283)).
- **Backend.** The listener runs on `epoll`, by the rules of [the client on Scala
  Native](#the-client-transport-on-scala-native). A server and a client in one
  program share the one choice of the process.
- **Limit the memory.** The heap of a Scala Native program grows to the memory of
  the machine. Set `GC_MAXIMUM_HEAP_SIZE`, for example to `1G`. The program ends
  when it needs more, so give it room: see the numbers below.
- **The clock.** The listener and your hub methods run on a clock that drops a
  cancelled timer at once. `Clock.live` keeps it until its time, which costs about
  20 KB for each timer on Scala Native. When you bind the server under a clock of
  your own, also one of `Clock.withTimeShift` or `Clock.withTimeOffset`, the server
  takes that clock, and its timers stay as that clock keeps them.
- **Long-lived objects of your own.** The collectors of Scala Native do not move an
  object. A small object that lives long keeps the memory around it from use. A
  program that keeps one small object for each request needs much more memory than
  the objects have.

These loads ran on a hub with no other work, on a machine with four cores:

| Load | The hub used at most | Steps each second |
| --- | --- | --- |
| 10,000 sessions, 16 at once | 196 MB | 270 to 320 |
| 100,000 invocations on 50 connections | 255 MB | 2,200 to 2,500 |
| 30,000 negotiate requests in 10 to 14 seconds, and no WebSocket | 1.9 GB | 2,200 to 3,200 |

The first two also passed with a limit of 256 MB, and not with 128 MB. The third shows the cost of a
pending connection: about 50 KB, because the small objects of one request keep the
memory of its buffers from use.

A client that only negotiates can therefore end a server: at 1 GB, 20,000 such
requests within `negotiateTimeout` (15 seconds) can be enough. Limit the rate of
negotiate requests in front of a server that is open to the internet, or choose a
shorter `negotiateTimeout`. The JVM holds the same connections in much less memory.

### What the listener does not do

- **No TLS.** Put a proxy that ends TLS in front of the server. A client then
  uses an `https` hub URL, and `KyoNetTransport` connects with TLS.
- **No CORS.** See [Admit requests](#admit-requests).
- **No lingering close.** When the listener closes a connection that still has
  unread bytes of the client, for example after a `400`, the operating system
  can reset the connection, and the client can lose the end of the response.
- **No half-closed clients.** A client that shuts its output down before it
  read the response can lose that response. Keep the output open until the
  response is read.
- **No count limit on pending negotiations.** A negotiation that no WebSocket
  used lives for `negotiateTimeout` and holds two identifiers and an identity.
  Limit the rate of negotiate requests in the admission check or in a proxy if
  the server is open to the internet.

### The client transport

`KyoNetTransport` runs on the JVM, and [on Scala
Native](#the-client-transport-on-scala-native) for Linux. `kyo-http` sends the
negotiate request, and the WebSocket is a client of this module over a `kyo-net` connection.

- **Fragments.** A server can send one message in several WebSocket frames.
  ASP.NET Core does so for a message of a few kilobytes. The transport joins
  the frames and gives the connection one text. `maxMessage` (1 MiB) bounds a
  message over all its frames; a larger one ends the socket with the close
  code `1009`.
- **TLS.** An `https` or `wss` hub URL connects with TLS. The trust store of
  the platform decides whether the certificate is trusted, and the host name
  must match. A trust store of your own is not an option yet.
- **A failed TLS handshake leaves its connection open.** `kyo-net` 1.0.0-RC7
  does not close the TCP connection when the client refuses the certificate.
  Each such attempt of negotiate or of the WebSocket holds one descriptor,
  also after the server closes its side. So do not start the client again and
  again while a certificate is not valid.
- **No proxy.** The WebSocket connects to the host of the URL directly.
- **ASCII in the request.** The path, the host and the token of the upgrade
  request must be visible ASCII. Percent-encode other characters of a path.
  The open fails otherwise, before a byte is sent.
- **No redirect following.** The connection follows a SignalR redirect itself.
- **Failures hold no text of an error.** They hold the class name of the
  error, a status, or the name of the handshake rule that the answer broke,
  because an error text can hold the request URL.
- **Backend.** Like the listener, the WebSocket runs on the NIO backend of
  `kyo-net` on the JVM, and on `epoll` when the program forces it by name.

`ClientSocket.close` sends a Close frame and waits up to `closeWait` (5
seconds) for the Close frame of the server. The transport answers a Ping of
the server with a Pong.

### The client transport on Scala.js

`FetchTransport` is the transport of a Scala.js program in a browser, in
Node.js, and in Bun. The suite runs it in Chromium, Node.js 24 and Bun 1.4;
Node.js has the `WebSocket` global from version 22. It sends negotiate with `fetch` and opens
the socket with the `WebSocket` global, and it needs no module of Node.js.

```scala
val connection: HubConnection < (Scope & Async & Abort[ClientError]) =
  HubConnection.connect(url, handlers, options)(using FetchTransport())
```

- **The token goes in the URL.** A `WebSocket` of these hosts takes no request
  header, so the WebSocket URL holds the token in `access_token`. Negotiate
  still sends the bearer header.
- **One origin in a browser.** The server sends no CORS header, so a page
  reaches only a hub of its own origin. [Serve the page beside the
  hub](#serve-pages-beside-the-hub) to give both one origin.
- **A WebSocket that does not open gives no status.** The host does not say
  whether the server refused the upgrade or was not there, so the start fails
  with `ClientError.WebSocketFailed(None, …)`. The JVM transport gives the
  status.
- **Failures hold no text of an error.** They hold the name of the error,
  such as `TypeError`, because its message can hold the URL.
- **No size bound for one message.** The host reads a whole message before it
  gives it. `ClientOptions.maxMessageSize` bounds each hub message after the
  read.
- **A message that is not text ends the socket.** The transport closes it with
  the code 1000, the one standard code that a script may send.
- **A close does not wait.** `ClientSocket.close` ends the socket at once.
- **A slow server slows a write.** A write waits while more than 1 MiB waits
  unsent, so an upload stream does not fill the memory.
- **A negotiate that is interrupted is not stopped.** `fetch` stops only with
  a third global, so the transport drops the response when it comes.

### The client transport on Scala Native

The module [signalr-client-net](../modules/signalr-client-net.md) has
`KyoNetTransport` for Scala Native on Linux. It behaves as the JVM
transport does, apart from these points:

- **Linux only.** On macOS each negotiate and each open fails with the cause
  `UnsupportedNetBackend`, because the published `kyo-net` 1.0.0-RC7 opens no
  connection there ([getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283)).
- **Backend.** The client runs on `epoll`.
  `io_uring` is refused: it keeps the descriptor of a closed connection whose
  peer does not read. When your program names no backend, the client chooses
  `epoll` before `kyo-net` loads.
- **One choice for a process.** `kyo-net` chooses its backend one time, at its
  first use, so the choice also holds for other code of your program. If your
  program uses `kyo-http` or `kyo-net` before it starts a connection, and it
  was linked with liburing, set `KYO_NET_BACKEND=epoll` or the system property
  `kyo.net.backend`. The connection fails otherwise, with the cause
  `UnsupportedNetBackend`.
- **Trusted certificates.** They are the certificate files that the linked
  OpenSSL uses by default, and the bundle files of the system.
  `SSL_CERT_FILE` and `SSL_CERT_DIR` add to them. They take none away, so you
  cannot limit the trust to your own authority with them.
- **OpenSSL at run time.** The program needs the OpenSSL libraries that it was
  linked with.

## What is not in this slice

- A client transport for Scala Native on macOS and on Windows. The connection core
  runs there over a `ClientTransport` that you supply.
- A listener for Scala.js, and one for Scala Native on macOS and on Windows.
- Compatibility runs against ASP.NET Core, the .NET client, and
  `@microsoft/signalr`. They are [J3.3](signalr-compatibility.md).
- Automatic reconnect, MessagePack, Server-Sent Events, and long polling.
