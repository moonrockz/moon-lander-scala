package moonrockz.lander.signalr.server.wire

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.wire.WebSocketWire

/** Property-based laws for the wire codecs of the hub listener (`R129`): WebSocket frames
  * round-trip and decode the same however their bytes are split, masking is its own inverse, a
  * message reads the same however it is cut into fragments, and a request head with a broken line
  * end is never accepted.
  */
class WireLaws extends PropertyTest[Any]:
  import WebSocketWire.*

  private val Big: Int = 1 << 20

  private def below(bound: Int): Gen[Int] = Gen.int.map(n => Math.floorMod(n, bound))

  private val genByte: Gen[Byte] = Gen.int.map(_.toByte)

  private val genPayload: Gen[Chunk[Byte]] =
    for
      size <- Gen.oneOf(0, 1, 2, 5, 125, 126, 127, 300)
      seed <- Gen.int
    yield Chunk.from(Array.tabulate[Byte](size)(index => (seed + index * 31).toByte))

  private val genKey: Gen[Chunk[Byte]] =
    Gen.list(genByte).map(bytes => Chunk.from((bytes ++ List[Byte](1, 2, 3, 4)).take(4).toArray))

  private val genDataOpcode: Gen[Int] = Gen.oneOf(Continuation, Text, Binary)

  private val genText: Gen[String] =
    Gen.list(Gen.oneOf("a", "Z", "7", " ", "é", "中", "🚀", "\"", "\u001e")).map(_.take(24).mkString)

  private val tokenChars: Vector[Char] =
    (('a' to 'z') ++ ('A' to 'Z') ++ ('0' to '9') :+ '-').toVector

  private val genToken: Gen[String] =
    for
      head <- Gen.oneOf(tokenChars*)
      tail <- Gen.list(Gen.oneOf(tokenChars*)).map(_.take(8))
    yield head.toString + tail.mkString

  /** A request head that the listener accepts. */
  private val genHead: Gen[String] =
    for
      method <- Gen.oneOf("GET", "POST", "HEAD", "PUT", "PURGE")
      segments <- Gen.list(genToken).map(_.take(3))
      names <- Gen.list(genToken).map(_.take(4))
      values <- Gen.list(genToken).map(_.take(4))
    yield
      val headers = names.zip(values).map { case (name, value) => s"x-$name: $value\r\n" }.mkString
      s"$method /${segments.mkString("/")} HTTP/1.1\r\nhost: hub.test\r\n$headers\r\n"

  private def bytes(text: String): Chunk[Byte] = Chunk.from(text.map(_.toByte).toArray)

  private def parse(text: String): HeadResult =
    Http1.parseHead(bytes(text), SizeLimit.DefaultRequestHead, SizeLimit.DefaultRequestBody)

  "R129 a frame round-trips through encode and decode, masked for a server and unmasked for a client" -
    forAll(genDataOpcode, genPayload, Gen.boolean, genKey) { (opcode, payload, fin, key) =>
      val masked = encode(opcode, payload, fin, Present(key))
      val plain = encode(opcode, payload, fin)
      assert(
        decode(masked, Big, expectMasked = true) == Decoded.Frame(
          fin,
          opcode,
          payload,
          masked.length
        )
      )
      assert(
        decode(plain, Big, expectMasked = false) == Decoded.Frame(
          fin,
          opcode,
          payload,
          plain.length
        )
      )
      assert(masked.length == plain.length + 4)
    }

  "R129 every strict prefix of a frame is incomplete, and bytes after a frame do not change it" -
    forAll(genDataOpcode, genPayload, genKey, genPayload) { (opcode, payload, key, after) =>
      val whole = encode(opcode, payload, fin = true, Present(key))
      val expected = Decoded.Frame(fin = true, opcode, payload, whole.length)
      assert(
        (0 until whole.length).forall(n =>
          decode(whole.take(n), Big, expectMasked = true) == Decoded.Incomplete
        )
      )
      assert(decode(whole.concat(after), Big, expectMasked = true) == expected)
    }

  "R129 masking twice with one key gives the payload back" - forAll(genPayload, genKey) {
    (payload, key) =>
      val work = payload.toArray
      mask(work, key.toArray)
      val once = Chunk.from(work.clone())
      mask(work, key.toArray)
      assert(Chunk.from(work) == payload)
      assert(payload.isEmpty || key.toArray.forall(_ == 0) || once != payload)
  }

  "R129 a text message reads the same however it is cut into fragments" -
    forAll(genText, Gen.list(below(64))) { (text, cuts) =>
      val whole = Utf8.encode(text)
      val points = (cuts
        .take(5)
        .map(cut => if whole.isEmpty then 0 else cut % (whole.length + 1)) :+ whole.length).sorted
      val parts = points
        .foldLeft((0, Vector.empty[Chunk[Byte]])) { case ((from, seen), until) =>
          (until, seen :+ whole.slice(from, until))
        }
        ._2
      val frames: Vector[Decoded.Frame] = parts.zipWithIndex.map { case (part, index) =>
        new Decoded.Frame(
          index == parts.length - 1,
          if index == 0 then Text else Continuation,
          part,
          0
        )
      }
      val (after, seen) = frames.foldLeft((Assembler.empty(Big), Vector.empty[Inbound])) {
        case ((assembler, results), frame) =>
          val (next, inbound) = assembler.accept(frame)
          (next, results :+ inbound)
      }
      assert(seen.lastOption == Some(Inbound.TextMessage(text)))
      assert(seen.dropRight(1).forall(_ == Inbound.Idle))
      assert(after == Assembler.empty(Big))
    }

  "R129 a generated request head is accepted whole, and each strict prefix of it is incomplete" -
    forAll(genHead, genToken) { (head, body) =>
      parse(head + body) match
        case HeadResult.Complete(parsed) =>
          assert(parsed.headLength == head.length)
          assert(parsed.bodyLength == 0)
          assert(parsed.request.header("host") == Some("hub.test"))
        case other => fail(s"The head was not accepted: $other")
      assert((0 until head.length).forall(n => parse(head.take(n)) == HeadResult.Incomplete))
    }

  "R129 a head with a bare line feed or a bare carriage return anywhere is refused with 400" -
    forAll(genHead, Gen.int, Gen.boolean) { (head, seed, lineFeed) =>
      // A position inside the head, before the bytes of its final empty line.
      val at = Math.floorMod(seed, head.length - 3)
      val broken =
        if lineFeed then
          // A line feed that does not follow a carriage return.
          val index = if at > 0 && head.charAt(at - 1) == '\r' then at - 1 else at
          head.take(index) + "\n" + head.drop(index)
        else
          // A carriage return that no line feed follows.
          val index = if head.charAt(at) == '\n' then at + 1 else at
          head.take(index) + "\r" + head.drop(index)
      assert(parse(broken) match
        case HeadResult.Refused(400, _) => true
        case _ => false)
    }

  "R129 a head with Transfer-Encoding or with two different Content-Length values is refused with 400" -
    forAll(genHead, below(1000), below(1000)) { (head, first, second) =>
      val open = head.dropRight(2)
      val chunked = open + "transfer-encoding: chunked\r\n\r\n"
      val twice = open + s"content-length: $first\r\ncontent-length: ${first + second + 1}\r\n\r\n"
      val same = open + s"content-length: $first\r\ncontent-length: $first\r\n\r\n"
      assert(parse(chunked).isInstanceOf[HeadResult.Refused])
      assert(parse(twice).isInstanceOf[HeadResult.Refused])
      assert(parse(same) match
        case HeadResult.Complete(parsed) => parsed.bodyLength == first
        case _ => false)
    }
end WireLaws
