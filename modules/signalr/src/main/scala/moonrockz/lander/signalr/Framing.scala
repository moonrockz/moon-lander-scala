package moonrockz.lander.signalr

/** Record separator (`0x1E`) framing helpers for the SignalR JSON Hub Protocol. */
object Framing:
  /** ASCII Record Separator (`0x1E`) terminating every SignalR JSON protocol message. */
  val RecordSeparator: Char = '\u001e'

  /** Append the record separator `0x1E` to a text. The result is text that a peer could send, and
    * nothing says that the text is a message. The encoders of the messages give a `HubFrame`.
    */
  def frame(text: String): String =
    text + RecordSeparator

/** One encoded message of the hub protocol, as it goes on the wire: its JSON text and the record
  * separator `0x1E` at its end.
  *
  * Only `HubMessage`, `HandshakeRequest` and `HandshakeResponse` make one, with `toFrame`. So a
  * text without its separator, or a text that no encoder wrote, cannot take the place of a frame.
  * Text that a peer sent is no frame, because it can hold a part of a message or more than one.
  */
opaque type HubFrame = String

object HubFrame:
  given CanEqual[HubFrame, HubFrame] = CanEqual.derived

  /** Frame the text that an encoder wrote. JSON escapes `0x1E`, so the only one is at the end. */
  private[signalr] def encoded(messageJson: String): HubFrame = Framing.frame(messageJson)

  extension (frame: HubFrame)
    /** The text to write to a transport, with its separator. */
    def text: String = frame

/** Immutable incremental accumulator for `0x1E`-delimited SignalR JSON frames.
  *
  * Appends incoming chunks in O(1) and tracks exact pending UTF-8 byte length across chunk
  * boundaries, including UTF-16 surrogate pairs split across consecutive chunks.
  */
final class FrameBuffer private (
    private val partsRev: List[String],
    val pendingLength: Int,
    val pendingUtf8Length: Int,
    private val endsWithHighSurrogate: Boolean
) derives CanEqual:
  /** Materialize the currently buffered incomplete text waiting for `0x1E`. */
  def pendingText: String =
    if partsRev.isEmpty then ""
    else if partsRev.tail.isEmpty then partsRev.head
    else
      val sb = new StringBuilder(pendingLength)
      val ordered = partsRev.reverse
      ordered.foreach(sb.append)
      sb.toString

  /** Feed `chunk` into the buffer, returning the updated buffer and all complete unframed messages
    * in arrival order.
    */
  def push(chunk: String): (FrameBuffer, Vector[String]) =
    if chunk.isEmpty then (this, Vector.empty)
    else
      val messages = Vector.newBuilder[String]
      var buffer = this
      var start = 0
      val len = chunk.length
      var rsIdx = chunk.indexOf(Framing.RecordSeparator.toInt, start)
      while rsIdx >= 0 do
        val segment = chunk.substring(start, rsIdx)
        messages += buffer.appendWithoutSeparator(segment).pendingText
        buffer = FrameBuffer.Empty
        start = rsIdx + 1
        rsIdx = chunk.indexOf(Framing.RecordSeparator.toInt, start)
      if start < len then buffer = buffer.appendWithoutSeparator(chunk.substring(start))
      (buffer, messages.result())

  private def appendWithoutSeparator(segment: String): FrameBuffer =
    if segment.isEmpty then this
    else
      val segBytes = Utf8.byteLength(segment)
      // A high surrogate at the end of the previous chunk paired with a low surrogate at the start
      // of this segment encodes as 4 UTF-8 bytes instead of 3 + 3 = 6 bytes.
      val mergedPair = endsWithHighSurrogate && Character.isLowSurrogate(segment.charAt(0))
      val adjustedBytes = pendingUtf8Length + segBytes - (if mergedPair then 2 else 0)
      val newEndsHigh =
        if segment.length == 1 && mergedPair then false
        else FrameBuffer.trailingUnpairedHighSurrogate(segment)
      new FrameBuffer(
        segment :: partsRev,
        pendingLength + segment.length,
        adjustedBytes,
        newEndsHigh
      )

  override def equals(other: Any): Boolean = other match
    case that: FrameBuffer =>
      this.pendingLength == that.pendingLength &&
      this.pendingUtf8Length == that.pendingUtf8Length &&
      this.pendingText == that.pendingText
    case _ => false

  override def hashCode(): Int = pendingText.hashCode()

  override def toString: String = s"FrameBuffer(pendingLength=$pendingLength)"
end FrameBuffer

object FrameBuffer:
  /** Empty frame buffer with no pending text. */
  val Empty: FrameBuffer = new FrameBuffer(Nil, 0, 0, false)

  /** True if `s` ends with a UTF-16 high surrogate not paired with a following low surrogate. */
  private def trailingUnpairedHighSurrogate(s: String): Boolean =
    !s.isEmpty && Character.isHighSurrogate(s.charAt(s.length - 1))
