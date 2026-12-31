package moonrockz.lander.signalr.wire

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.Utf8

/** Unit and boundary tests for RFC 6455 frames and the joining of message fragments (`R129`). */
class WebSocketWireTest extends Test[Any]:
  import WebSocketWire.*

  private val Key: Chunk[Byte] = Chunk.from(Array[Byte](0x37, 0xfa.toByte, 0x21, 0x3d))
  private val Big: Int = 1 << 20

  private def raw(values: Int*): Chunk[Byte] = Chunk.from(values.map(_.toByte).toArray)
  private def utf8(text: String): Chunk[Byte] = Utf8.encode(text)
  private def ascii(text: String): Chunk[Byte] = Chunk.from(text.map(_.toByte).toArray)
  private def hex(digest: Array[Byte]): String = digest.map(b => f"${b & 0xff}%02x").mkString
  private def fill(count: Int): Chunk[Byte] = Chunk.from(Array.fill[Byte](count)('a'.toByte))

  private def fromClient(input: Chunk[Byte], maxData: Int = Big): Decoded =
    decode(input, maxData, expectMasked = true)

  private def code(decoded: Decoded): Option[Int] =
    decoded match
      case Decoded.Invalid(found, _) => Some(found.value)
      case _ => None

  private def frame(opcode: Int, payload: Chunk[Byte], fin: Boolean = true): Decoded.Frame =
    Decoded.Frame(fin, opcode, payload, 0)

  private def feed(assembler: Assembler, frames: Decoded.Frame*): (Assembler, Vector[Inbound]) =
    frames.foldLeft((assembler, Vector.empty[Inbound])) { case ((current, seen), next) =>
      val (after, inbound) = current.accept(next)
      (after, seen :+ inbound)
    }

  "R129 the masked text frame of RFC 6455 decodes to Hello" in {
    val input = raw(0x81, 0x85, 0x37, 0xfa, 0x21, 0x3d, 0x7f, 0x9f, 0x4d, 0x51, 0x58)
    assert(fromClient(input) == Decoded.Frame(fin = true, Text, utf8("Hello"), 11))
    assert(encode(Text, utf8("Hello"), maskKey = Present(Key)) == input)
  }

  "R129 a server frame is not masked and holds its payload as it is" in {
    val output = encode(Text, utf8("Hello"))
    assert(output == raw(0x81, 0x05, 0x48, 0x65, 0x6c, 0x6c, 0x6f))
    assert(
      decode(output, Big, expectMasked = false) == Decoded.Frame(fin = true, Text, utf8("Hello"), 7)
    )
  }

  "R129 a server refuses an unmasked frame and a client refuses a masked one, with close code 1002" in {
    assert(code(fromClient(encode(Text, utf8("Hello")))) == Some(ProtocolError))
    assert(
      code(
        decode(encode(Text, utf8("Hello"), maskKey = Present(Key)), Big, expectMasked = false)
      ) ==
        Some(ProtocolError)
    )
  }

  "R129 a reserved bit, an unknown opcode, and a control frame that is fragmented or long are 1002" in {
    assert(code(fromClient(raw(0xc1, 0x80, 1, 2, 3, 4))) == Some(ProtocolError))
    assert(code(fromClient(raw(0x91, 0x80, 1, 2, 3, 4))) == Some(ProtocolError))
    assert(code(fromClient(raw(0x83, 0x80, 1, 2, 3, 4))) == Some(ProtocolError))
    assert(code(fromClient(raw(0x8b, 0x80, 1, 2, 3, 4))) == Some(ProtocolError))
    assert(code(fromClient(raw(0x09, 0x80, 1, 2, 3, 4))) == Some(ProtocolError))
    assert(code(fromClient(raw(0x89, 0xfe, 0, 126))) == Some(ProtocolError))
    assert(fromClient(encode(Ping, fill(125), maskKey = Present(Key))).isInstanceOf[Decoded.Frame])
  }

  "R129 a payload length that is not in its shortest form is 1002" in {
    assert(code(fromClient(raw(0x81, 0xfe, 0, 125, 1, 2, 3, 4))) == Some(ProtocolError))
    assert(
      code(fromClient(raw(0x81, 0xff, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 1, 2, 3, 4))) == Some(
        ProtocolError
      )
    )
    assert(
      code(fromClient(raw(0x81, 0xff, 0x80, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4))) == Some(
        ProtocolError
      )
    )
  }

  "R129 payloads of 125, 126, 65535, and 65536 bytes use the three length forms" in {
    def check(size: Int, header: Int): Unit =
      val payload = fill(size)
      val masked = encode(Binary, payload, maskKey = Present(Key))
      val plain = encode(Binary, payload)
      assert(masked.length == header + 4 + size)
      assert(plain.length == header + size)
      assert(fromClient(masked) == Decoded.Frame(fin = true, Binary, payload, masked.length))
      assert(
        decode(plain, Big, expectMasked = false) == Decoded.Frame(
          fin = true,
          Binary,
          payload,
          plain.length
        )
      )
    end check
    check(0, 2)
    check(125, 2)
    check(126, 4)
    check(65535, 4)
    check(65536, 10)
  }

  "R129 a data frame beyond the bound is 1009 from its header alone, and one at the bound is read" in {
    val header = encode(Text, fill(1001), maskKey = Present(Key)).take(8)
    assert(code(fromClient(header, maxData = 1000)) == Some(MessageTooBig))
    assert(
      fromClient(encode(Text, fill(1000), maskKey = Present(Key)), maxData = 1000)
        .isInstanceOf[Decoded.Frame]
    )
    // A control frame is not a part of the message, so the bound does not count it.
    assert(
      fromClient(encode(Ping, fill(100), maskKey = Present(Key)), maxData = 10)
        .isInstanceOf[Decoded.Frame]
    )
  }

  "R129 a frame that is not whole yet is incomplete" in {
    val whole = encode(Text, fill(300), maskKey = Present(Key))
    assert((0 until whole.length).forall(n => fromClient(whole.take(n)) == Decoded.Incomplete))
  }

  "R129 decoding takes only the first frame and reports its length" in {
    val first = encode(Text, utf8("one"), fin = false, maskKey = Present(Key))
    val second = encode(Continuation, utf8("two"), maskKey = Present(Key))
    val joined = first.concat(second)
    assert(fromClient(joined) == Decoded.Frame(fin = false, Text, utf8("one"), first.length))
    assert(
      fromClient(joined.drop(first.length)) == Decoded.Frame(
        fin = true,
        Continuation,
        utf8("two"),
        second.length
      )
    )
  }

  "R129 a close payload holds the code and a reason of at most 123 bytes" in {
    assert(closePayload(CloseCode.Normal, "") == raw(0x03, 0xe8))
    assert(closePayload(CloseCode.GoingAway, "bye") == raw(0x03, 0xe9, 'b', 'y', 'e'))
    assert(closePayload(CloseCode.ProtocolError, "a" * 123).length == 125)
    assert(closePayload(CloseCode.ProtocolError, "a" * 124) == raw(0x03, 0xea))
  }

  "R129 only the close codes of RFC 6455 for a Close frame are valid in one" in {
    assert(
      Vector(1000, 1001, 1002, 1003, 1007, 1009, 1011, 1014, 3000, 4999)
        .forall(code => CloseCode.of(code).map(_.value) == Present(code))
    )
    assert(!Vector(0, 999, 1004, 1005, 1006, 1015, 2999, 5000).exists(CloseCode.of(_).isDefined))
  }

  "R129 three text fragments with a Ping between them give one message and the Ping" in {
    val (after, seen) = feed(
      Assembler.empty(Big),
      frame(Text, utf8("He"), fin = false),
      frame(Ping, utf8("p")),
      frame(Continuation, utf8("ll"), fin = false),
      frame(Pong, Chunk.empty),
      frame(Continuation, utf8("o"))
    )
    assert(
      seen == Vector(
        Inbound.Idle,
        Inbound.PingFrame(utf8("p")),
        Inbound.Idle,
        Inbound.Idle,
        Inbound.TextMessage("Hello")
      )
    )
    assert(after == Assembler.empty(Big))
  }

  "R129 a code point that is split between two fragments is read as one character" in {
    val euro = utf8("€")
    val (_, seen) = feed(
      Assembler.empty(Big),
      frame(Text, euro.take(1), fin = false),
      frame(Continuation, euro.drop(1))
    )
    assert(seen.lastOption == Some(Inbound.TextMessage("€")))
  }

  "R129 a continuation with no message and a new message inside a message are 1002" in {
    val (_, alone) = feed(Assembler.empty(Big), frame(Continuation, utf8("x")))
    val (_, inside) =
      feed(Assembler.empty(Big), frame(Text, utf8("a"), fin = false), frame(Text, utf8("b")))
    val (_, binaryInside) =
      feed(Assembler.empty(Big), frame(Text, utf8("a"), fin = false), frame(Binary, utf8("b")))
    assert(alone.map(_.isInstanceOf[Inbound.Invalid]) == Vector(true))
    assert(alone.collect { case Inbound.Invalid(found, _) =>
      found
    } == Vector(CloseCode.ProtocolError))
    assert(inside.collect { case Inbound.Invalid(found, _) =>
      found
    } == Vector(CloseCode.ProtocolError))
    assert(binaryInside.collect { case Inbound.Invalid(found, _) =>
      found
    } == Vector(CloseCode.ProtocolError))
  }

  "R129 fragments up to the message bound are joined, and one byte more is 1009" in {
    val (atBound, read) = feed(
      Assembler.empty(8),
      frame(Text, fill(5), fin = false),
      frame(Continuation, fill(3))
    )
    val (_, beyond) = feed(
      Assembler.empty(8),
      frame(Text, fill(5), fin = false),
      frame(Continuation, fill(4))
    )
    val (partial, _) = feed(Assembler.empty(8), frame(Text, fill(5), fin = false))
    assert(read.lastOption == Some(Inbound.TextMessage("a" * 8)))
    assert(atBound.room == 8)
    assert(partial.room == 3)
    assert(beyond.collect { case Inbound.Invalid(found, _) =>
      found
    } == Vector(CloseCode.MessageTooBig))
  }

  "R129 a text message that is not UTF-8 is 1007, and a binary message is reported as binary" in {
    val (_, broken) = feed(Assembler.empty(Big), frame(Text, raw(0xc3, 0x28)))
    val (_, cut) = feed(Assembler.empty(Big), frame(Text, utf8("€").take(2)))
    val (_, binary) = feed(Assembler.empty(Big), frame(Binary, raw(0xc3, 0x28)))
    assert(broken.collect { case Inbound.Invalid(found, _) =>
      found
    } == Vector(CloseCode.InvalidPayload))
    assert(cut.collect { case Inbound.Invalid(found, _) =>
      found
    } == Vector(CloseCode.InvalidPayload))
    assert(binary == Vector(Inbound.BinaryMessage))
  }

  "R129 a Close frame gives its code and reason, and a broken one is refused" in {
    def close(payload: Chunk[Byte]): Inbound =
      feed(Assembler.empty(Big), frame(Close, payload))._2.head
    assert(close(Chunk.empty) == Inbound.CloseFrame(Absent, ""))
    assert(
      close(closePayload(CloseCode.GoingAway, "bye")) ==
        Inbound.CloseFrame(Present(CloseCode.GoingAway), "bye")
    )
    assert(close(raw(0x03)).isInstanceOf[Inbound.Invalid])
    assert(close(raw(0x03, 0xed)) match
      case Inbound.Invalid(found, _) => found == CloseCode.ProtocolError
      case _ => false)
    assert(close(raw(0x03, 0xe8, 0xc3, 0x28)) match
      case Inbound.Invalid(found, _) => found == CloseCode.InvalidPayload
      case _ => false)
  }

  "R129 a control frame between fragments leaves the message in progress" in {
    val (during, _) =
      feed(Assembler.empty(Big), frame(Text, utf8("He"), fin = false), frame(Close, Chunk.empty))
    val (_, rest) = feed(during, frame(Continuation, utf8("y")))
    assert(rest == Vector(Inbound.TextMessage("Hey")))
  }

  "R129 the accept key of RFC 6455 for the sample client key" in
    assert(WebSocketWire.acceptKey("dGhlIHNhbXBsZSBub25jZQ==") == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")

  "R129 SHA-1 gives the digests of the standard test vectors" in {
    assert(hex(Sha1.digest(Array.emptyByteArray)) == "da39a3ee5e6b4b0d3255bfef95601890afd80709")
    assert(hex(Sha1.digest(ascii("abc").toArray)) == "a9993e364706816aba3e25717850c26c9cd0d89d")
    assert(
      hex(Sha1.digest(ascii("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq").toArray)) ==
        "84983e441c3bd26ebaae4aa1f95129e5e54670f1"
    )
    // Lengths around the padding boundary of one block.
    assert(hex(Sha1.digest(ascii("a" * 55).toArray)) == "c1c8bbdc22796e28c0e15163d20899b65621d65a")
    assert(hex(Sha1.digest(ascii("a" * 56).toArray)) == "c2db330f6083854c99d4b5bfb6e8f29f201be699")
    assert(hex(Sha1.digest(ascii("a" * 64).toArray)) == "0098ba824b5c16427bd7a1122a5a442a25ec644d")
  }
end WebSocketWireTest
