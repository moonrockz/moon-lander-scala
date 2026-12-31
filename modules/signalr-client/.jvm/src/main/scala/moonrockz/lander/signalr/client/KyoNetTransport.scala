package moonrockz.lander.signalr.client

import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference
import kyo.*
import kyo.net.{Connection, NetConfig, NetException, NetPlatform, NetTlsConfig}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.{AccessToken, HubUrl, SignalRTimeDefaults, SizeLimit}
import moonrockz.lander.signalr.client.wire.{ClientLink, WireEntropy, WireSocket}

/** `ClientTransport` on Kyo (JVM): `HttpClient` of `kyo-http` for negotiate, and a WebSocket of
  * this module over a `kyo-net` connection.
  *
  * The WebSocket is `wire.WireSocket`. It reads a message that the server sends in fragments, as
  * ASP.NET Core does for a message of a few kilobytes. A `https` or `wss` URL connects with TLS,
  * with the trust store of the platform and with host name verification.
  *
  * The transport does not follow a redirect and sets no time limit of its own, because the
  * connection core follows a SignalR redirect itself and bounds each step with
  * `ClientOptions.handshakeTimeout`. A failure holds the class name of an error and never its text,
  * because that text can hold the request URL.
  *
  * The WebSocket runs on the NIO backend of `kyo-net`, and on `epoll` when the program forced it by
  * name, as the listener of `moon-lander-signalr-server` does.
  *
  * @param closeWait
  *   How long `ClientSocket.close` waits for the Close frame of the server.
  * @param maxMessage
  *   Most bytes of one received message, over all its fragments. A larger message ends the socket
  *   with the close code `1009`.
  */
final class KyoNetTransport private[client] (
    closeWait: TimeLimit,
    maxMessage: SizeLimit,
    tls: NetTlsConfig
) extends ClientTransport:
  import KyoNetTransport.*

  def this(
      closeWait: TimeLimit = SignalRTimeDefaults.CloseGrace,
      maxMessage: SizeLimit = SizeLimit.DefaultWebSocketMessage
  ) = this(closeWait, maxMessage, NetTlsConfig.default)

  /** The upgrade request of this transport carries request headers. */
  val headerAuthorization: Boolean = true

  def negotiate(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) =
    val request = HttpClient.withConfig(clientConfig)(
      HttpClient.postTextResponse(url.render, "", headers(bearer), failOnError = false)
    )
    Abort.run[HttpException](request).map {
      case Result.Success(response) =>
        NegotiateHttpResponse(response.status.code, response.fields.body)
      case Result.Failure(error) => Abort.fail(failure(error))
      case Result.Panic(error) => Abort.fail(TransportFailure.Unreachable(nameOf(error)))
    }

  def open(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): ClientSocket < (Scope & Async & Abort[TransportFailure]) =
    Sync.defer(NetPlatform.transport).map { transport =>
      checkBackend(transport.getClass.getName, sys.props.get(BackendProperty)) match
        case Present(refused) => Abort.fail(refused)
        case Absent =>
          // An IPv6 host has brackets in a URL and none in an address.
          val host = url.host.stripPrefix("[").stripSuffix("]")
          NetLink.init.map { link =>
            val connect = link.connect {
              if url.secure then
                transport.connectTls(host, url.effectivePort, tls, config = linkConfig).safe
              else transport.connect(host, url.effectivePort, config = linkConfig).safe
            }
            WireSocket.open(
              link,
              url,
              bearer,
              SecureWireEntropy,
              closeWait,
              maxMessage,
              prepare = connect
            )
          }
    }
end KyoNetTransport

