package moonrockz.lander.signalr.client

import moonrockz.lander.signalr.{AccessToken, HubUrl}
import scala.scalajs.js

/** What a WebSocket of the host tells the transport. A host calls these from its own callbacks, and
  * none of them throws.
  */
trait WebSocketEvents:
  def opened(): Unit
  def text(text: String): Unit
  def notText(): Unit
  def failed(): Unit
  def closed(code: Option[Int]): Unit

/** One WebSocket of the host. */
trait WebSocketHandle:
  /** The bytes that the socket took and has not sent. */
  def waitingBytes: Double

  /** Write one text message. */
  def send(text: String): Unit

  /** Close with the code 1000, the one standard code that a script may send. */
  def close(): Unit

/** The two things that `FetchTransport` needs of its host. It takes the parsed URL and the token as
  * values, so a URL text with a token exists only inside the host.
  */
trait WebHost:
  /** Send `POST` to `url` with an empty body and the bearer token, and give the status and the body
    * of the response.
    */
  def post(url: HubUrl, bearer: Option[AccessToken]): js.Promise[NegotiateHttpResponse]

  /** A new WebSocket to `url`, whose events go to `events`. No event comes before this returns. */
  def webSocket(url: HubUrl, events: WebSocketEvents): WebSocketHandle

object WebHost:
  /** Run a callback of the host. What it throws ends there: an exception in a callback of a
    * WebSocket ends a Node.js process.
    */
  private def guarded(body: => Unit): Unit =
    try body
    catch case _: Throwable => ()

  /** The globals `fetch` and `WebSocket` of a browser, of Node.js or of Bun. The one place of the
    * transport that reads a global.
    */
  val global: WebHost = new WebHost:
    def post(url: HubUrl, bearer: Option[AccessToken]): js.Promise[NegotiateHttpResponse] =
      val headers = js.Dictionary[String]()
      bearer.foreach(token => headers("Authorization") = s"Bearer ${token.expose}")
      // The connection core follows a SignalR redirect itself, so an HTTP redirect is an answer.
      val init = js.Dynamic.literal(
        method = "POST",
        body = "",
        headers = headers,
        redirect = "manual",
        cache = "no-store"
      )
      js.Dynamic.global
        .fetch(url.render, init)
        .asInstanceOf[js.Promise[js.Dynamic]]
        .`then`[NegotiateHttpResponse] { (response: js.Dynamic) =>
          val status = response.status.asInstanceOf[Int]
          response
            .text()
            .asInstanceOf[js.Promise[String]]
            .`then`[NegotiateHttpResponse]((body: String) =>
              new NegotiateHttpResponse(status, body)
            ): js.Thenable[NegotiateHttpResponse]
        }
    end post

    def webSocket(url: HubUrl, events: WebSocketEvents): WebSocketHandle =
      val socket = js.Dynamic.newInstance(js.Dynamic.global.WebSocket)(url.renderWebSocket)
      socket.onopen = (_: js.Any) => guarded(events.opened())
      socket.onmessage = (event: js.Dynamic) =>
        guarded {
          if js.typeOf(event.data) == "string" then events.text(event.data.asInstanceOf[String])
          else events.notText()
        }
      // Nothing of the event is read: in Bun its message holds the URL.
      socket.onerror = (_: js.Any) => guarded(events.failed())
      socket.onclose = (event: js.Dynamic) =>
        guarded {
          val code = event.code
          events.closed(if js.typeOf(code) == "number" then Some(code.asInstanceOf[Int]) else None)
        }
      new WebSocketHandle:
        def waitingBytes: Double = socket.bufferedAmount.asInstanceOf[Double]
        def send(text: String): Unit =
          val _ = socket.send(text)
        def close(): Unit =
          val _ = socket.close(1000)
    end webSocket
end WebHost
