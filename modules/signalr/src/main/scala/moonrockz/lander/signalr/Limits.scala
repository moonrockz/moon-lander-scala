package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result
import moonrockz.lander.core.TimeLimit

/** Typed error returned when constructing a non-positive SignalR bound. */
enum LimitError derives CanEqual:
  case NotPositiveSize(bytes: Int)
  case NotPositiveDepth(levels: Int)
  case NotPositiveCount(count: Int)

  /** Human-readable explanation of the invalid bound. */
  def message: String = this match
    case NotPositiveSize(bytes) => s"SizeLimit must be positive, got $bytes bytes"
    case NotPositiveDepth(levels) => s"DepthLimit must be positive, got $levels levels"
    case NotPositiveCount(count) => s"CountLimit must be positive, got $count"

/** Positive maximum message size in UTF-8 bytes (default 32,768). */
opaque type SizeLimit = Int

object SizeLimit:
  /** Default ASP.NET Core SignalR maximum receive message size (32 KiB). */
  val DefaultMessageSize: SizeLimit = 32768

  /** Default bound of an HTTP request head read by the hub listener (16 KiB). */
  val DefaultRequestHead: SizeLimit = 16384

  /** Default bound of an HTTP request body read by the hub listener (64 KiB). */
  val DefaultRequestBody: SizeLimit = 65536

  /** Default bound of one WebSocket message joined from its fragments (1 MiB). */
  val DefaultWebSocketMessage: SizeLimit = 1048576

  given CanEqual[SizeLimit, SizeLimit] = CanEqual.derived
  given Ordering[SizeLimit] = Ordering.Int

  /** Parse a positive byte limit. */
  def bytes(count: Int): Result[LimitError, SizeLimit] =
    if count <= 0 then Result.fail(LimitError.NotPositiveSize(count))
    else Result.succeed(count)

  extension (limit: SizeLimit)
    /** Size bound in UTF-8 bytes. */
    def toBytes: Int = limit
end SizeLimit

/** Positive maximum JSON nesting depth in levels (default 64). */
opaque type DepthLimit = Int

object DepthLimit:
  /** Default ASP.NET Core SignalR maximum JSON nesting depth. */
  val DefaultMessageDepth: DepthLimit = 64

  given CanEqual[DepthLimit, DepthLimit] = CanEqual.derived
  given Ordering[DepthLimit] = Ordering.Int

  /** Parse a positive nesting depth limit. */
  def levels(count: Int): Result[LimitError, DepthLimit] =
    if count <= 0 then Result.fail(LimitError.NotPositiveDepth(count))
    else Result.succeed(count)

  extension (limit: DepthLimit)
    /** Maximum allowed nesting depth. */
    def toLevels: Int = limit
end DepthLimit

/** Positive count bound for outgoing queues, parallel calls, and upload buffers. */
opaque type CountLimit = Int

object CountLimit:
  /** Default bounded outgoing hub-to-client send queue depth per connection. */
  val DefaultOutgoingMessages: CountLimit = 128

  /** Default per-connection parallel hub invocations (sequential by default). */
  val DefaultParallelCalls: CountLimit = 1

  /** Default maximum concurrent open incoming upload streams per connection. */
  val DefaultUploadStreams: CountLimit = 1024

  /** Default maximum buffered items per incoming upload stream. */
  val DefaultUploadItems: CountLimit = 64

  /** Default maximum TCP connections that a hub listener serves at one time. */
  val DefaultConnections: CountLimit = 1000

  given CanEqual[CountLimit, CountLimit] = CanEqual.derived
  given Ordering[CountLimit] = Ordering.Int

  /** Parse a positive count limit. */
  def of(count: Int): Result[LimitError, CountLimit] =
    if count <= 0 then Result.fail(LimitError.NotPositiveCount(count))
    else Result.succeed(count)

  extension (limit: CountLimit)
    /** Positive count value. */
    def toInt: Int = limit
end CountLimit

