package moonrockz.lander.signalr.client

import moonrockz.lander.signalr.{AccessToken, HubUrl}
import scala.scalajs.js

/** The close code that a host reports for a WebSocket that ended: 1000 to 4999. It can be a code
  * that no Close frame holds, such as 1006 for a connection that was lost. Only `of` makes one, so
  * an HTTP status or another number is no close code.
  */
final case class EndCode private (value: Int) derives CanEqual

object EndCode:
  /** The code with this number, when it is a close code. */
  def of(value: Int): Option[EndCode] =
    if value >= 1000 && value <= 4999 then Some(new EndCode(value)) else None

/** The bytes that a WebSocket took and has not sent: zero or more. Only `of` makes one, so a number
  * that is no amount is none.
  */
final case class UnsentBytes private (count: Double) derives CanEqual:
  def isMoreThan(limit: UnsentBytes): Boolean = count > limit.count

object UnsentBytes:
  /** The amount for what a host reports as `bufferedAmount`. A value that is no number, or one
    * below zero, counts as nothing unsent.
    */
  def of(reported: Double): UnsentBytes =
    new UnsentBytes(if reported.isNaN || reported < 0 then 0 else reported)

/** The `name` of an error of the host, such as `TypeError`. Only `of` makes one: the message of an
  * error can hold the URL with its token, and must never stand in its place.
  */
final case class ErrorName private (text: String) derives CanEqual

object ErrorName:
  private val Unnamed = new ErrorName("Error")

  /** A name is a word of letters and digits, as the names of the errors of JavaScript are. A `name`
    * of another shape could hold a URL.
    */
  private def isWord(text: String): Boolean =
    text.nonEmpty && text.length <= 64 &&
      text.forall(c => (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))

  /** The `name` of what a promise of the host was rejected with, or of what a call of the host
    * threw. Its message, its `cause` and each other property can hold the URL, so none is read. A
    * value with no name of the shape of a name has the name `Error`.
    */
  def of(error: Any): ErrorName =
    error match
      case js.JavaScriptException(thrown) => of(thrown)
      case _ =>
        val value = error.asInstanceOf[js.Dynamic]
        if js.typeOf(value) != "object" || value == null then Unnamed
        else if js.typeOf(value.name) == "string" && isWord(value.name.asInstanceOf[String]) then
          new ErrorName(value.name.asInstanceOf[String])
        else Unnamed
end ErrorName

/** What a WebSocket of the host tells the transport. A host calls these from its own callbacks.
  * None of them throws: the transport ends the socket when one of its own steps fails.
  */
trait WebSocketEvents:
  def opened(): Unit
  def text(text: String): Unit
  def notText(): Unit
  def failed(): Unit
  def closed(code: Option[EndCode]): Unit

/** One WebSocket of the host. */
trait WebSocketHandle:
  /** What the socket took and has not sent. */
  def unsent: UnsentBytes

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
    * WebSocket ends a Node.js process. The events of the transport throw nothing, so this covers
    * the read of the event object.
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
          events.closed(
            if js.typeOf(code) == "number" then EndCode.of(code.asInstanceOf[Double].toInt)
            else None
          )
        }
      new WebSocketHandle:
        def unsent: UnsentBytes =
          val amount = socket.bufferedAmount
          UnsentBytes.of(if js.typeOf(amount) == "number" then amount.asInstanceOf[Double] else 0)
        def send(text: String): Unit =
          val _ = socket.send(text)
        def close(): Unit =
          val _ = socket.close(1000)
    end webSocket
end WebHost
