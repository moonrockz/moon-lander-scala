package moonrockz.lander.signalr.server

import kyo.{Hub as _, *}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.wire.CloseCode

/** What a transport must do with one request. */
enum Decision:
  /** Write this response. */
  case Respond(response: HttpResponse)

  /** Upgrade to a WebSocket and run `session` with it.
    *
    * The transport must run `session` exactly once. If it cannot complete the upgrade, it must run
    * `session` with a socket that is already closed, so the endpoint frees the connection.
    *
    * The transport must run `session` on a fiber that lives as long as the server. A Kyo fiber
    * inherits the scope of the fiber that starts it, so a session started from the fiber of one
    * request ends when the scope of that request ends.
    */
  case Upgrade(session: TextSocket => Unit < Async)

/** What a WebSocket gave the server. */
enum SocketEvent derives CanEqual:
  case Text(text: String)
  case Binary
  case Closed(code: Int, reason: String)

/** Server-side port to one upgraded WebSocket.
  *
  * `send` is safe to call from one fiber while another fiber waits in `receive`. After `close`, or
  * after the peer ended the socket, `receive` gives `Closed` and `send` gives `false`.
  */
trait TextSocket:
  /** Wait for the next message, or for the end of the socket. */
  def receive: SocketEvent < Async

  /** Write one text message. Returns `false` once the socket is closed. */
  def send(text: String): Boolean < Async

  /** End the socket with a close code. A socket of a network can first have to wait for a client
    * that does not read.
    */
  def close(code: CloseCode, reason: String): Unit < Async

  /** End the socket now, with no close handshake and with no wait for a client that does not read.
    * A write that waits for the client ends with `false`.
    */
  def abort: Unit < Async
end TextSocket

/** One hub endpoint without a socket: it decides every request before any upgrade, and it runs the
  * hub session of each upgraded WebSocket. A listener, or a test, gives it request values.
  */
