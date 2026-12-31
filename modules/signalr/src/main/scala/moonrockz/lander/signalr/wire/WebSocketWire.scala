package moonrockz.lander.signalr.wire

import kyo.*
import moonrockz.lander.signalr.{Base64, Utf8}

/** RFC 6455 frames for both sides of a WebSocket: decoding with the checks of the reading side,
  * encoding with or without a masking key, the joining of fragments, and the accept key of the
  * opening handshake.
  */
object WebSocketWire:
  val Continuation: Int = 0
  val Text: Int = 1
  val Binary: Int = 2
  val Close: Int = 8
  val Ping: Int = 9
  val Pong: Int = 10

  /** Close codes that a side sends or reports. */
  val NormalClosure: Int = 1000
  val GoingAway: Int = 1001
  val ProtocolError: Int = 1002
  val UnsupportedData: Int = 1003
  val NoStatus: Int = 1005
  val Abnormal: Int = 1006
  val InvalidPayload: Int = 1007
  val MessageTooBig: Int = 1009

  /** Most payload bytes of a control frame. */
  val MaxControlPayload: Int = 125

  /** Result of reading one frame from the bytes received so far. */
  enum Decoded derives CanEqual:
    /** The bytes do not hold a whole frame yet. */
    case Incomplete

    /** One frame with its payload unmasked. `length` is the number of bytes the frame took. */
    case Frame(fin: Boolean, opcode: Int, payload: Chunk[Byte], length: Int)

    /** The bytes break the protocol; the connection closes with `code`. */
    case Invalid(code: CloseCode, detail: String)

  private def isControl(opcode: Int): Boolean = opcode >= 8

  /** Apply a masking key to `payload` in place. Masking twice with one key gives the input back. */
  def mask(payload: Array[Byte], key: Array[Byte]): Unit =
    var index = 0
    while index < payload.length do
      payload(index) = (payload(index) ^ key(index & 3)).toByte
      index += 1

  /** Read the first frame of `input`.
    *
    * `expectMasked` is `true` for a server, which accepts only masked frames, and `false` for a
    * client, which accepts only unmasked ones. A data frame whose payload passes `maxData` is
    * refused from its header alone, before its payload is read.
    */
  def decode(input: Chunk[Byte], maxData: Int, expectMasked: Boolean): Decoded =
    if input.length < 2 then Decoded.Incomplete
    else
      val head = input.take(14).toArray
      val first = head(0) & 0xff
      val second = head(1) & 0xff
      val fin = (first & 0x80) != 0
      val opcode = first & 0x0f
      val masked = (second & 0x80) != 0
      val short = second & 0x7f
      val known = opcode <= Binary || (opcode >= Close && opcode <= Pong)
      if (first & 0x70) != 0 then Decoded.Invalid(CloseCode.ProtocolError, "A reserved bit is set.")
      else if !known then
        Decoded.Invalid(CloseCode.ProtocolError, s"The opcode $opcode is not known.")
      else if masked != expectMasked then
        Decoded.Invalid(
          CloseCode.ProtocolError,
          if expectMasked then "A client frame is not masked." else "A server frame is masked."
        )
      else if isControl(opcode) && (!fin || short > MaxControlPayload) then
        Decoded.Invalid(
          CloseCode.ProtocolError,
          "A control frame is fragmented or longer than 125 bytes."
        )
      else
        val lengthBytes = if short == 126 then 2 else if short == 127 then 8 else 0
        if head.length < 2 + lengthBytes then Decoded.Incomplete
        else
          var declared = 0L
          if lengthBytes == 0 then declared = short.toLong
          else
            var index = 0
            while index < lengthBytes do
              declared = (declared << 8) | (head(2 + index) & 0xff).toLong
              index += 1
          val minimal =
            if lengthBytes == 2 then declared >= 126
            else if lengthBytes == 8 then declared >= 65536
            else true
          if declared < 0 || !minimal then
            Decoded.Invalid(
              CloseCode.ProtocolError,
              "The payload length is not in its shortest form."
            )
          else if !isControl(opcode) && declared > maxData.toLong then
            Decoded.Invalid(CloseCode.MessageTooBig, s"The message passes $maxData bytes.")
          else
            val keyBytes = if masked then 4 else 0
            val headerLength = 2 + lengthBytes + keyBytes
            val total = headerLength.toLong + declared
            if input.length.toLong < total then Decoded.Incomplete
            else
              val payload = input.slice(headerLength, total.toInt).toArray
              if masked then mask(payload, head.slice(2 + lengthBytes, headerLength))
              Decoded.Frame(fin, opcode, Chunk.from(payload), total.toInt)
          end if
        end if
      end if
    end if
  end decode

  /** Encode one frame. With a masking key the frame is a client frame; without one it is a server
    * frame.
    */
  def encode(
      opcode: Int,
      payload: Chunk[Byte],
      fin: Boolean = true,
      maskKey: Maybe[Chunk[Byte]] = Absent
  ): Chunk[Byte] =
    val size = payload.length
    val lengthBytes = if size < 126 then 0 else if size < 65536 then 2 else 8
    val keyBytes = if maskKey.isDefined then 4 else 0
    val out = new Array[Byte](2 + lengthBytes + keyBytes + size)
    out(0) = ((if fin then 0x80 else 0) | (opcode & 0x0f)).toByte
    val maskBit = if maskKey.isDefined then 0x80 else 0
    if lengthBytes == 0 then out(1) = (maskBit | size).toByte
    else
      out(1) = (maskBit | (if lengthBytes == 2 then 126 else 127)).toByte
      var index = 0
      while index < lengthBytes do
        out(2 + index) = (size.toLong >>> (8 * (lengthBytes - 1 - index))).toByte
        index += 1
    val body = payload.toArray
    maskKey.foreach { key =>
      val keyArray = key.take(4).toArray
      java.lang.System.arraycopy(keyArray, 0, out, 2 + lengthBytes, 4)
      mask(body, keyArray)
    }
    java.lang.System.arraycopy(body, 0, out, 2 + lengthBytes + keyBytes, size)
    Chunk.from(out)
  end encode

  /** Payload of a Close frame: the code and a reason of at most 123 UTF-8 bytes. */
  def closePayload(code: CloseCode, reason: String): Chunk[Byte] =
    val text = Utf8.encode(reason)
    val kept = if text.length <= MaxControlPayload - 2 then text else Chunk.empty[Byte]
    Chunk.from(Array[Byte]((code.value >>> 8).toByte, code.value.toByte)).concat(kept)

  /** What one frame means for the reader of a connection. */
  enum Inbound derives CanEqual:
    /** A fragment of a message that is not complete yet, or a Pong. */
    case Idle
    case TextMessage(text: String)
    case BinaryMessage
    case PingFrame(payload: Chunk[Byte])

    /** A Close frame. It has no code when its payload is empty. */
    case CloseFrame(code: Maybe[CloseCode], reason: String)
    case Invalid(code: CloseCode, detail: String)

  /** Joins the fragments of a message up to `maxMessage` bytes. */
  final case class Assembler private (
      private val opcode: Int,
      private val parts: Chunk[Byte],
      maxMessage: Int
  ) derives CanEqual:
    /** Bytes the next data frame may hold. */
    def room: Int = maxMessage - parts.length

    /** Take one frame. */
    def accept(frame: Decoded.Frame): (Assembler, Inbound) =
      frame.opcode match
        case Ping => (this, Inbound.PingFrame(frame.payload))
        case Pong => (this, Inbound.Idle)
        case Close => (this, closeOf(frame.payload))
        case Continuation if opcode == Continuation =>
          (
            this,
            Inbound.Invalid(CloseCode.ProtocolError, "A continuation frame starts no message.")
          )
        case Text | Binary if opcode != Continuation =>
          (
            this,
            Inbound.Invalid(CloseCode.ProtocolError, "A message starts inside another message.")
          )
        case code =>
          val kind = if code == Continuation then opcode else code
          val joined = parts.concat(frame.payload)
          if joined.length > maxMessage then
            (
              this,
              Inbound.Invalid(CloseCode.MessageTooBig, s"The message passes $maxMessage bytes.")
            )
          else if !frame.fin then (copy(opcode = kind, parts = joined), Inbound.Idle)
          else
            val empty = copy(opcode = Continuation, parts = Chunk.empty)
            if kind == Binary then (empty, Inbound.BinaryMessage)
            else
              Utf8.decode(joined) match
                case Some(text) => (empty, Inbound.TextMessage(text))
                case None =>
                  (
                    empty,
                    Inbound.Invalid(CloseCode.InvalidPayload, "A text message is not valid UTF-8.")
                  )
          end if

    private def closeOf(payload: Chunk[Byte]): Inbound =
      if payload.isEmpty then Inbound.CloseFrame(Absent, "")
      else if payload.length == 1 then
        Inbound.Invalid(CloseCode.ProtocolError, "A Close frame holds half a close code.")
      else
        val number = ((payload(0) & 0xff) << 8) | (payload(1) & 0xff)
        CloseCode.of(number) match
          case Absent =>
            Inbound.Invalid(
              CloseCode.ProtocolError,
              s"The close code $number is not valid in a Close frame."
            )
          case code =>
            Utf8.decode(payload.drop(2)) match
              case Some(reason) => Inbound.CloseFrame(code, reason)
              case None =>
                Inbound.Invalid(CloseCode.InvalidPayload, "A close reason is not valid UTF-8.")
  end Assembler

  object Assembler:
    /** An assembler with no message in progress. */
    def empty(maxMessage: Int): Assembler = Assembler(Continuation, Chunk.empty, maxMessage)

  /** The `Sec-WebSocket-Accept` value for a client key (RFC 6455, section 4.2.2). */
  def acceptKey(key: String): String =
    val joined = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    Base64.encode(Chunk.from(Sha1.digest(Chunk.from(joined.map(_.toByte)).toArray)))