object KyoNetTransport:
  /** Class of the `kyo-net` transport of the NIO backend. A test pins this name. */
  private[client] val NioTransportClass = "kyo.net.internal.NioTransport"

  /** System property that forces a `kyo-net` backend. */
  private[client] val BackendProperty = "kyo.net.backend"

  /** With a channel capacity of 1 the write pump takes the next span only after it wrote the
    * previous one in full, which is what `ClientLink.flushed` relies on.
    */
  private val linkConfig: NetConfig = NetConfig(channelCapacity = 1)

  private val clientConfig: HttpClientConfig =
    HttpClientConfig(timeout = Duration.Infinity, followRedirects = false)

  private def headers(bearer: Option[AccessToken]): Seq[(String, String)] =
    bearer.fold(Seq.empty)(token => Seq("Authorization" -> s"Bearer ${token.expose}"))

  private def nameOf(error: Throwable): String = error.getClass.getSimpleName

  private[client] def failure(error: HttpException): TransportFailure = error match
    case status: HttpStatusException => TransportFailure.Rejected(Some(status.status.code))
    case _: HttpConnectionException | _: HttpTimeoutException =>
      TransportFailure.Unreachable(nameOf(error))
    case other => TransportFailure.Malformed(nameOf(other))

  /** Refuse a `kyo-net` backend that the WebSocket is not proven on. The close of a connection
    * frees its descriptor at once on NIO and on `epoll`; on `io_uring` it does not.
    */
  private[client] def checkBackend(
      transportClass: String,
      forced: Option[String]
  ): Maybe[TransportFailure] =
    val forcedName = forced.map(_.trim.toLowerCase(java.util.Locale.ROOT)).filter(_.nonEmpty)
    if transportClass == NioTransportClass then Absent
    else if forcedName.contains("nio") || forcedName.contains("epoll") then Absent
    else Present(TransportFailure.Unreachable("UnsupportedNetBackend"))

  /** Random source of the operating system. */
  private object SecureWireEntropy extends WireEntropy:
    private val random = new SecureRandom()

    def bytes(count: Int): Chunk[Byte] < Sync =
      Sync.defer {
        val buffer = new Array[Byte](count)
        random.nextBytes(buffer)
        Chunk.from(buffer)
      }

  /** One `kyo-net` connection as a `ClientLink`.
    *
    * The link has one state, and it exists before its connection does. So the socket that owns the
    * link can close it at each step: a link that still connects closes the connection when it
    * arrives.
    */
  final private class NetLink(state: AtomicReference[NetLink.State]) extends ClientLink:
    import NetLink.State

    /** Run `use` with the connection, or give `absent` when the link has none. The state is read
      * when the effect runs, not when it is made.
      */
    private def withConnection[A](absent: A)(use: Connection => A < Async): A < Async =
      Sync.defer(state.get()).map {
        case State.Connected(connection) => use(connection)
        case _ => absent
      }

    def take: Maybe[Chunk[Byte]] < Async =
      withConnection(Maybe.empty[Chunk[Byte]]) { open =>
        Abort.run[Closed](open.inbound.safe.take).map {
          case Result.Success(bytes) =>
            if bytes.isEmpty then take else Present(Chunk.from(bytes.toArray))
          case _ => Absent
        }
      }

    def put(bytes: Chunk[Byte]): Boolean < Async =
      withConnection(false) { open =>
        Abort.run[Closed](open.outbound.safe.put(Span.fromUnsafe(bytes.toArray))).map(_.isSuccess)
      }

    // The second empty span is taken only once every byte before the first one is with the
    // operating system.
    def flushed: Boolean < Async =
      withConnection(false) { open =>
        Abort.run[Closed](open.outbound.safe.put(Span.empty[Byte])).map {
          case Result.Success(_) =>
            Abort.run[Closed](open.outbound.safe.put(Span.empty[Byte])).map(_.isSuccess)
          case _ => false
        }
      }

    def close: Unit < Sync = Sync.defer(closeNow())

    /** End the link now. An attempt that still runs is left to end by itself, and its connection is
      * shut when it arrives: an interrupt of the attempt would only take away the place where that
      * connection is seen.
      */
    def closeNow(): Unit =
      import AllowUnsafe.embrace.danger
      state.getAndSet(State.Closed) match
        case State.Connected(open) => NetLink.shut(open)
        case State.Connecting(attempt) =>
          attempt.unsafe.onComplete(_.foreach(late => NetLink.shut(late.eval)))
        case State.Idle | State.Closed => ()

    /** Start the connection and wait for it. The attempt exists only together with its place in the
      * state, so a close at any later step finds it.
      */
    def connect(
        start: AllowUnsafe ?=> Fiber[Connection, Abort[NetException]]
    ): Unit < (Async & Abort[TransportFailure]) =
      Sync.Unsafe
        .defer {
          state.get() match
            case State.Idle =>
              val attempt = start
              if state.compareAndSet(State.Idle, State.Connecting(attempt)) then Some(attempt)
              else
                attempt.unsafe.onComplete(_.foreach(late => NetLink.shut(late.eval)))
                None
            case _ => None
        }
        .map {
          case None => Abort.fail(TransportFailure.Unreachable("ConnectionClosed"))
          case Some(attempt) =>
            // The wait is masked: an interrupt of this fiber then leaves the attempt alone, and
            // `closeNow` shuts the connection when the attempt gives one.
            Abort.run[NetException](attempt.uninterruptible.map(_.get)).map {
              case Result.Success(arrived) =>
                Sync.defer(connected(arrived)).map {
                  case true => ()
                  case false => Abort.fail(TransportFailure.Unreachable("ConnectionClosed"))
                }
              case Result.Failure(error) =>
                Sync
                  .defer(closeNow())
                  .andThen(Abort.fail(TransportFailure.Unreachable(nameOf(error))))
              case Result.Panic(error) =>
                Sync
                  .defer(closeNow())
                  .andThen(Abort.fail(TransportFailure.Unreachable(nameOf(error))))
            }
        }

    /** Take the connection that arrived. A link that was closed meanwhile has shut it already. */
    private def connected(arrived: Connection): Boolean =
      state.get() match
        case connecting: State.Connecting =>
          state.compareAndSet(connecting, State.Connected(arrived))
        case _ => false
  end NetLink

  private object NetLink:
    enum State:
      case Idle
      case Connecting(attempt: Fiber[Connection, Abort[NetException]])
      case Connected(connection: Connection)
      case Closed

    def init: NetLink < Sync = Sync.defer(new NetLink(new AtomicReference[State](State.Idle)))

    /** Closing the outbound channel first makes `kyo-net` release the descriptor at once, also when
      * the server never reads.
      */
    def shut(connection: Connection)(using AllowUnsafe): Unit =
      val _ = connection.outbound.close()
      connection.close()
  end NetLink
end KyoNetTransport