final class HubEndpoint private (
    val options: ServerOptions,
    val runtime: HubRuntime,
    private val entropy: Entropy,
    private val negotiationsRef: AtomicRef[Negotiations],
    private val drainingFlag: AtomicBoolean,
    private val bridgesRef: AtomicRef[Set[HubEndpoint.Bridge]]
):
  import HubEndpoint.*

  private def emit(event: ServerEvent): Unit < Sync =
    Abort.run[Nothing](Sync.defer(options.onEvent(event))).unit

  private def respond(request: HttpRequest, response: HttpResponse): Decision < Sync =
    emit(ServerEvent.Responded(request.method, request.redactedTarget, response.status))
      .andThen(Decision.Respond(response))

  private def refuse(request: HttpRequest, status: Int, reason: String): Decision < Sync =
    val shown = Redaction.text(reason, Redaction.secretsOf(request))
    emit(ServerEvent.Refused(request.redactedTarget, status, shown))
      .andThen(respond(request, HttpResponse.bare(status)))

  private def nowMillis: Long < Sync = Clock.now.map(_.toJava.toEpochMilli)

  private def modify[A, B](ref: AtomicRef[A])(f: A => (A, B)): B < Sync =
    def loop: B < Sync =
      ref.get.map { current =>
        val (next, out) = f(current)
        ref.compareAndSet(current, next).map {
          case true => out
          case false => loop
        }
      }
    loop

  /** Draw one identifier of 128 random bits, or `None` when the random source gives fewer. */
  private def drawIdentifier: Option[String] < Sync =
    entropy.bytes(Entropy.IdentifierBytes).map { bytes =>
      if bytes.length < Entropy.IdentifierBytes then None
      else Some(Entropy.identifierText(bytes))
    }

  private def drawConnectionId: Option[ConnectionId] < Sync =
    drawIdentifier.map(_.flatMap(text => parsed(ConnectionId.parse(text))))

  /** Draw a token that differs from the connection ID, with a bounded number of redraws. */
  private def drawToken(connectionId: ConnectionId, tries: Int): Option[ConnectionToken] < Sync =
    if tries <= 0 then None
    else
      drawIdentifier.map {
        case None => None
        case Some(text) if text == connectionId.value => drawToken(connectionId, tries - 1)
        case Some(text) => parsed(ConnectionToken.parse(text))
      }

  /** Decide one request.
    *
    * The order is fixed, and each step can end the request: `CONNECT` (`405`), the admission check
    * (`403`), routing (`404`, `405`), the WebSocket upgrade check (`400`), the drain (`503`), the
    * fallback (`500` when it fails), then credentials (`401`), the authenticator (`401`, `500`),
    * and the hub policy (`403`), then negotiate (`200`) or attach (`404`, `409`, or the upgrade).
    */
  def handle(request: HttpRequest): Decision < Async =
    if request.method == HttpMethod.Connect then respond(request, HttpResponse.bare(405))
    else
      Abort.run[Throwable](Sync.defer(options.admit(request))).map {
        case Result.Success(RequestAdmission.Admit) => route(request)
        case Result.Success(RequestAdmission.Deny(reason)) => refuse(request, 403, reason)
        case Result.Failure(error) =>
          refuse(request, 500, s"The admission check failed: ${describe(error)}")
        case Result.Panic(error) =>
          refuse(request, 500, s"The admission check failed: ${describe(error)}")
      }

  private def route(request: HttpRequest): Decision < Async =
    Route.of(options.endpoint, request) match
      case Route.MethodNotAllowed => respond(request, HttpResponse.bare(405))
      case Route.Other =>
        options.fallback match
          case None => respond(request, HttpResponse.bare(404))
          case Some(fallback) => whenServing(request)(runFallback(request, fallback))
      case Route.Negotiate(version) =>
        whenServing(request) {
          identify(request) { identity =>
            negotiate(request, version, identity)
          }
        }
      case Route.Connect(id) =>
        if !request.isWebSocketUpgrade then respond(request, HttpResponse.bare(400))
        else
          whenServing(request) {
            id match
              case Some(transportId) => attach(request, transportId)
              case None => identify(request)(identity => connectDirectly(request, identity))
          }

  private def whenServing(request: HttpRequest)(serve: => Decision < Async): Decision < Async =
    drainingFlag.get.map {
      case true => respond(request, HttpResponse.bare(503))
      case false => serve
    }

  private def runFallback(
      request: HttpRequest,
      fallback: HttpRequest => HttpResponse < (Async & Abort[Throwable])
  ): Decision < Async =
    def failed(error: Throwable): Decision < Sync =
      val shown = Redaction.text(describe(error), Redaction.secretsOf(request))
      emit(ServerEvent.FallbackFailed(request.redactedTarget, shown))
        .andThen(respond(request, HttpResponse.bare(500)))
    Abort.run[Throwable](Async.defer(fallback(request))).map {
      case Result.Success(response) => respond(request, response)
      case Result.Failure(error) => failed(error)
      case Result.Panic(error) => failed(error)
    }

  /** Read the credentials, run the authenticator, and apply the hub policy. */
  private def identify(request: HttpRequest)(
      accepted: Identity => Decision < Async
  ): Decision < Async =
    Credentials.from(request) match
      case Result.Success(credentials) =>
        val identity: Result[AuthRefused, Identity] < Async = options.authenticate match
          case None => Result.succeed(Identity.Anonymous)
          case Some(authenticator) =>
            Abort.run[AuthRefused](Async.defer(authenticator(credentials)))
        identity.map {
          case Result.Success(who) =>
            // The policy is program code: a policy that throws refuses the request, as a failed
            // authenticator does.
            Abort.run[Throwable](Sync.defer(options.authorize(who))).map {
              case Result.Success(true) => accepted(who)
              case Result.Success(false) =>
                refuse(request, 403, "The hub policy refused the identity of the request.")
              case Result.Failure(error) =>
                refuse(request, 500, s"The hub policy failed: ${describe(error)}")
              case Result.Panic(error) =>
                refuse(request, 500, s"The hub policy failed: ${describe(error)}")
            }
          case Result.Failure(AuthRefused(reason)) => refuse(request, 401, reason)
          case Result.Panic(error) =>
            refuse(request, 500, s"The authenticator failed: ${describe(error)}")
        }
      case _ => refuse(request, 401, "The access token of the request is not a valid token value.")

  private def negotiate(
      request: HttpRequest,
      version: NegotiateVersion,
      identity: Identity
  ): Decision < Async =
    drawConnectionId.map {
      case None => refuse(request, 500, WeakEntropy)
      case Some(connectionId) =>
        val token: Option[NegotiatedToken] < Sync = version match
          case NegotiateVersion.Version0 => Some(NegotiatedToken.Version0)
          case NegotiateVersion.Version1 =>
            drawToken(connectionId, TokenDraws).map(_.map(NegotiatedToken.Version1(_)))
        token.map {
          case None => refuse(request, 500, WeakEntropy)
          case Some(negotiated) =>
            val connection = NegotiatedConnection(
              connectionId,
              negotiated,
              Vector(AvailableTransport.WebSocketsDefault)
            )
            for
              now <- nowMillis
              _ <- negotiationsRef.updateAndGet(_.expire(now).add(connection, identity, now))
              decision <- respond(
                request,
                HttpResponse.json(NegotiateResponse.Connection(connection).toJsonText)
              )
            yield decision
        }
    }

  private def attach(request: HttpRequest, transportId: String): Decision < Async =
    nowMillis.map { now =>
      modify(negotiationsRef)(_.expire(now).attach(transportId, now)).map {
        case Lookup.NotFound => respond(request, HttpResponse.bare(404))
        case Lookup.InUse => respond(request, HttpResponse.bare(409))
        case Lookup.Found(connection, identity) =>
          upgrade(request, connection.connectionId, identity, negotiated = true)
      }
    }

  private def connectDirectly(request: HttpRequest, identity: Identity): Decision < Async =
    drawConnectionId.map {
      case None => refuse(request, 500, WeakEntropy)
      case Some(connectionId) => upgrade(request, connectionId, identity, negotiated = false)
    }

  private def upgrade(
      request: HttpRequest,
      connectionId: ConnectionId,
      identity: Identity,
      negotiated: Boolean
  ): Decision < Sync =
    // The tokens of the request stay with the session, so a text that the client sends later is
    // shown to the hub with them replaced.
    val secrets = Redaction.secretsOf(request)
    emit(ServerEvent.Upgraded(request.redactedTarget, connectionId)).andThen(
      Decision.Upgrade(socket => session(socket, connectionId, identity, negotiated, secrets))
    )

  /** Run the hub session of one WebSocket until either side ends, then free the connection. */
  private def session(
      socket: TextSocket,
      connectionId: ConnectionId,
      identity: Identity,
      negotiated: Boolean,
      secrets: Vector[String]
  ): Unit < Async =
    for
      done <- Fiber.Promise.init[Unit, Any]
      bridge = new Bridge(socket, done)
      _ <- bridgesRef.updateAndGet(_ + bridge)
      release: (Unit < Sync) =
        if negotiated then negotiationsRef.updateAndGet(_.release(connectionId)).unit else ()
      _ <- Sync.ensure(
        bridgesRef.updateAndGet(_ - bridge).andThen(release).andThen(done.completeUnitDiscard)
      )(runBridge(socket, connectionId, identity, secrets))
    yield ()

  private def runBridge(
      socket: TextSocket,
      connectionId: ConnectionId,
      identity: Identity,
      secrets: Vector[String]
  ): Unit < Async =
    runtime.connect(connectionId, identity, secrets).map { pipe =>
      // Socket to hub: text is hub protocol text; a binary message ends the session.
      def up: Unit < Async =
        socket.receive.map {
          case SocketEvent.Text(text) => pipe.sendChunk(text).andThen(up)
          case SocketEvent.Binary => pipe.protocolViolation(BinaryMessage).andThen(up)
          case SocketEvent.Closed(_, _) => pipe.closeTransport
        }

      // Hub to socket: every queued frame, then the end of the session.
      def down: Unit < Async =
        pipe.receiveFrame.map {
          case Some(frame) =>
            socket.send(frame.text).map {
              case true => down
              case false => pipe.closeTransport.andThen(drop)
            }
          case None => ()
        }

      // The socket is gone: read the queue to its end so the session can finish.
      def drop: Unit < Async =
        pipe.receiveFrame.map {
          case Some(_) => drop
          case None => ()
        }

      // An interrupted bridge, such as one of a listener whose scope ends, must not leave its hub
      // session waiting for the client timeout.
      Sync.ensure(Fiber.initUnscoped(pipe.closeTransport).unit) {
        Scope.run {
          for
            reader <- Fiber.init(up)
            _ <- down
            _ <- socket.close(CloseCode.Normal, "")
            _ <- reader.interruptAwait
          yield ()
        }
      }
    }

  /** Stop the endpoint gracefully.
    *
    * From now on a negotiate request, a WebSocket upgrade, and a fallback request get `503`. The
    * hub runtime drains within `drainLimit`. Each session then has `closeGrace` to write its last
    * messages and to close its socket; a socket that is still open after that is closed at once.
    */
  def stop(drainLimit: TimeLimit): DrainReport < Async =
    for
      _ <- drainingFlag.set(true)
      report <- runtime.drain(drainLimit)
      bridges <- bridgesRef.get.map(_.toVector)
      ended <- Deadline.within(options.closeGrace)(
        Kyo.foreachDiscard(bridges)(_.done.uninterruptible.map(_.get))
      )
      _ <- (if ended.isDefined then ()
            else Kyo.foreachDiscard(bridges)(_.socket.abort)): Unit < Async
    yield report

  /** True once `stop` was called. */
  def draining: Boolean < Sync = drainingFlag.get

  /** Number of negotiated connections that wait for their WebSocket. */
  def pendingNegotiations: Int < Sync =
    for
      now <- nowMillis
      current <- negotiationsRef.updateAndGet(_.expire(now))
    yield current.pending

  /** Invocations whose handlers have not finished. A call is counted until just after its answer
    * was queued, so a contract that saw the answer waits for this before it moves a virtual clock.
    */
  private[signalr] def openInvocations: Int < Sync = runtime.openInvocations

  /** How many waits for the end of a session were started. The close grace runs once a `stop` waits
    * here, so a test reads this before it moves a virtual clock.
    */
  private[server] def closeWaits: Int < Sync =
    bridgesRef.get.map(bridges => Kyo.foreach(bridges.toVector)(_.done.waiters).map(_.sum))
