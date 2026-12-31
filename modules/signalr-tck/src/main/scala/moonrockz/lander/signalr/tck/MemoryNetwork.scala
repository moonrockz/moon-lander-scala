package moonrockz.lander.signalr.tck

import kyo.{Hub as _, *}
import moonrockz.lander.hubs.Hub
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.wire.CloseCode
// `kyo-http` brings its own `kyo.HttpMethod` and `kyo.HttpRequest` on the JVM, so the hub request
// values are imported by name.
import moonrockz.lander.signalr.{HttpMethod, HttpRequest}
import moonrockz.lander.signalr.client.*
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.testkit.Names

/** The client side of a WebSocket that a test drives by hand. It can also do what a typed client
  * never does.
  */
trait TestSocket extends ClientSocket:
  /** Write one binary message. Gives `false` once the socket ended. */
  def sendBinary: Boolean < Async

  /** End the socket with no close frame, as a lost connection does. */
  def break: Unit < Async

/** What a served hub did with one raw request. */
enum Answer:
  case Responded(status: Int, headers: Vector[(String, String)], body: Chunk[Byte])
  case Upgraded(socket: TestSocket)

/** One served hub: a typed client path, and a raw path for requests a typed client never sends. */
trait Served:
  /** The endpoint behind the served address. */
  def endpoint: HubEndpoint

  /** URL of the hub for a client. */
  def url: HubUrl

  /** Transport of a client of this hub. */
  def transport: ClientTransport

  /** Send one request as it is and give what came back. An upgraded socket closes when the scope
    * ends.
    */
  def exchange(request: HttpRequest, body: Chunk[Byte] = Chunk.empty): Answer < (Scope & Async)

/** A way to serve a hub for the network contracts: in memory, or on a loopback socket. */
trait NetworkFixture:
  /** Serve `hub` until the scope ends. */
  def serve(hub: Hub, options: ServerOptions, entropy: Entropy): Served < (Scope & Async)

/** Bounded queue with one reader. `put` waits for room, `force` never waits, and a sealed queue
  * refuses each `put` while its reader still gets every item.
  *
  * Each `put` that waits for room waits on one shared promise, through a fiber that an interrupt
  * cannot reach: an interrupt of one waiting writer must not end the wait of the others.
  */
final private[tck] class MemoryQueue[A] private (
    private val capacity: Int,
    private val ref: AtomicRef[MemoryQueue.State[A]]
):
  /** Add an item when there is room. Gives `false` once the queue is sealed. */
  def put(item: A): Boolean < Async =
    ref.get.map { state =>
      if state.isSealed then false
      else if state.count < capacity then
        ref
          .compareAndSet(
            state,
            state.copy(items = state.items.enqueue(item), count = state.count + 1)
          )
          .map {
            case true => state.readers.completeUnitDiscard.andThen(true)
            case false => put(item)
          }
      else state.writers.uninterruptible.map(_.get).andThen(put(item))
    }

  /** Add an item whatever the bound and the seal say. */
  def force(item: A): Unit < Sync =
    ref.get.map { state =>
      ref
        .compareAndSet(
          state,
          state.copy(items = state.items.enqueue(item), count = state.count + 1)
        )
        .map {
          case true => state.readers.completeUnitDiscard
          case false => force(item)
        }
    }

  /** Refuse each later `put`, and release each `put` that waits for room. */
  def seal: Unit < Sync =
    ref.get.map { state =>
      ref.compareAndSet(state, state.copy(isSealed = true)).map {
        case true => state.writers.completeUnitDiscard
        case false => seal
      }
    }

  /** Take the oldest item, or wait for one. */
  def take: A < Async =
    Fiber.Promise.init[Unit, Any].map { fresh =>
      ref.get.map { state =>
        state.items.dequeueOption match
          case Some((head, rest)) =>
            ref
              .compareAndSet(
                state,
                state.copy(items = rest, count = state.count - 1, writers = fresh)
              )
              .map {
                case true => state.writers.completeUnitDiscard.andThen(head)
                case false => take
              }
          case None =>
            ref.compareAndSet(state, state.copy(readers = fresh)).map {
              case true => fresh.get.andThen(take)
              case false => take
            }
      }
    }
end MemoryQueue

private[tck] object MemoryQueue:
  final case class State[A](
      items: scala.collection.immutable.Queue[A],
      count: Int,
      isSealed: Boolean,
      readers: Fiber.Promise[Unit, Any],
      writers: Fiber.Promise[Unit, Any]
  )

  def init[A](capacity: Int): MemoryQueue[A] < Sync =
    for
      readers <- Fiber.Promise.init[Unit, Any]
      writers <- Fiber.Promise.init[Unit, Any]
      ref <- AtomicRef.init(
        State(scala.collection.immutable.Queue.empty[A], 0, false, readers, writers)
      )
    yield new MemoryQueue(capacity, ref)