end WebSocketWire

/** SHA-1, which the WebSocket opening handshake needs. It is here because no digest API exists on
  * all three targets. It is not used for any secret.
  */
private[wire] object Sha1:
  def digest(message: Array[Byte]): Array[Byte] =
    val bits = message.length.toLong * 8
    val padded = new Array[Byte](((message.length + 8) / 64 + 1) * 64)
    java.lang.System.arraycopy(message, 0, padded, 0, message.length)
    padded(message.length) = 0x80.toByte
    var index = 0
    while index < 8 do
      padded(padded.length - 1 - index) = (bits >>> (8 * index)).toByte
      index += 1
    var h0 = 0x67452301
    var h1 = 0xefcdab89
    var h2 = 0x98badcfe
    var h3 = 0x10325476
    var h4 = 0xc3d2e1f0
    val words = new Array[Int](80)
    var block = 0
    while block < padded.length do
      var t = 0
      while t < 16 do
        val at = block + 4 * t
        words(t) = ((padded(at) & 0xff) << 24) | ((padded(at + 1) & 0xff) << 16) |
          ((padded(at + 2) & 0xff) << 8) | (padded(at + 3) & 0xff)
        t += 1
      while t < 80 do
        words(t) =
          Integer.rotateLeft(words(t - 3) ^ words(t - 8) ^ words(t - 14) ^ words(t - 16), 1)
        t += 1
      var a = h0
      var b = h1
      var c = h2
      var d = h3
      var e = h4
      t = 0
      while t < 80 do
        val mixed =
          if t < 20 then ((b & c) | (~b & d)) + 0x5a827999
          else if t < 40 then (b ^ c ^ d) + 0x6ed9eba1
          else if t < 60 then ((b & c) | (b & d) | (c & d)) + 0x8f1bbcdc
          else (b ^ c ^ d) + 0xca62c1d6
        val next = Integer.rotateLeft(a, 5) + mixed + e + words(t)
        e = d
        d = c
        c = Integer.rotateLeft(b, 30)
        b = a
        a = next
        t += 1
      h0 += a
      h1 += b
      h2 += c
      h3 += d
      h4 += e
      block += 64
    end while
    val out = new Array[Byte](20)
    val state = Array(h0, h1, h2, h3, h4)
    index = 0
    while index < 20 do
      out(index) = (state(index / 4) >>> (24 - 8 * (index % 4))).toByte
      index += 1
    out
  end digest
end Sha1
