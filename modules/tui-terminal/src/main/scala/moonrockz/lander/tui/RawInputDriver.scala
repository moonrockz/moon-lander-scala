package moonrockz.lander.tui

import java.nio.{ByteBuffer, CharBuffer}
import java.nio.charset.{CharsetDecoder, CodingErrorAction, StandardCharsets}
import moonrockz.lander.tui.app.{Event, Key, TestApp}

/** Public decoder status reported by `RawInputDriver`. */
enum RawDecoderStatus:
  case Ready, DrainingPaste, Finished

/** Result of feeding raw ANSI/VT text or UTF-8 bytes through `RawInputDriver` into a `TestApp`. */
final case class RawFeedResult[S, M](
    app: TestApp[S, M],
    events: Vector[Event[Nothing]],
    status: RawDecoderStatus
)

/** Synchronous, framing-preserving JVM raw ANSI/VT stream driver for headless `TestApp` testing.
  *
  * Retains partial escape sequences, SGR-1006 mouse packets, UTF-16 surrogate pairs, multi-byte
  * UTF-8 sequences, and normal or oversized (`> maxPasteDrainChars`) bracketed-paste framing across
  * arbitrary `feed` / `feedUtf8` chunk boundaries. Interleaving `feed(String)` or calling
  * `flushTimeout` while partial UTF-8 bytes are buffered flushes those interrupted bytes as
  * replacement characters before proceeding so stream order is never reversed. Use `finish` to
  * flush trailing UTF-8 bytes, deliver `Key.Eof`, and transition permanently to `Finished`.
  */
