package moonrockz.lander.signalr.server

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean as JAtomicBoolean, AtomicInteger}
import kyo.{Hub as _, *}
import kyo.net.{Connection, NetConfig, NetException, NetPlatform}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.{DrainReport, Hub}
import moonrockz.lander.signalr.server.wire.{ByteLink, ConnectionLoop}

/** Random source of the operating system, for connection IDs and connection tokens. */
object SecureEntropy extends Entropy:
  private val random = new java.security.SecureRandom()

  def bytes(count: Int): Chunk[Byte] < Sync =
    Sync.defer {
      val out = new Array[Byte](math.max(0, count))
      random.nextBytes(out)
      Chunk.from(out)
    }

/** A hub endpoint bound to a TCP address on the JVM.
  *
  * The listener serves HTTP/1.1 requests and WebSocket connections for one hub endpoint and its
  * optional fallback. It has no TLS and no CORS handling. It runs until the scope of `bind` ends,
  * which stops the listener and ends every connection.
  */
final class HubServer private (
    /** The bound address, with the port that the operating system chose for port 0. */
    val address: BindAddress,
    /** The endpoint behind the listener. Its `runtime` sends to clients from outside a handler. */
    val endpoint: HubEndpoint,
    private val open: AtomicInteger
):
  /** Number of TCP connections the listener serves now. */
  def connections: Int < Sync = Sync.defer(open.get())

  /** Stop gracefully: answer `503` from now on, let open invocations finish within `drainLimit`,
    * and close every hub connection. The listener itself runs until its scope ends.
    */
  def stop(drainLimit: TimeLimit): DrainReport < Async = endpoint.stop(drainLimit)

