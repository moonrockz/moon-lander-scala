package moonrockz.lander.signalr.client

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.Deadline
import moonrockz.lander.signalr.{AccessToken, HubUrl, SignalRTimeDefaults}

/** `ClientTransport` on `kyo-http` (JVM): `HttpClient` for negotiate and `HttpClient.webSocket` for
  * the socket.
  *
  * The transport does not follow a redirect and has no request time limit of its own, because the
  * connection core follows a SignalR redirect itself and bounds each step with
  * `ClientOptions.handshakeTimeout`. A failure holds the class name of the `kyo-http` error and
  * never its text, because that text can hold the request URL.
  *
  * @param closeWait
  *   How long `ClientSocket.close` waits for the server to end the socket after the Close frame.
  */
final class KyoHttpTransport(closeWait: TimeLimit = SignalRTimeDefaults.CloseGrace)
    extends ClientTransport:
  import KyoHttpTransport.*

  /** `kyo-http` sends request headers on the WebSocket upgrade. */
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
  ): ClientSocket < (Async & Abort[TransportFailure]) =
    for
      opened <- Fiber.Promise.init[Result[TransportFailure, HttpWebSocket], Any]
      release <- Fiber.Promise.init[Unit, Any]
      handed <- AtomicBoolean.init(false)
      // `HttpClient.webSocket` lends the socket to a function, so the loan runs on its own fiber
      // until `close` completes `release`.
      loan <- Fiber.initUnscoped(session(url, bearer, opened, release))
      result <- Sync.ensure(handed.get.map(done => if done then () else loan.interrupt.unit)) {
        opened.get.map(result => handed.set(true).andThen(result))
      }
      socket <- Abort.get(result)
      // One fiber waits for the end of the peer for the whole life of the socket, and nothing
      // interrupts it. Each `close` waits on this fiber through `uninterruptible`: an interrupted
      // wait on `onPeerClose` itself would complete the promise of `kyo-http` with the interrupt.
      peerClosed <- Fiber.initUnscoped(socket.onPeerClose)
    yield KyoSocket(socket, release, peerClosed, closeWait)

  private def session(
      url: HubUrl,
      bearer: Option[AccessToken],
      opened: Fiber.Promise[Result[TransportFailure, HttpWebSocket], Any],
      release: Fiber.Promise[Unit, Any]
  ): Unit < Async =
    val loan = HttpClient.withConfig(clientConfig)(
      HttpClient.webSocket(url.renderWebSocket, headers(bearer), socketConfig) { socket =>
        opened.completeDiscard(Result.succeed(Result.succeed(socket))).andThen(release.get)
      }
    )
    Abort.run[HttpException](loan).map {
      case Result.Success(_) => ()
      case Result.Failure(error) =>
        opened.completeDiscard(Result.succeed(Result.fail(failure(error))))
      case Result.Panic(error) =>
        opened.completeDiscard(
          Result.succeed(Result.fail(TransportFailure.Unreachable(nameOf(error))))
        )
    }
  end session
end KyoHttpTransport

object KyoHttpTransport:
  /** The text `kyo-http` gives for an upgrade response that is not `101`. `KyoHttpTransportTest`
    * pins it, so a Kyo upgrade that changes the text fails a test.
    */
  private val RefusedUpgrade = """expected 101, got: HTTP/1\.[01] (\d{3})""".r.unanchored

  private[client] val UpgradeFailedPrefix = "HttpWebSocket upgrade failed"

  private val clientConfig: HttpClientConfig =
    HttpClientConfig(timeout = Duration.Infinity, followRedirects = false)

  /** A buffer of zero makes each queue of the socket a rendezvous. `kyo-http` closes the inbound
    * queue when the peer ends the socket and drops what the queue still holds, so with a larger
    * buffer the last messages before a Close frame can be lost.
    */
  private val socketConfig: HttpWebSocket.Config = HttpWebSocket.Config(bufferSize = 0)

  private def headers(bearer: Option[AccessToken]): Seq[(String, String)] =
    bearer.fold(Seq.empty)(token => Seq("Authorization" -> s"Bearer ${token.expose}"))

  private def nameOf(error: Throwable): String = error.getClass.getSimpleName

  /** The status of a refused upgrade, read from the detail text of the `kyo-http` error. */
  private[client] def refusedStatus(detail: String): Option[Int] = detail match
    case RefusedUpgrade(status) => status.toIntOption
    case _ => None

  private[client] def failure(error: HttpException): TransportFailure = error match
    case refused: HttpWebSocketHandshakeException =>
      TransportFailure.Rejected(Some(refused.status))
    case status: HttpStatusException => TransportFailure.Rejected(Some(status.status.code))
    case protocol: HttpProtocolException if protocol.detail.startsWith(UpgradeFailedPrefix) =>
      TransportFailure.Rejected(refusedStatus(protocol.detail))
    case _: HttpConnectionException | _: HttpTimeoutException =>
      TransportFailure.Unreachable(nameOf(error))
    case other => TransportFailure.Malformed(nameOf(other))

  /** One open `kyo-http` WebSocket. */
  final private class KyoSocket(
      socket: HttpWebSocket,
      release: Fiber.Promise[Unit, Any],
      peerClosed: Fiber[Unit, Any],
      closeWait: TimeLimit
  ) extends ClientSocket:
    def receive: ClientSocketEvent < Async =
      Abort.run[Closed](socket.take()).map {
        case Result.Success(HttpWebSocket.Payload.Text(text)) => ClientSocketEvent.Text(text)
        case Result.Success(_) =>
          // The JSON hub protocol has text messages only.
          socket.close(UnsupportedData, "").andThen(ClientSocketEvent.Closed(Some(UnsupportedData)))
        case _ =>
          socket.closeReason.map(reason => ClientSocketEvent.Closed(reason.map(_._1).toOption))
      }

    def send(text: String): Boolean < Async =
      Abort.run[Closed](socket.put(HttpWebSocket.Payload.Text(text))).map(_.isSuccess)

    /** Send the Close frame, wait for the server to end the socket, and end the loan. The wait is
      * what lets `kyo-http` write the Close frame: the loan ends the writer at once.
      *
      * The loan ends whatever the close met: a failure inside `kyo-http` is contained, and an
      * interrupt of the closing fiber ends the loan without the wait.
      */
    def close: Unit < Async =
      release.done.map {
        case true => ()
        case false =>
          val closing = socket.closeReason
            .map(reason =>
              if reason.isEmpty then socket.close(NormalClosure, "")
              else socket.close(reason.get._1, "")
            )
            .andThen(Deadline.within(closeWait)(peerClosed.uninterruptible.map(_.get)))
          Sync.ensure(release.completeUnitDiscard)(Abort.run[Throwable](closing).unit)
      }
  end KyoSocket

  private val NormalClosure = 1000
  private val UnsupportedData = 1003
end KyoHttpTransport
