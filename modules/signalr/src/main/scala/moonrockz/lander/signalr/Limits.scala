package moonrockz.lander.signalr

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
end Utf8