/** Default SignalR timing bounds expressed with core `TimeLimit`. */
object SignalRTimeDefaults:
  private def mustSeconds(s: Int): TimeLimit =
    TimeLimit.ofSeconds(s.toLong).getOrElse(sys.error(s"invalid default seconds: $s"))

  /** Default keep-alive ping interval (15 seconds). */
  val KeepAlive: TimeLimit = mustSeconds(15)

  /** Default peer inactivity timeout (30 seconds). */
  val ClientTimeout: TimeLimit = mustSeconds(30)

  /** Default pre-handshake timeout (15 seconds). */
  val HandshakeTimeout: TimeLimit = mustSeconds(15)

  /** Default graceful server drain timeout (5 seconds). */
  val Drain: TimeLimit = mustSeconds(5)

  /** Default time a negotiated connection waits for its WebSocket (15 seconds). */
  val NegotiateTimeout: TimeLimit = mustSeconds(15)

  /** Default time a stopping server waits for each session to write its last messages (5 seconds).
    */
  val CloseGrace: TimeLimit = mustSeconds(5)

  /** Default time that a running `onConnected` handler gets to finish when its session closes (5
    * seconds).
    */
  val OnConnectedGrace: TimeLimit = mustSeconds(5)

  /** Default time that an `onDisconnected` handler has (5 seconds). */
  val OnDisconnectedTimeout: TimeLimit = mustSeconds(5)

  /** Default time that the listener reads and drops what a refused client still sends (1 second).
    */
  val Linger: TimeLimit = mustSeconds(1)
end SignalRTimeDefaults

/** Surrogate-pair-aware UTF-8 byte length calculation without allocating byte arrays.
  *
  * Valid UTF-16 surrogate pairs count as 4 UTF-8 bytes; unpaired surrogates count as 3 UTF-8 bytes
  * (`U+FFFD`), matching `String.getBytes(UTF_8).length` on JVM, Scala.js, and Scala Native.
  */
object Utf8:
  /** Exact UTF-8 encoded byte length of `text`. */
  def byteLength(text: String): Int =
    var bytes = 0
    var i = 0
    val len = text.length
    while i < len do
      val c = text.charAt(i)
      if c < 0x80 then
        bytes += 1
        i += 1
      else if c < 0x800 then
        bytes += 2
        i += 1
      else if Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(
          text.charAt(i + 1)
        )
      then
        bytes += 4
        i += 2
      else
        bytes += 3
        i += 1
      end if
    end while
    bytes
  end byteLength

  /** UTF-8 bytes of `text`. An unpaired surrogate has no UTF-8 form: it is replaced as
    * `String.getBytes` replaces it on the platform.
    */
  def encode(text: String): Chunk[Byte] = Chunk.from(encodeArray(text))

  /** Strictly decode UTF-8 bytes. Returns `None` for a truncated or overlong sequence, an encoded
    * surrogate, or a code point above `U+10FFFF`.
    */
  def decode(bytes: Chunk[Byte]): Option[String] = decodeArray(bytes.toArray)

  private[signalr] def encodeArray(text: String): Array[Byte] =
    text.getBytes(java.nio.charset.StandardCharsets.UTF_8)

  private[signalr] def decodeArray(bytes: Array[Byte]): Option[String] =
    if isValid(bytes) then Some(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
    else None

  private def isValid(bytes: Array[Byte]): Boolean =
    val len = bytes.length
    var i = 0
    while i < len do
      val b0 = bytes(i) & 0xff
      if b0 < 0x80 then i += 1
      else
        val need =
          if b0 >= 0xc2 && b0 <= 0xdf then 1
          else if b0 >= 0xe0 && b0 <= 0xef then 2
          else if b0 >= 0xf0 && b0 <= 0xf4 then 3
          else return false
        if i + need >= len then return false
        val b1 = bytes(i + 1) & 0xff
        // The second byte carries the overlong, surrogate, and range rules.
        val low =
          if b0 == 0xe0 then 0xa0 else if b0 == 0xf0 then 0x90 else 0x80
        val high =
          if b0 == 0xed then 0x9f else if b0 == 0xf4 then 0x8f else 0xbf
        if b1 < low || b1 > high then return false
        var k = 2
        while k <= need do
          val bk = bytes(i + k) & 0xff
          if bk < 0x80 || bk > 0xbf then return false
          k += 1
        i += need + 1
      end if
    end while
    true
  end isValid
end Utf8