end HubEndpoint

object HubEndpoint:
  final private class Bridge(val socket: TextSocket, val done: Fiber.Promise[Unit, Any])

  private val TokenDraws = 8
  private val WeakEntropy =
    "The random source gave fewer than 128 bits, or the same identifier again and again."
  private val BinaryMessage =
    "A binary WebSocket message cannot carry the JSON hub protocol."

  private def parsed[E, A](result: Result[E, A]): Option[A] =
    result match
      case Result.Success(value) => Some(value)
      case _ => None

  private def describe(error: Throwable): String =
    Option(error.getMessage).getOrElse(error.getClass.getName)

  /** Start an endpoint for `hub`. The hub runtime stops when the scope ends; call `stop` first for
    * a graceful drain.
    */
  def start(
      hub: Hub,
      options: ServerOptions,
      entropy: Entropy
  ): HubEndpoint < (Scope & Async) =
    for
      runtime <- HubRuntime.start(hub, options.hub)
      negotiations <- AtomicRef.init(Negotiations.empty(options.negotiateTimeout))
      // two-state: the endpoint takes new requests until `stop`, and never again after it. A bridge
      // that was opened before can be there in both states, so `bridges` cannot contradict it.
      draining <- AtomicBoolean.init(false)
      bridges <- AtomicRef.init(Set.empty[Bridge])
    yield new HubEndpoint(options, runtime, entropy, negotiations, draining, bridges)
end HubEndpoint