end MemoryQueue

/** An in-memory WebSocket: the client side and the server side of one link.
  *
  * Each direction holds at most `capacity` messages, so a side that does not read makes the other
  * side wait in `send`, as a socket does. The end of the link always reaches both sides, after the
  * messages that were written before it.
  */
final class MemoryLink private (
    private val up: MemoryQueue[SocketEvent],
    private val down: MemoryQueue[ClientSocketEvent],
    private val ended: AtomicBoolean,
    private val serverEnd: AtomicRef[Maybe[SocketEvent]],
    private val clientEnd: AtomicRef[Maybe[ClientSocketEvent]]
):
  private def end(toServer: SocketEvent, toClient: ClientSocketEvent): Unit < Sync =
    ended.compareAndSet(false, true).map {
      case false => ()
      case true =>
        up.seal.andThen(down.seal).andThen(up.force(toServer)).andThen(down.force(toClient))
    }

  /** The client side of the link. */
  val client: TestSocket = new TestSocket:
    def receive: ClientSocketEvent < Async =
      clientEnd.get.map {
        case Present(event) => event
        case Absent =>
          down.take.map {
            case closed: ClientSocketEvent.Closed => clientEnd.set(Present(closed)).andThen(closed)
            case other => other
          }
      }
    def send(text: String): Boolean < Async = up.put(SocketEvent.Text(text))
    def close: Unit < Async =
      end(SocketEvent.Closed(1000, ""), ClientSocketEvent.Closed(Some(1000)))
    def sendBinary: Boolean < Async = up.put(SocketEvent.Binary)
    def break: Unit < Async = end(SocketEvent.Closed(1006, ""), ClientSocketEvent.Closed(None))

  /** The server side of the link. */
  val server: TextSocket = new TextSocket:
    def receive: SocketEvent < Async =
      serverEnd.get.map {
        case Present(event) => event
        case Absent =>
          up.take.map {
            case closed: SocketEvent.Closed => serverEnd.set(Present(closed)).andThen(closed)
            case other => other
          }
      }
    def send(text: String): Boolean < Async = down.put(ClientSocketEvent.Text(text))
    def close(code: CloseCode, reason: String): Unit < Async =
      end(SocketEvent.Closed(code.value, reason), ClientSocketEvent.Closed(Some(code.value)))
    def abort: Unit < Async = end(SocketEvent.Closed(1006, ""), ClientSocketEvent.Closed(None))

  /** The server side of the link as a socket that a test drives by hand, for a test that plays the
    * server of a real client.
    */
  val serverSide: TestSocket = new TestSocket:
    def receive: ClientSocketEvent < Async =
      server.receive.map {
        case SocketEvent.Text(text) => ClientSocketEvent.Text(text)
        case SocketEvent.Binary => receive
        case SocketEvent.Closed(code, _) =>
          ClientSocketEvent.Closed(if code == 1006 then None else Some(code))
      }
    def send(text: String): Boolean < Async = server.send(text)
    def close: Unit < Async = server.close(CloseCode.Normal, "")
    def sendBinary: Boolean < Async = false
    def break: Unit < Async = MemoryLink.this.break

  /** Write one binary message from the client side. Gives `false` once the link ended. */
  def sendBinary: Boolean < Async = client.sendBinary

  /** Break the link: both sides see the end with no close frame. */
  def break: Unit < Sync = end(SocketEvent.Closed(1006, ""), ClientSocketEvent.Closed(None))

  /** True once either side ended the link, or it broke. */
  def isEnded: Boolean < Sync = ended.get
end MemoryLink

object MemoryLink:
  /** Messages one direction of a link holds before `send` waits. */
  val DefaultCapacity: Int = 16

  /** Make an open link. */
  def init(capacity: Int = DefaultCapacity): MemoryLink < Sync =
    for
      up <- MemoryQueue.init[SocketEvent](capacity)
      down <- MemoryQueue.init[ClientSocketEvent](capacity)
      // two-state: the link is open until one side ends it. `serverEnd` and `clientEnd` say what each
      // side already read, which comes later than the end itself.
      ended <- AtomicBoolean.init(false)
      serverEnd <- AtomicRef.init(Maybe.empty[SocketEvent])
      clientEnd <- AtomicRef.init(Maybe.empty[ClientSocketEvent])
    yield new MemoryLink(up, down, ended, serverEnd, clientEnd)
end MemoryLink

