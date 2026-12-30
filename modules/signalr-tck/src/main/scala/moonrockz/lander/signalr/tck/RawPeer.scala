package moonrockz.lander.signalr.tck

import kyo.*
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpMethod` and `kyo.HttpRequest` on the JVM, so the hub request
// values are imported by name.
import moonrockz.lander.signalr.{HttpMethod, HttpRequest}
import moonrockz.lander.signalr.client.*

/** Request values that a contract sends by hand. Each one has a `host` header, as a listener needs.
  */
object Requests:
  /** Host header of each request. */
  val Host: String = "hub.test"

  /** The headers of a version 13 WebSocket upgrade, with the sample key of RFC 6455. */
  val UpgradeHeaders: Vector[(String, String)] = Vector(
    "upgrade" -> "websocket",
    "connection" -> "Upgrade",
    "sec-websocket-version" -> "13",
    "sec-websocket-key" -> "dGhlIHNhbXBsZSBub25jZQ=="
  )

  /** A request with `method`, `target`, and `headers` after the `host` header. */
  def of(method: HttpMethod, target: String, headers: (String, String)*): HttpRequest =
    HttpRequest
      .parse(method, target, ("host" -> Host) +: headers.toVector)
      .getOrElse(sys.error(s"The test request ${method.name} is not valid."))

  def get(target: String, headers: (String, String)*): HttpRequest =
    of(HttpMethod.Get, target, headers*)

  /** A `POST` with no body. */
  def post(target: String, headers: (String, String)*): HttpRequest =
    of(HttpMethod.Post, target, (("content-length" -> "0") +: headers)*)

  /** A WebSocket upgrade request for `target`. */
  def upgrade(target: String, headers: (String, String)*): HttpRequest =
    of(HttpMethod.Get, target, (UpgradeHeaders ++ headers)*)

  /** The bearer header of `token`. */
  def bearer(token: String): (String, String) = "authorization" -> s"Bearer $token"
end Requests

/** A hub client that a test drives one hub protocol message at a time, over a `TestSocket`. One
  * fiber reads from a peer at a time.
  */
final class RawPeer private (
    /** The socket under the peer. */
    val socket: TestSocket,
    private val state: AtomicRef[RawPeer.State]
):
  import RawPeer.State

  /** Send a text as it is. Gives `false` once the socket ended. */
  def sendText(text: String): Boolean < Async = socket.send(text)

  /** Send one hub message with its record separator. */
  def send(message: HubMessage): Boolean < Async = socket.send(message.toFrame.text)

  /** Invoke `target` with an invocation ID, so the server answers with a Completion. */
  def invoke(id: String, target: String, arguments: HubValue*): Boolean < Async =
    send(
      HubMessage.Invocation(
        Some(RawPeer.invocation(id)),
        RawPeer.method(target),
        arguments.toVector
      )
    )

  /** Invoke `target` with no invocation ID, so the server sends no answer. */
  def post(target: String, arguments: HubValue*): Boolean < Async =
    send(HubMessage.Invocation(None, RawPeer.method(target), arguments.toVector))

  /** Start the stream `target`. */
  def stream(id: String, target: String, arguments: HubValue*): Boolean < Async =
    send(
      HubMessage.StreamInvocation(
        RawPeer.invocation(id),
        RawPeer.method(target),
        arguments.toVector
      )
    )

  /** The next hub protocol text with no record separator, or the end of the socket. */
  def nextText: Either[ClientSocketEvent.Closed, String] < Async =
    state.get.map { current =>
      current.ready.headOption match
        case Some(text) =>
          state.set(current.copy(ready = current.ready.tail)).andThen(Right(text))
        case None =>
          socket.receive.map {
            case ClientSocketEvent.Text(chunk) =>
              val (buffer, texts) = current.buffer.push(chunk)
              state.set(State(buffer, texts)).andThen(nextText)
            case closed: ClientSocketEvent.Closed => Left(closed)
          }
    }

  /** The next hub message. The step fails at the end of the socket and at a text that is no hub
    * message.
    */
  def message: HubMessage < Async =
    nextText.map {
      case Right(text) =>
        HubMessage.parse(text) match
          case Result.Success(parsed) => parsed
          case other => RawPeer.broken(s"The server sent a text that is no hub message: $other")
      case Left(closed) =>
        RawPeer.broken(s"The socket ended where a hub message was expected: $closed")
    }

  /** Complete the JSON handshake. The test fails when the server does not accept it. */
  def handshake: Unit < Async =
    socket.send(HandshakeRequest.JsonV1.toFrame.text).andThen(nextText).map {
      case Right("{}") => ()
      case other => RawPeer.broken(s"The handshake was not accepted: $other")
    }

  /** Read to the end of the socket. Gives the texts on the way and the close code. */
  def texts: (Vector[String], Option[Int]) < Async =
    def loop(seen: Vector[String]): (Vector[String], Option[Int]) < Async =
      nextText.map {
        case Left(ClientSocketEvent.Closed(code)) => (seen, code)
        case Right(text) => loop(seen :+ text)
      }
    loop(Vector.empty)

  /** Read to the end of the socket. Gives the hub messages on the way and the close code. */
  def drain: (Vector[HubMessage], Option[Int]) < Async =
    texts.map { case (seen, code) =>
      val parsed = seen.map(text => HubMessage.parse(text))
      parsed.collectFirst { case failed if !failed.isSuccess => failed } match
        case Some(failed) =>
          RawPeer.broken(s"The server sent a text that is no hub message: $failed")
        case None => (parsed.flatMap(_.toMaybe.toOption), code)
    }
end RawPeer

object RawPeer:
  final private case class State(buffer: FrameBuffer, ready: Vector[String])

  /** End the test: the server did not do what the step needs. */
  private def broken(detail: String): Nothing < Sync =
    Abort.panic(new IllegalStateException(detail))

  private def invocation(id: String): InvocationId =
    InvocationId.parse(id).getOrElse(sys.error(s"The invocation ID $id is not valid."))

  private def method(name: String): MethodName =
    MethodName.parse(name).getOrElse(sys.error(s"The method name $name is not valid."))

  /** A peer over an open socket. */
  def over(socket: TestSocket): RawPeer < Sync =
    AtomicRef.init(State(FrameBuffer.Empty, Vector.empty)).map(new RawPeer(socket, _))

  /** Send `request` and give the response. The test fails when the server upgrades. */
  def respond(served: Served, request: HttpRequest): Answer.Responded < (Scope & Async) =
    served.exchange(request).map {
      case responded: Answer.Responded => responded
      case _: Answer.Upgraded =>
        RawPeer.broken(s"The server upgraded a request that expects a response.")
    }

  /** Send `request` and give the status of the response. */
  def status(served: Served, request: HttpRequest): Int < (Scope & Async) =
    respond(served, request).map(_.status)

  /** Send the upgrade `request` and give a peer over the WebSocket. The test fails when the server
    * answers with a response.
    */
  def open(served: Served, request: HttpRequest): RawPeer < (Scope & Async) =
    served.exchange(request).map {
      case Answer.Upgraded(socket) => over(socket)
      case Answer.Responded(code, _, _) =>
        RawPeer.broken(s"The server answered $code and did not upgrade.")
    }

  /** Negotiate at `target` and give the connection of the response. */
  def negotiate(
      served: Served,
      target: String,
      headers: (String, String)*
  ): NegotiatedConnection < (Scope & Async) =
    respond(served, Requests.post(target, headers*)).map { answer =>
      val text = Utf8.decode(answer.body).getOrElse("")
      NegotiateResponse.parse(text) match
        case Result.Success(NegotiateResponse.Connection(connection)) if answer.status == 200 =>
          connection
        case other =>
          RawPeer.broken(s"The negotiate response ${answer.status} holds no connection: $other")
    }

  /** Negotiate version 1, open the WebSocket with the token, and complete the handshake. */
  def connect(served: Served, headers: (String, String)*): RawPeer < (Scope & Async) =
    val path = served.url.requestTarget
    for
      connection <- negotiate(served, s"$path/negotiate?negotiateVersion=1", headers*)
      peer <- open(served, Requests.upgrade(s"$path?id=${connection.transportId}", headers*))
      _ <- peer.handshake
    yield peer
end RawPeer
