package moonrockz.lander.signalr.server

import java.io.IOException
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets
import kyo.{Absent, Chunk, Present}
import moonrockz.lander.signalr.wire.WebSocketWire

/** One HTTP response as a raw client read it. */
final case class RawResponse(status: Int, headers: Vector[(String, String)], body: Array[Byte]):
  /** First value of the header `name`, which is compared without case. */
  def header(name: String): Option[String] =
    headers.collectFirst { case (key, value) if key.equalsIgnoreCase(name) => value }

  def text: String = new String(body, StandardCharsets.UTF_8)

/** How a read to the end of a connection finished. */
final case class ReadEnd(bytes: Long, endOfStream: Boolean, detail: String)

/** A blocking TCP client for tests of the listener. It writes exactly the bytes a test gives it and
  * reads exactly what the server sent, so a test sees the wire and not what an HTTP library makes
  * of it. Each read fails after `readTimeoutMillis`, so a test fails where it would wait forever.
  * One thread reads at a time.
  */
final class RawClient private (socket: Socket):
  private val in = socket.getInputStream
  private val out = socket.getOutputStream
  private var held: Chunk[Byte] = Chunk.empty

  /** Write `bytes` as they are. A second thread can write while the first one reads. */
  def write(bytes: Array[Byte]): Unit =
    out.synchronized {
      out.write(bytes)
      out.flush()
    }

  /** Write `text` as ISO-8859-1 bytes. */
  def send(text: String): Unit = write(text.getBytes(StandardCharsets.ISO_8859_1))

  /** Read more bytes into the buffer. Gives `false` at the end of the stream. */
  private def fill(): Boolean =
    val buffer = new Array[Byte](RawClient.ReadBytes)
    val count = in.read(buffer)
    if count < 0 then false
    else
      held = held.concat(Chunk.from(java.util.Arrays.copyOf(buffer, count)))
      true

  private def take(count: Int): Array[Byte] =
    while held.length < count do
      if !fill() then throw new IOException(s"The stream ended ${count - held.length} bytes early.")
    val out = held.take(count).toArray
    held = held.drop(count)
    out

  /** Read the head of one response: the status line and the headers. */
  def readHead(): RawResponse =
    def end: Int = RawClient.indexOf(held.toArray, RawClient.HeadEnd)
    while end < 0 do
      if !fill() then
        throw new IOException(
          s"The stream ended inside a response head after ${held.length} bytes."
        )
    val head = new String(take(end + RawClient.HeadEnd.length), StandardCharsets.ISO_8859_1)
    val lines = head.split("\r\n").toVector
    val status = lines.head.split(" ")(1).toInt
    val headers = lines.tail.filter(_.nonEmpty).map { line =>
      val colon = line.indexOf(':')
      line.take(colon) -> line.drop(colon + 1).trim
    }
    RawResponse(status, headers, Array.emptyByteArray)
  end readHead

  /** Read exactly `length` bytes of a body. */
  def readBody(length: Int): Array[Byte] = take(length)

  /** Read one response with the body that its `Content-Length` names. */
  def readResponse(): RawResponse =
    val head = readHead()
    val length = head.header("content-length").fold(0)(_.toInt)
    head.copy(body = readBody(length))

  /** Count the bytes up to the end of the connection, without keeping them. */
  def readToEnd(): ReadEnd =
    val buffer = new Array[Byte](RawClient.ReadBytes)
    var total = held.length.toLong
    held = Chunk.empty
    var result: Option[ReadEnd] = None
    while result.isEmpty do
      try
        val count = in.read(buffer)
        if count < 0 then result = Some(ReadEnd(total, endOfStream = true, "end of stream"))
        else total += count
      catch
        case error: IOException =>
          result = Some(ReadEnd(total, endOfStream = false, error.getClass.getSimpleName))
    result.getOrElse(ReadEnd(total, endOfStream = false, "no result"))

  /** Ask for a WebSocket at `target` and give the head of the answer. */
  def upgrade(target: String, headers: Vector[(String, String)] = Vector.empty): RawResponse =
    val extra = headers.map { case (name, value) => s"$name: $value\r\n" }.mkString
    send(
      s"GET $target HTTP/1.1\r\nHost: ${RawClient.Host}\r\nUpgrade: websocket\r\n" +
        s"Connection: Upgrade\r\nSec-WebSocket-Version: 13\r\n" +
        s"Sec-WebSocket-Key: ${RawClient.SocketKey}\r\n$extra\r\n"
    )
    readHead()

  /** Write one frame. A client frame is masked; `masked = false` breaks the protocol on purpose. */
  def sendFrame(
      opcode: Int,
      payload: Array[Byte],
      fin: Boolean = true,
      masked: Boolean = true
  ): Unit =
    val key = if masked then Present(Chunk.from(RawClient.MaskKey)) else Absent
    write(WebSocketWire.encode(opcode, Chunk.from(payload), fin, key).toArray)

  /** Write one text message in one frame. */
  def sendText(text: String): Unit =
    sendFrame(WebSocketWire.Text, text.getBytes(StandardCharsets.UTF_8))

  /** Read one frame of the server. */
  def readFrame(): WebSocketWire.Decoded.Frame =
    var frame: Option[WebSocketWire.Decoded.Frame] = None
    while frame.isEmpty do
      WebSocketWire.decode(held, RawClient.MaxFrame, expectMasked = false) match
        case found: WebSocketWire.Decoded.Frame =>
          held = held.drop(found.length)
          frame = Some(found)
        case WebSocketWire.Decoded.Incomplete =>
          if !fill() then throw new IOException("The stream ended inside a WebSocket frame.")
        case WebSocketWire.Decoded.Invalid(code, detail) =>
          throw new IOException(s"The server sent a frame that is not valid: ${code.value} $detail")
    frame.getOrElse(throw new IOException("no frame"))

  /** Read one text message that came in one frame. */
  def readText(): String =
    val frame = readFrame()
    if frame.opcode != WebSocketWire.Text || !frame.fin then
      throw new IOException(s"Expected one text frame, got opcode ${frame.opcode}.")
    new String(frame.payload.toArray, StandardCharsets.UTF_8)

  /** Number of bytes that arrived and that no one read yet. This does not wait. */
  def arrived: Int = in.available()

  /** Close the socket of the client. */
  def close(): Unit = socket.close()
end RawClient

object RawClient:
  /** Host header of each request the client builds itself. */
  val Host: String = "loopback.test"

  /** The sample key of RFC 6455, section 1.3. */
  val SocketKey: String = "dGhlIHNhbXBsZSBub25jZQ=="

  /** The accept value RFC 6455 gives for `SocketKey`. */
  val SocketAccept: String = "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="

  private val MaskKey: Array[Byte] = Array[Byte](0x37, 0xfa.toByte, 0x21, 0x3d)
  private val HeadEnd: Array[Byte] = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)
  private val ReadBytes = 65536
  private val MaxFrame = 64 * 1024 * 1024

  private def indexOf(bytes: Array[Byte], pattern: Array[Byte]): Int =
    var at = 0
    var found = -1
    while found < 0 && at + pattern.length <= bytes.length do
      var same = 0
      while same < pattern.length && bytes(at + same) == pattern(same) do same += 1
      if same == pattern.length then found = at else at += 1
    found

  /** Connect to a loopback port. */
  def connect(port: Int, readTimeoutMillis: Int = 20000): RawClient =
    val socket = new Socket()
    socket.connect(new InetSocketAddress("127.0.0.1", port), readTimeoutMillis)
    socket.setSoTimeout(readTimeoutMillis)
    socket.setTcpNoDelay(true)
    new RawClient(socket)
end RawClient