final class RawInputDriver private ():
  private enum EndMode:
    case Incomplete, Timeout, Eof

  private enum Checkpoint:
    case None
    case Marked(pos: Int)

  final private class ChunkCharSource extends CharSource:
    private val buf = new StringBuilder()
    private var cursor: Int = 0
    private var mark: Checkpoint = Checkpoint.None
    private var endMode: EndMode = EndMode.Incomplete

    def append(text: String): Unit =
      if text.nonEmpty then
        val _ = buf.append(text)

    def hasBuffered: Boolean = cursor < buf.length

    def withEndMode[A](mode: EndMode)(body: => A): A =
      val previous = endMode
      endMode = mode
      try body
      finally endMode = previous

    def checkpoint(): Unit =
      mark = Checkpoint.Marked(cursor)

    def rollback(): Unit = mark match
      case Checkpoint.Marked(pos) if pos >= 0 && pos <= cursor =>
        cursor = pos
        mark = Checkpoint.None
      case _ =>
        mark = Checkpoint.None

    def commit(): Unit =
      mark = Checkpoint.None
      if cursor >= buf.length then
        buf.setLength(0)
        cursor = 0
      else if cursor >= 4096 then
        val _ = buf.delete(0, cursor)
        cursor = 0

    private def endRead: Read = endMode match
      case EndMode.Incomplete => Read.Incomplete
      case EndMode.Timeout => Read.Expired
      case EndMode.Eof => Read.Eof

    override def read(wait: ReadWait): Read =
      if cursor < buf.length then
        val c = buf.charAt(cursor)
        cursor += 1
        Read.CodeUnit(c)
      else endRead

    override def peek(wait: ReadWait): Read =
      if cursor < buf.length then Read.CodeUnit(buf.charAt(cursor))
      else endRead
  end ChunkCharSource

  /** Single-owner lifecycle for incremental UTF-8 decoding (prevents post-flush reuse). */
  private enum Utf8DecodePhase:
    case Streaming, Final

  final private class Utf8StreamBuffer:
    private enum Utf8State:
      case Open(decoder: CharsetDecoder, pending: Array[Byte])
      case Closed

    private def freshDecoder(): CharsetDecoder =
      StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    private var utf8State: Utf8State = Utf8State.Open(freshDecoder(), Array.emptyByteArray)

    def push(bytes: IArray[Byte]): String = utf8State match
      case Utf8State.Closed => ""
      case Utf8State.Open(decoder, pending) =>
        if bytes.isEmpty then ""
        else
          val total = pending.length + bytes.length
          val combined = new Array[Byte](total)
          if pending.nonEmpty then System.arraycopy(pending, 0, combined, 0, pending.length)
          var i = 0
          while i < bytes.length do
            combined(pending.length + i) = bytes(i)
            i += 1
          val (decoded, rem) =
            decodeBuffer(decoder, ByteBuffer.wrap(combined), Utf8DecodePhase.Streaming)
          utf8State = Utf8State.Open(decoder, rem)
          decoded

    /** Flush any incomplete trailing UTF-8 bytes as replacement characters and reset the decoder to
      * a clean `Open` state so an interleaved UTF-16 `feed` or timeout preserves stream order.
      */
    def flushInterrupted(): String = utf8State match
      case Utf8State.Closed => ""
      case Utf8State.Open(decoder, pending) =>
        if pending.isEmpty then ""
        else
          val (decoded, _) = decodeBuffer(decoder, ByteBuffer.wrap(pending), Utf8DecodePhase.Final)
          utf8State = Utf8State.Open(freshDecoder(), Array.emptyByteArray)
          decoded

    /** Permanently close the UTF-8 stream, flushing any incomplete trailing bytes. */
    def finish(): String = utf8State match
      case Utf8State.Closed => ""
      case Utf8State.Open(decoder, pending) =>
        val (decoded, _) = decodeBuffer(decoder, ByteBuffer.wrap(pending), Utf8DecodePhase.Final)
        utf8State = Utf8State.Closed
        decoded

    private def decodeBuffer(
        decoder: CharsetDecoder,
        in: ByteBuffer,
        phase: Utf8DecodePhase
    ): (String, Array[Byte]) =
      val endOfInput = phase == Utf8DecodePhase.Final
      val sb = new StringBuilder(in.remaining())
      val out = CharBuffer.allocate(1024)
      var done = false
      while !done do
        out.clear()
        val cr = decoder.decode(in, out, endOfInput)
        out.flip()
        val _ = sb.append(out)
        if cr.isUnderflow then
          if endOfInput then
            out.clear()
            val _ = decoder.flush(out)
            out.flip()
            val _ = sb.append(out)
          done = true
      val remaining =
        if !endOfInput && in.hasRemaining then
          val rem = new Array[Byte](in.remaining())
          val _ = in.get(rem)
          rem
        else Array.emptyByteArray
      (sb.toString, remaining)
    end decodeBuffer
  end Utf8StreamBuffer

  /** Single lifecycle enum owning all active decoding state (zero separate boolean flags). */
  private enum RawDriverState:
    case Open(utf8: Utf8StreamBuffer, source: ChunkCharSource, decoder: TerminalInput.Decoder)
    case Finished

  private var state: RawDriverState =
    val src = new ChunkCharSource()
    RawDriverState.Open(new Utf8StreamBuffer(), src, new TerminalInput.Decoder(src))

  def status: RawDecoderStatus = state match
    case RawDriverState.Finished => RawDecoderStatus.Finished
    case RawDriverState.Open(_, _, dec) =>
      if dec.isDrainingPaste then RawDecoderStatus.DrainingPaste else RawDecoderStatus.Ready

  /** Feed a chunk of UTF-16 terminal characters, flushing any interrupted partial UTF-8 bytes first
    * and preserving incomplete escape/paste/surrogate framing at the tail.
    */
  def feed[S, M](raw: String, app: TestApp[S, M]): RawFeedResult[S, M] = state match
    case RawDriverState.Finished =>
      RawFeedResult(app, Vector.empty, RawDecoderStatus.Finished)
    case RawDriverState.Open(utf8, source, decoder) =>
      val interrupted = utf8.flushInterrupted()
      if interrupted.nonEmpty then source.append(interrupted)
      source.append(raw)
      drainBuffered(source, decoder, app, EndMode.Incomplete)

  /** Feed an immutable chunk of UTF-8 bytes, carrying partial multi-byte sequences across chunks.
    */
  def feedUtf8[S, M](bytes: IArray[Byte], app: TestApp[S, M]): RawFeedResult[S, M] = state match
    case RawDriverState.Finished =>
      RawFeedResult(app, Vector.empty, RawDecoderStatus.Finished)
    case RawDriverState.Open(utf8, source, decoder) =>
      val chars = utf8.push(bytes)
      source.append(chars)
      drainBuffered(source, decoder, app, EndMode.Incomplete)

  /** Simulate an inter-escape read timeout, flushing any interrupted UTF-8 bytes, pending bare
    * `Esc`, or unclosed paste.
    */
  def flushTimeout[S, M](app: TestApp[S, M]): RawFeedResult[S, M] = state match
    case RawDriverState.Finished =>
      RawFeedResult(app, Vector.empty, RawDecoderStatus.Finished)
    case RawDriverState.Open(utf8, source, decoder) =>
      val interrupted = utf8.flushInterrupted()
      if interrupted.nonEmpty then source.append(interrupted)
      drainBuffered(source, decoder, app, EndMode.Timeout)

  /** Flush remaining UTF-8 bytes, deliver `Key.Eof`, and transition permanently to `Finished`. */
  def finish[S, M](app: TestApp[S, M]): RawFeedResult[S, M] = state match
    case RawDriverState.Finished =>
      RawFeedResult(app, Vector.empty, RawDecoderStatus.Finished)
    case RawDriverState.Open(utf8, source, decoder) =>
      val tail = utf8.finish()
      source.append(tail)
      val drained = drainBuffered(source, decoder, app, EndMode.Eof)
      val (finalApp, finalEvents) =
        if drained.events.contains(Event.Press(Key.Eof)) then (drained.app, drained.events)
        else
          val eofEv: Event[Nothing] = Event.Press(Key.Eof)
          (drained.app.step(eofEv), drained.events :+ eofEv)
      state = RawDriverState.Finished
      RawFeedResult(finalApp, finalEvents, RawDecoderStatus.Finished)

  private def drainBuffered[S, M](
      source: ChunkCharSource,
      decoder: TerminalInput.Decoder,
      initialApp: TestApp[S, M],
      endMode: EndMode
  ): RawFeedResult[S, M] =
    source.withEndMode(endMode) {
      val events = Vector.newBuilder[Event[Nothing]]
      var curApp = initialApp
      var stop = false
      while !stop && (source.hasBuffered || (endMode != EndMode.Incomplete && decoder.isDrainingPaste))
      do
        val wasNormal = !decoder.isDrainingPaste
        source.checkpoint()
        decoder.decodeOneStep(ReadWait.Poll) match
          case TerminalInput.DecodeStep.Emitted(ev) =>
            source.commit()
            events += ev
            curApp = curApp.step(ev)
          case TerminalInput.DecodeStep.Ignored =>
            source.commit()
          case TerminalInput.DecodeStep.Incomplete =>
            if wasNormal then source.rollback()
            else source.commit()
            stop = true
      end while
      RawFeedResult(curApp, events.result(), status)
    }
end RawInputDriver

object RawInputDriver:
  def create: RawInputDriver = new RawInputDriver()
