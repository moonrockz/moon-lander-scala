package moonrockz.lander.signalr.compat

import java.io.{InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** The value of `Sec-WebSocket-Key` of an upgrade request: the Base64 text of 16 bytes (RFC 6455,
  * section 4.1). Only `parse` makes one, so another header value, or an accept value, is no key.
  */
final case class WebSocketKey private (text: String) derives CanEqual

object WebSocketKey:
  /** The key with this text, when it is the Base64 text of 16 bytes. */
  def parse(text: String): Option[WebSocketKey] =
    try if Base64.getDecoder.decode(text).length == 16 then Some(new WebSocketKey(text)) else None
    catch case _: IllegalArgumentException => None

/** The value of `Sec-WebSocket-Accept` that answers a key. Only `of` makes one. */
final case class WebSocketAccept private (text: String) derives CanEqual

object WebSocketAccept:
  private val Guid = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

  /** The accept value for `key`: the Base64 text of the SHA-1 hash of the key and a fixed GUID. */
  def of(key: WebSocketKey): WebSocketAccept =
    val digest = MessageDigest.getInstance("SHA-1")
    new WebSocketAccept(
      Base64.getEncoder.encodeToString(
        digest.digest((key.text + Guid).getBytes(StandardCharsets.US_ASCII))
      )
    )

/** A server that accepts a WebSocket and then stays silent, for the silent leg of the suite.
  *
  * It is a plain socket server of the JDK with the upgrade of RFC 6455. It uses no module of this
  * port for the server side, so a fault of our server cannot hide a fault of a client. It answers
  * no negotiate request, no Ping and no Close frame.
  */
final class SilentServer private (private val mute: ServerSocket, private val quiet: ServerSocket):
  private val open = ConcurrentHashMap.newKeySet[Socket]()

  /** The port whose server sends nothing after the WebSocket opened. */
  def mutePort: Int = mute.getLocalPort

  /** The port whose server answers the handshake request and sends nothing more. */
  def quietPort: Int = quiet.getLocalPort

  /** End both listeners and each connection. */
  def close(): Unit =
    SilentServer.quietly(mute.close())
    SilentServer.quietly(quiet.close())
    open.forEach(socket => SilentServer.quietly(socket.close()))

  private def accept(listener: ServerSocket, mode: SilentServer.Mode): Unit =
    val work: Runnable = () =>
      try
        while true do
          val socket = listener.accept()
          open.add(socket)
          // A close that ran while this socket was accepted did not see it.
          if listener.isClosed then SilentServer.quietly(socket.close())
          SilentServer.daemon(s"silent-${mode.toString.toLowerCase}") { () =>
            try SilentServer.serve(socket, mode)
            catch case _: java.io.IOException => ()
            finally
              SilentServer.quietly(socket.close())
              val _ = open.remove(socket)
          }
      // The listener was closed.
      catch case _: java.io.IOException => ()
    SilentServer.daemon(s"silent-accept-${mode.toString.toLowerCase}")(work)
  end accept
end SilentServer

object SilentServer:
  /** What a server does after it accepted the WebSocket. */
  enum Mode derives CanEqual:
    /** Nothing. */
    case Mute

    /** It answers the handshake request, and then nothing. */
    case Quiet

  /** Most bytes of a request head. */
  private val HeadLimit = 16 * 1024

  /** The handshake response of SignalR, `{}` and the record separator, as one text frame of a
    * server.
    */
  private val HandshakeAnswer: Array[Byte] = Array(0x81.toByte, 0x03, '{'.toByte, '}'.toByte, 0x1e)

  /** Bind both ports on the loopback address and start to accept. */
  def start(): SilentServer =
    val loopback = InetAddress.getByName("127.0.0.1")
    val mute = new ServerSocket(0, 50, loopback)
    val quiet =
      try new ServerSocket(0, 50, loopback)
      catch
        case error: java.io.IOException =>
          quietly(mute.close())
          throw error
    val server = new SilentServer(mute, quiet)
    server.accept(server.mute, Mode.Mute)
    server.accept(server.quiet, Mode.Quiet)
    server

  private def quietly(body: => Unit): Unit =
    try body
    catch case _: java.io.IOException => ()

  private def daemon(name: String)(work: Runnable): Unit =
    val thread = new Thread(work, name)
    thread.setDaemon(true)
    thread.start()

  /** The key of an upgrade request in a request head, in any letter case of the header name. None
    * when the head has no such header, or its value is no key.
    */
  def keyOf(head: String): Option[WebSocketKey] =
    head
      .split("\r\n")
      .iterator
      .map(_.split(":", 2))
      .collectFirst {
        case Array(name, value) if name.trim.equalsIgnoreCase("Sec-WebSocket-Key") => value.trim
      }
      .flatMap(WebSocketKey.parse)

  /** Read a request head, to the empty line. None when the peer ended or sent too much. */
  private def readHead(in: InputStream): Option[String] =
    val bytes = new java.io.ByteArrayOutputStream()
    // `ending` counts how much of the empty line at the end of a head was read: CR LF CR LF.
    def loop(ending: Int): Option[String] =
      if ending == 4 then Some(bytes.toString(StandardCharsets.US_ASCII))
      else if bytes.size() >= HeadLimit then None
      else
        val next = in.read()
        if next < 0 then None
        else
          bytes.write(next)
          val wanted = if ending % 2 == 0 then '\r' else '\n'
          loop(if next == wanted then ending + 1 else if next == '\r' then 1 else 0)
    loop(0)

  /** Read and drop what the peer sends, until it ends. */
  private def drain(in: InputStream): Unit =
    val buffer = new Array[Byte](4096)
    while in.read(buffer) >= 0 do ()

  private def write(out: OutputStream, text: String): Unit =
    out.write(text.getBytes(StandardCharsets.US_ASCII))
    out.flush()

  private def serve(socket: Socket, mode: Mode): Unit =
    val in = socket.getInputStream
    val out = socket.getOutputStream
    readHead(in).flatMap(keyOf) match
      case None =>
        write(out, "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
      case Some(key) =>
        write(
          out,
          "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            s"Sec-WebSocket-Accept: ${WebSocketAccept.of(key).text}\r\n\r\n"
        )
        mode match
          case Mode.Mute => drain(in)
          case Mode.Quiet =>
            // The first byte of the client is of its handshake request, so the answer follows it.
            if in.read() >= 0 then
              out.write(HandshakeAnswer)
              out.flush()
              drain(in)
    end match
  end serve
end SilentServer

/** The silent server as a program: it writes `ready <mute port> <quiet port>`, the line of a hub
  * program, and ends when its standard input ends.
  */
object SilentProgram:
  def main(args: Array[String]): Unit =
    val server = SilentServer.start()
    val ready = for
      mute <- Port.parse(server.mutePort.toString)
      quiet <- Port.parse(server.quietPort.toString)
    yield ReportLine.Ready(mute, quiet)
    ready match
      case None =>
        server.close()
        java.lang.System.exit(1)
      case Some(line) =>
        java.lang.System.out.println(ReportLine.render(line))
        java.lang.System.out.flush()
        // The runner holds the other end, so the end of a runner that was killed ends this too.
        try while java.lang.System.in.read() >= 0 do ()
        catch case _: java.io.IOException => ()
        server.close()
        java.lang.System.exit(0)
  end main
end SilentProgram