/** Serves a hub with no socket: a request value goes straight to `HubEndpoint.handle`, and an
  * upgrade runs the hub session over a `MemoryLink`. It runs on JVM, Scala.js, and Scala Native.
  */
object MemoryNetwork extends NetworkFixture:
  /** Host name of every in-memory hub URL. */
  val Host: String = "memory.test"

  def serve(hub: Hub, options: ServerOptions, entropy: Entropy): Served < (Scope & Async) =
    for
      started <- HubEndpoint.start(hub, options, entropy)
      sessions <- MemoryQueue.init[() => Unit < Async](1)
      // A Kyo fiber inherits the scope of the fiber that starts it. Each hub session therefore
      // starts from this fiber of the server, so it ends with the server and not with the scope
      // of the client that asked for the upgrade.
      _ <- Fiber.init(runSessions(sessions))
    yield
      val address = Names.url(s"http://$Host${options.endpoint.value}")
      new MemoryServed(started, address, sessions)

  private def runSessions(sessions: MemoryQueue[() => Unit < Async]): Unit < Async =
    sessions.take.map(session => Fiber.initUnscoped(session()).andThen(runSessions(sessions)))

  /** A WebSocket upgrade request for `url`, as a client transport sends it. */
  def upgradeRequest(
      url: HubUrl,
      bearer: Option[AccessToken] = None
  ): Result[HttpRequestError, HttpRequest] =
    HttpRequest.parse(
      HttpMethod.Get,
      url.requestTarget,
      Vector(
        "host" -> url.host,
        "upgrade" -> "websocket",
        "connection" -> "Upgrade",
        "sec-websocket-version" -> "13",
        "sec-websocket-key" -> "dGhlIHNhbXBsZSBub25jZQ=="
      ) ++ authorization(bearer)
    )

  /** A negotiate request for `url`, as a client transport sends it. */
  def negotiateRequest(
      url: HubUrl,
      bearer: Option[AccessToken] = None
  ): Result[HttpRequestError, HttpRequest] =
    HttpRequest.parse(
      HttpMethod.Post,
      url.requestTarget,
      Vector("host" -> url.host, "content-length" -> "0") ++ authorization(bearer)
    )

  private def authorization(bearer: Option[AccessToken]): Vector[(String, String)] =
    bearer.map(token => "authorization" -> s"Bearer ${token.expose}").toVector

  final private class MemoryServed(
      val endpoint: HubEndpoint,
      val url: HubUrl,
      sessions: MemoryQueue[() => Unit < Async]
  ) extends Served:
    /** Run the hub session of an upgrade on a fiber of the server. It ends with the link, the hub,
      * or the server.
      */
    private def upgraded(session: TextSocket => Unit < Async): MemoryLink < Sync =
      MemoryLink.init().map { link =>
        sessions.force(() => session(link.server)).andThen(link)
      }

    val transport: ClientTransport = new ClientTransport:
      val headerAuthorization: Boolean = true

      def negotiate(
          url: HubUrl,
          bearer: Option[AccessToken]
      ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) =
        negotiateRequest(url, bearer) match
          case Result.Success(request) =>
            endpoint.handle(request).map {
              case Decision.Respond(response) =>
                Utf8.decode(response.body) match
                  case Some(text) => new NegotiateHttpResponse(response.status, text)
                  case None => Abort.fail(TransportFailure.Malformed("The body is not UTF-8."))
              case Decision.Upgrade(session) =>
                upgraded(session)
                  .map(_.client.close)
                  .andThen(
                    Abort
                      .fail(TransportFailure.Malformed("The server upgraded a negotiate request."))
                  )
            }
          case _ => Abort.fail(TransportFailure.Malformed("The negotiate URL makes no request."))

      def open(
          url: HubUrl,
          bearer: Option[AccessToken]
      ): ClientSocket < (Scope & Async & Abort[TransportFailure]) =
        upgradeRequest(url, bearer) match
          case Result.Success(request) =>
            endpoint.handle(request).map {
              case Decision.Respond(response) =>
                Abort.fail(TransportFailure.Rejected(Some(response.status)))
              case Decision.Upgrade(session) =>
                Scope.acquireRelease(upgraded(session).map(_.client))(_.close)
            }
          case _ => Abort.fail(TransportFailure.Malformed("The WebSocket URL makes no request."))

    def exchange(request: HttpRequest, body: Chunk[Byte]): Answer < (Scope & Async) =
      endpoint.handle(request).map {
        case Decision.Respond(response) =>
          Answer.Responded(response.status, response.headers, response.body)
        case Decision.Upgrade(session) =>
          upgraded(session).map { link =>
            Scope.ensure(link.client.close).andThen(Answer.Upgraded(link.client))
          }
      }
  end MemoryServed
end MemoryNetwork
