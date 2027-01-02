package moonrockz.lander.signalr.server

import java.util.concurrent.atomic.AtomicReference
import kyo.{Hub as _, *}
import kyo.net.{Connection, NetConfig, NetException}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.{DrainReport, Hub}
import moonrockz.lander.signalr.CountLimit
import moonrockz.lander.signalr.server.wire.{ByteLink, ConnectionLoop}
import scala.annotation.tailrec

/** A hub endpoint bound to a TCP address, on the JVM and on Scala Native for Linux.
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
    private val links: HubServer.Links
):
  /** Number of TCP connections the listener serves now. */
  def connections: Int < Sync = Sync.defer(links.count)

  /** Stop gracefully: answer `503` from now on, let open invocations finish within `drainLimit`,
    * and close every hub connection. The listener itself runs until its scope ends.
    */
  def stop(drainLimit: TimeLimit): DrainReport < Async = endpoint.stop(drainLimit)

object HubServer:
  /** The life of the listener with the links that it serves. */
  private enum Listening:
    case Serving(links: Set[NetLink])

    /** The scope ended. No link can be added, so none can be left open. */
    case Stopped

  /** The links of one listener. A link has a place of the connection limit while it is in the set,
    * and whoever takes it out of the set closes its connection.
    */
  final private class Links(limit: CountLimit):
    private val state = new AtomicReference[Listening](Listening.Serving(Set.empty))

    def count: Int = state.get() match
      case Listening.Serving(links) => links.size
      case Listening.Stopped => 0

    /** Give `link` a place. `false` when the limit is reached or the listener stopped. */
    @tailrec def add(link: NetLink): Boolean = state.get() match
      case current @ Listening.Serving(links) if links.size < limit.toInt =>
        state.compareAndSet(current, Listening.Serving(links + link)) || add(link)
      case _ => false

    /** Take `link` out. `true` for the one caller that has to close it. */
    @tailrec def remove(link: NetLink): Boolean = state.get() match
      case current @ Listening.Serving(links) if links.contains(link) =>
        state.compareAndSet(current, Listening.Serving(links - link)) || remove(link)
      case _ => false

    /** Take every link out, and add none after that. */
    def stop(): Set[NetLink] = state.getAndSet(Listening.Stopped) match
      case Listening.Serving(links) => links
      case Listening.Stopped => Set.empty
  end Links

  /** One accepted `kyo-net` connection as a byte link. The connection gives its place of the
    * connection limit back just before it closes.
    */
  final private class NetLink(connection: Connection, links: Links) extends ByteLink:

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

    /** End the connection now, unless the server already did. */
    def closeNow(): Unit = if links.remove(this) then disconnect()

    /** Close the connection of a link that has no place. Closing the outbound channel first makes
      * `kyo-net` release the descriptor at once, also for a client that never reads.
      */
    def disconnect(): Unit =
      import AllowUnsafe.embrace.danger
      val _ = connection.outbound.close()
      connection.close()
  end NetLink

  private def describe(error: Throwable): String =
    Option(error.getMessage).getOrElse(error.getClass.getName)

  /** Bind `address` and serve `hub` until the scope ends. The port is free when the scope has
    * ended.
    *
    * The start fails with `ServerError.BindFailed`, which names the address, when the address
    * cannot be bound, and with `ServerError.UnsupportedBackend` when `kyo-net` selected a backend
    * the listener is not proven on, or has none for this system. Time limits follow the `Clock` of
    * the caller. `entropy` is the random source of connection IDs and connection tokens; only a
    * test replaces it.
    */
  def bind(
      address: BindAddress,
      hub: Hub,
      options: ServerOptions,
      listener: ListenerOptions = ListenerOptions(),
      entropy: Entropy = SecureEntropy
  ): HubServer < (Scope & Async & Abort[ServerError]) =
    for
      transport <- ServerHost.transport
      caller <- Clock.get
      clock = ServerHost.clockFor(caller)
      server <- Clock.let(clock) {
        for
          endpoint <- HubEndpoint.start(hub, options, entropy)
          links = new Links(listener.maxConnections)
          accept = (connection: Connection) =>
            import AllowUnsafe.embrace.danger
            val link = new NetLink(connection, links)
            if !links.add(link) then link.disconnect()
            else
              val serve = Clock.let(clock) {
                Sync.ensure(Sync.defer(link.closeNow()))(
                  ConnectionLoop.run(link, endpoint, listener, options.hub.handshakeTimeout)
                )
              }
              val _ = Fiber.Unsafe.init(serve)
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
            Sync.Unsafe
              .defer {
                val open = links.stop()
                started.close()
                open.foreach(_.disconnect())
                started.released
              }
              // `close` returns before the system releases the port. Until then a client can still
              // connect, and a new server cannot bind.
              .map(_.safe.get)
          }
          actual <- Abort.get(
            BindAddress
              .of(address.host, started.port)
              .mapFailure(error => ServerError.BindFailed(address, error.message))
          )
        yield new HubServer(actual, endpoint, links)
      }
    yield server

  private val Backlog = 128
end HubServer
