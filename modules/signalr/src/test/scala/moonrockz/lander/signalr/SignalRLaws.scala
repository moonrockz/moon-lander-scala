package moonrockz.lander.signalr

import java.nio.charset.StandardCharsets
import kyo.Result
import kyo.test.*
import kyo.test.prop.*

/** Property-based algebraic and boundary laws for SignalR framing, limits, identifiers, and message
  * wire serialization (`R110–R113`).
  */
class SignalRLaws extends PropertyTest[Any]:

  private val asciiLetters: Vector[Char] = (('a' to 'z') ++ ('A' to 'Z')).toVector
  private val hubChars: Vector[Char] = asciiLetters ++ ('0' to '9') ++ Vector('-', '_')
  private val safeChars: Vector[Char] =
    (('a' to 'z') ++ ('0' to '9') ++ Vector('_', '-', '.')).toVector

  private val genHubName: Gen[HubName] =
    for
      head <- Gen.oneOf(asciiLetters*)
      tail <- Gen.list(Gen.oneOf(hubChars*)).map(_.take(20))
    yield HubName.parse(head.toString + tail.mkString).getOrElse(sys.error("valid hub name"))

  private val genSafeText: Gen[String] =
    for
      head <- Gen.oneOf(safeChars*)
      tail <- Gen.list(Gen.oneOf(safeChars*)).map(_.take(20))
    yield head.toString + tail.mkString

  private val genMethodName: Gen[MethodName] =
    genSafeText.map(s => MethodName.parse(s).getOrElse(sys.error("valid method name")))

  private val genInvocationId: Gen[InvocationId] =
    genSafeText.map(s => InvocationId.parse(s).getOrElse(sys.error("valid invocation id")))

  private val genStreamId: Gen[StreamId] =
    genSafeText.map(s => StreamId.parse(s).getOrElse(sys.error("valid stream id")))

  private val genSimpleHubValue: Gen[HubValue] =
    for
      tag <- Gen.oneOf(0, 1, 2, 3)
      b <- Gen.boolean
      n <- Gen.long
      s <- genSafeText
    yield tag match
      case 0 => HubValue.Null
      case 1 => HubValue.Bool(b)
      case 2 => HubValue.Int64(n)
      case _ => HubValue.Str(s)

  private val genHeaders: Gen[Headers] =
    Gen.list(genSafeText).map { keys =>
      val unique = keys.take(3).distinct.map(k => k -> s"v-$k")
      Headers.from(unique).getOrElse(Headers.Empty)
    }

  private val genOutcome: Gen[Outcome] =
    for
      tag <- Gen.oneOf(0, 1, 2)
      v <- genSimpleHubValue
      err <- genSafeText
    yield tag match
      case 0 => Outcome.NoResult
      case 1 => Outcome.Result(v)
      case _ => Outcome.Error(err)

  private def optOf[A](g: Gen[A]): Gen[Option[A]] =
    for
      present <- Gen.boolean
      v <- g
    yield if present then Some(v) else None

  private val genHubMessage: Gen[HubMessage] =
    for
      kind <- Gen.oneOf(1, 2, 3, 4, 5, 6, 7)
      idOpt <- optOf(genInvocationId)
      id <- genInvocationId
      target <- genMethodName
      args <- Gen.list(genSimpleHubValue).map(_.take(3).toVector)
      sids <- Gen.list(genStreamId).map(_.take(2).toVector)
      item <- genSimpleHubValue
      outcome <- genOutcome
      errOpt <- optOf(genSafeText)
      allow <- Gen.boolean
      headers <- genHeaders
    yield kind match
      case 1 => HubMessage.Invocation(idOpt, target, args, sids, headers)
      case 2 => HubMessage.StreamItem(id, item, headers)
      case 3 => HubMessage.Completion(id, outcome, headers)
      case 4 => HubMessage.StreamInvocation(id, target, args, sids, headers)
      case 5 => HubMessage.CancelInvocation(id, headers)
      case 6 => HubMessage.Ping
      case _ => HubMessage.Close(errOpt, allow, headers)

  "R110 positive SizeLimit, DepthLimit, and CountLimit round-trip and reject non-positive values" -
    forAll(Gen.int) { n =>
      val size = SizeLimit.bytes(n)
      val depth = DepthLimit.levels(n)
      val count = CountLimit.of(n)
      if n > 0 then
        assert(size.exists(_.toBytes == n))
        assert(depth.exists(_.toLevels == n))
        assert(count.exists(_.toInt == n))
      else
        assert(size.failure.contains(LimitError.NotPositiveSize(n)))
        assert(depth.failure.contains(LimitError.NotPositiveDepth(n)))
        assert(count.failure.contains(LimitError.NotPositiveCount(n)))
    }

  "R110 Utf8.byteLength matches UTF-8 encoding across ASCII, BMP, and astral scalar strings" -
    forAll(Gen.list(Gen.oneOf("a", "é", "中", "🚀"))) { parts =>
      val text = parts.take(24).mkString
      assert(Utf8.byteLength(text) == text.getBytes(StandardCharsets.UTF_8).length)
    }

  "R110 FrameBuffer chunk splitting is associative even across split UTF-16 surrogate pairs" -
    forAll(
      Gen.list(Gen.oneOf("hello", "🚀", "é中", Framing.RecordSeparator.toString)),
      Gen.oneOf(1, 2, 3, 4, 5)
    ) { (pieces, chunkSize) =>
      val full = pieces.take(12).mkString
      val (wholeBuf, wholeMsgs) = FrameBuffer.Empty.push(full)
      val chunks = full.grouped(chunkSize).toVector
      val (splitBuf, splitMsgs) = chunks.foldLeft((FrameBuffer.Empty, Vector.empty[String])) {
        case ((buf, acc), chunk) =>
          val (next, msgs) = buf.push(chunk)
          (next, acc ++ msgs)
      }
      assert(splitMsgs == wholeMsgs)
      assert(splitBuf == wholeBuf)
      assert(splitBuf.pendingUtf8Length == Utf8.byteLength(splitBuf.pendingText))
    }

  "R111 ConnectionToken and AccessToken redact raw text in toString and parse errors" -
    forAll(genSafeText) { suffix =>
      val secret = s"tokSecret_$suffix"
      val token = ConnectionToken.parse(secret).getOrElse(sys.error("valid token"))
      val access = AccessToken.parse(secret).getOrElse(sys.error("valid access token"))
      assert(token.expose == secret && token.toString == "[REDACTED]")
      assert(access.expose == secret && access.toString == "[REDACTED]")

      val badInput = s"$secret bad-space"
      val badConnErr = ConnectionToken.parse(badInput).failure.getOrElse(sys.error("must fail"))
      val badAccessErr = AccessToken.parse(badInput).failure.getOrElse(sys.error("must fail"))
      assert(!badConnErr.message.contains(secret) && !badConnErr.toString.contains(secret))
      assert(!badAccessErr.message.contains(secret) && !badAccessErr.toString.contains(secret))
    }

  "R112 HubName smart constructor accepts valid names and round-trips" -
    forAll(genHubName) { name =>
      assert(HubName.parse(name.value) == Result.succeed(name))
    }

  "R112 HubMessage JSON round-trips identically for all 7 message types" -
    forAll(genHubMessage) { msg =>
      val encoded = msg.toJsonText
      val decoded = HubMessage.parse(encoded)
      assert(decoded == Result.succeed(msg))
    }

  "R110 a frame holds one whole message, and its only separator is at the end" -
    forAll(genHubMessage) { msg =>
      val text = msg.toFrame.text
      assert(FrameBuffer.Empty.push(text) == (FrameBuffer.Empty, Vector(msg.toJsonText)))
      assert(text.indexOf(Framing.RecordSeparator.toInt) == text.length - 1)
    }

  "R110 a separator inside a text of a message is escaped, so the frame stays one message" -
    forAll(Gen.list(Gen.oneOf("a", "🚀", Framing.RecordSeparator.toString))) { parts =>
      val refused = HandshakeResponse.Refused(parts.mkString)
      val close = HubMessage.Close(Some(parts.mkString), allowReconnect = false)
      Vector(refused.toFrame, close.toFrame).foreach(frame =>
        assert(FrameBuffer.Empty.push(frame.text)._2.size == 1)
      )
    }
end SignalRLaws
