package moonrockz.lander.signalr.tck

import java.io.IOException
import kyo.{Hub as _, *}
import kyo.test.RunConfig
import moonrockz.lander.hubs.Hub
import moonrockz.lander.signalr.*
// `kyo-http` brings its own `kyo.HttpRequest` on the JVM, so the hub request is imported by name.
import moonrockz.lander.signalr.HttpRequest
import moonrockz.lander.signalr.client.*
import moonrockz.lander.signalr.server.*
import moonrockz.lander.signalr.server.wire.WebSocketWire

/** The network contracts on a loopback socket: a bound `HubServer`, a `KyoHttpTransport` client,
  * and a plain socket for the requests a typed client never sends.
  */
object LiveNetwork extends NetworkFixture:
  private val loopback: BindAddress =
    BindAddress.of("127.0.0.1", 0).getOrElse(sys.error("The loopback address is not valid."))

  def serve(hub: Hub, options: ServerOptions, entropy: Entropy): Served < (Scope & Async) =
    Abort.run[ServerError](HubServer.bind(loopback, hub, options, ListenerOptions(), entropy)).map {
      case Result.Success(server) => new LiveServed(server, options)
      case Result.Failure(error) => Abort.panic(new IllegalStateException(error.message))
      case Result.Panic(error) => Abort.panic(error)
    }

  final private class LiveServed(server: HubServer, options: ServerOptions) extends Served:
    val endpoint: HubEndpoint = server.endpoint

    val url: HubUrl = HubUrl
      .parse(s"http://${server.address}${options.endpoint.value}")
      .getOrElse(sys.error("The bound address does not make a hub URL."))

    val transport: ClientTransport = new KyoHttpTransport()

    def exchange(request: HttpRequest, body: Chunk[Byte]): Answer < (Scope & Async) =
      Scope
        .acquireRelease(Sync.defer(RawClient.connect(server.address.port)))(client =>
          Sync.defer(client.close())
        )
        .map { client =>
          Sync.defer {
            val sized =
              if body.isEmpty || request.header("content-length").isDefined then request.headers
              else request.headers :+ ("content-length" -> body.length.toString)
            val head = sized.map { case (name, value) => s"$name: $value\r\n" }.mkString
            client.send(s"${request.method.name} ${request.target} HTTP/1.1\r\n$head\r\n")
            if body.nonEmpty then client.write(body.toArray)
            val answer = client.readHead()
            if answer.status == 101 then Answer.Upgraded(new RawSocket(client))
            else
              val length = answer.header("content-length").fold(0)(_.toInt)
              val full = if length == 0 then answer else answer.copy(body = client.readBody(length))
              Answer.Responded(full.status, full.headers, Chunk.from(full.body))
          }
        }
  end LiveServed

  /** The client side of an upgraded plain socket. */
  final private class RawSocket(client: RawClient) extends TestSocket:
    def receive: ClientSocketEvent < Async =
      Sync.defer {
        try next()
        catch case _: IOException => ClientSocketEvent.Closed(None)
      }

    @scala.annotation.tailrec
    private def next(): ClientSocketEvent =
      val frame = client.readFrame()
      frame.opcode match
        case WebSocketWire.Text => ClientSocketEvent.Text(Utf8.decode(frame.payload).getOrElse(""))
        case WebSocketWire.Close =>
          val bytes = frame.payload.toArray
          val code =
            if bytes.length < 2 then None else Some(((bytes(0) & 0xff) << 8) | (bytes(1) & 0xff))
          ClientSocketEvent.Closed(code)
        case WebSocketWire.Ping =>
          client.sendFrame(WebSocketWire.Pong, frame.payload.toArray)
          next()
        case _ => next()

    def send(text: String): Boolean < Async =
      Sync.defer {
        try
          client.sendText(text)
          true
        catch case _: IOException => false
      }

    def sendBinary: Boolean < Async =
      Sync.defer {
        try
          client.sendFrame(WebSocketWire.Binary, Array[Byte](1, 2, 3))
          true
        catch case _: IOException => false
      }

    def break: Unit < Async = Sync.defer(client.close())

    def close: Unit < Async =
      Sync.defer {
        try
          client.sendFrame(
            WebSocketWire.Close,
            WebSocketWire.closePayload(WebSocketWire.NormalClosure, "").toArray
          )
        catch case _: IOException => ()
        client.close()
      }
  end RawSocket
end LiveNetwork

/** `SignalRNetworkContract` over a loopback socket, with `kyo-http` as the client. The cases run
  * one after another, because each one blocks a thread in a socket read.
  */
class LiveSignalRNetworkTckTest extends SignalRNetworkContract:
  override def config: RunConfig = super.config.sequential
  override val fixture: NetworkFixture = LiveNetwork
