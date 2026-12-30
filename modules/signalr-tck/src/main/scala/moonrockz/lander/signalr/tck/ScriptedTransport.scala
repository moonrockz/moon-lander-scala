package moonrockz.lander.signalr.tck

import kyo.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.client.*

/** One request that a client gave its transport. The URL texts hold tokens, as a transport sees
  * them.
  */
enum Sent derives CanEqual:
  case Negotiate(url: String, bearer: Option[String])
  case Open(url: String, bearer: Option[String])

/** A client transport that a test scripts. It records each request and answers it from two
  * functions, which get the number of the request of that kind, from 0, and the request.
  *
  * An opened WebSocket is the client side of a `MemoryLink`; the test plays the server on
  * `MemoryLink.serverSide`.
  */
final class ScriptedTransport private (
    val headerAuthorization: Boolean,
    negotiateStep: (Int, Sent.Negotiate) => Either[TransportFailure, NegotiateHttpResponse],
    openStep: (Int, Sent.Open) => Either[TransportFailure, MemoryLink],
    log: AtomicRef[Vector[Sent]]
) extends ClientTransport:
  /** Every request so far, oldest first. */
  def sent: Vector[Sent] < Sync = log.get

  private def record(entry: Sent): Vector[Sent] < Sync = log.updateAndGet(_ :+ entry)

  def negotiate(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): NegotiateHttpResponse < (Async & Abort[TransportFailure]) =
    val entry: Sent.Negotiate = Sent.Negotiate(url.render, bearer.map(_.expose))
    record(entry).map { all =>
      val index = all.count(_.isInstanceOf[Sent.Negotiate]) - 1
      Abort.get(negotiateStep(index, entry))
    }

  def open(
      url: HubUrl,
      bearer: Option[AccessToken]
  ): ClientSocket < (Scope & Async & Abort[TransportFailure]) =
    val entry: Sent.Open = Sent.Open(url.renderWebSocket, bearer.map(_.expose))
    record(entry).map { all =>
      val index = all.count(_.isInstanceOf[Sent.Open]) - 1
      Scope.acquireRelease(Abort.get(openStep(index, entry)).map(_.client))(_.close)
    }
end ScriptedTransport

object ScriptedTransport:
  /** A `200` negotiate response with `body`. */
  def ok(body: String): Either[TransportFailure, NegotiateHttpResponse] =
    Right(new NegotiateHttpResponse(200, body))

  /** A version 1 negotiate response for the connection ID and the token. */
  def connection(
      connectionId: String,
      token: String
  ): Either[TransportFailure, NegotiateHttpResponse] =
    ok(
      s"""{"negotiateVersion":1,"connectionId":"$connectionId","connectionToken":"$token",""" +
        """"availableTransports":[{"transport":"WebSockets","transferFormats":["Text","Binary"]}]}"""
    )

  /** A negotiate response that redirects to `url` with an access token. */
  def redirect(url: String, accessToken: String): Either[TransportFailure, NegotiateHttpResponse] =
    ok(s"""{"url":"$url","accessToken":"$accessToken"}""")

  /** Make a scripted transport. With no `negotiate` function each negotiate request gets the
    * connection `c1` with the token `t1`.
    */
  def init(
      open: (Int, Sent.Open) => Either[TransportFailure, MemoryLink],
      negotiate: (Int, Sent.Negotiate) => Either[TransportFailure, NegotiateHttpResponse] =
        (_, _) => connection("c1", "t1"),
      headerAuthorization: Boolean = true
  ): ScriptedTransport < Sync =
    AtomicRef
      .init(Vector.empty[Sent])
      .map(new ScriptedTransport(headerAuthorization, negotiate, open, _))
end ScriptedTransport