object HubServer:
  /** Class of the `kyo-net` transport of the NIO backend. A test pins this name. */
  private[server] val NioTransportClass = "kyo.net.internal.NioTransport"

  /** System property that forces a `kyo-net` backend. */
  private[server] val BackendProperty = "kyo.net.backend"

  /** Decide whether the listener runs on the selected `kyo-net` backend.
    *
    * The listener is proven on NIO. It also runs when the program forced `nio` or `epoll` by name.
    * Any other backend, such as `io_uring` selected without a word by a native classifier artifact
    * on the class path, is refused, because the listener cannot confirm a close on it.
    */
  private[server] def checkBackend(
      transportClass: String,
      forced: Option[String]
  ): Result[ServerError, Unit] =
    val forcedName = forced.map(_.trim.toLowerCase).filter(_.nonEmpty)
    if transportClass == NioTransportClass then Result.succeed(())
    else if forcedName.contains("nio") || forcedName.contains("epoll") then Result.succeed(())
    else
      Result.fail(
        ServerError.UnsupportedBackend(
          s"The kyo-net transport is $transportClass. The hub server supports the nio backend; " +
            s"set -D$BackendProperty=nio, or force epoll by name."
        )
      )

  /** One accepted `kyo-net` connection as a byte link. The connection gives its place of the
    * connection limit back just before it closes.
    */
  final private class NetLink(
      connection: Connection,
      open: AtomicInteger,
      links: ConcurrentHashMap[NetLink, java.lang.Boolean]
  ) extends ByteLink:
    private val closed = new JAtomicBoolean(false)

    def take: Maybe[Chunk[Byte]] < Async =
      Abort.run[Closed](connection.inbound.safe.take).map {
        case Result.Success(bytes) =>
          if bytes.isEmpty then take else Present(Chunk.from(bytes.toArray))
        case _ => Absent
      }

    def put(bytes: Chunk[Byte]): Boolean < Async =
      Abort
        .run[Closed](connection.outbound.safe.put(Span.fromUnsafe(bytes.toArray)))
        .map(_.isSuccess)

    // With a channel capacity of 1 the write pump takes the next span only after it wrote the
    // previous one in full. The second empty span is therefore taken only once every byte before
    // the first one is with the operating system.
    def flushed: Boolean < Async =
      Abort.run[Closed](connection.outbound.safe.put(Span.empty[Byte])).map {
        case Result.Success(_) =>
          Abort.run[Closed](connection.outbound.safe.put(Span.empty[Byte])).map(_.isSuccess)
        case _ => false
      }

    def close: Unit < Async = Sync.defer(closeNow())

    /** End the connection now: closing the outbound channel first makes `kyo-net` release the
      * descriptor at once, also for a client that never reads.
      */
    def closeNow(): Unit =
      if closed.compareAndSet(false, true) then
        import AllowUnsafe.embrace.danger
        val _ = links.remove(this)
        val _ = open.decrementAndGet()
        val _ = connection.outbound.close()
        connection.close()
  end NetLink

  private def describe(error: Throwable): String =
    Option(error.getMessage).getOrElse(error.getClass.getName)

  /** Bind `address` and serve `hub` until the scope ends.
    *
    * The start fails with `ServerError.BindFailed`, which names the address, when the address
    * cannot be bound, and with `ServerError.UnsupportedBackend` when `kyo-net` selected a backend
    * the listener is not proven on. Time limits follow the `Clock` of the caller. `entropy` is the
    * random source of connection IDs and connection tokens; only a test replaces it.
    */
  def bind(
      address: BindAddress,
      hub: Hub,
      options: ServerOptions,
      listener: ListenerOptions = ListenerOptions(),
      entropy: Entropy = SecureEntropy
  ): HubServer < (Scope & Async & Abort[ServerError]) =
    Sync.defer(NetPlatform.transport).map { transport =>
      Abort.get(checkBackend(transport.getClass.getName, sys.props.get(BackendProperty))).andThen {
        for
          endpoint <- HubEndpoint.start(hub, options, entropy)
          clock <- Clock.get
          open = new AtomicInteger(0)
          links = new ConcurrentHashMap[NetLink, java.lang.Boolean]()
          stopped = new JAtomicBoolean(false)
          limit = listener.maxConnections.toInt
          accept = (connection: Connection) =>
            import AllowUnsafe.embrace.danger
            val link = new NetLink(connection, open, links)
            if stopped.get() || open.incrementAndGet() > limit then
              // The place was counted above unless the server stopped; `closeNow` gives it back.
              if stopped.get() then
                val _ = open.incrementAndGet()
              link.closeNow()
            else
              val _ = links.put(link, java.lang.Boolean.TRUE)
              // A connection accepted while the scope ends is closed here, not left open.
              if stopped.get() then link.closeNow()
              else
                val serve = Clock.let(clock) {
                  Sync.ensure(Sync.defer(link.closeNow()))(
                    ConnectionLoop.run(link, endpoint, listener, options.hub.handshakeTimeout)
                  )
                }
                val _ = Fiber.Unsafe.init(serve)
            end if
          bound <- Abort.run[NetException] {
            Sync.Unsafe
              .defer {
                transport.listen(
                  address.host,
                  address.port,
                  Backlog,
                  NetConfig(channelCapacity = 1)
                )(
                  accept
                )
              }
              .map(_.safe.get)
          }
          started <- (bound match
            case Result.Success(started) => started
            case Result.Failure(error) =>
              Abort.fail(ServerError.BindFailed(address, describe(error)))
            case Result.Panic(error) =>
              Abort.fail(ServerError.BindFailed(address, describe(error)))
          ): kyo.net.Listener < Abort[ServerError]
          _ <- Scope.ensure {
            Sync.Unsafe.defer {
              stopped.set(true)
              started.close()
              links.keySet().toArray(new Array[NetLink](0)).foreach(_.closeNow())
            }
          }
          actual <- Abort.get(
            BindAddress
              .of(address.host, started.port)
              .mapFailure(error => ServerError.BindFailed(address, error.message))
          )
        yield new HubServer(actual, endpoint, open)
      }
    }

  private val Backlog = 128
end HubServer
