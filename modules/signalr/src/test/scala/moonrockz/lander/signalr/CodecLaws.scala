package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result
import kyo.test.*
import kyo.test.prop.*

/** Property-based round-trip and strict-number laws for SignalR payload codecs (`R115–R116`). */
class CodecLaws extends PropertyTest[Any]:

  private val genSafeLong: Gen[Long] =
    Gen.int.map(_.toLong * 1000L)

  private val genBytes: Gen[Chunk[Byte]] =
    Gen.list(Gen.int.map(_.toByte)).map(xs => Chunk.from(xs.take(40)))

  private val genTimestamp: Gen[Timestamp] =
    for
      secRaw <- Gen.int
      ticksRaw <- Gen.int
    yield
      val sec = secRaw.toLong * 10L
      val ticks = math.abs(ticksRaw % 10_000_000)
      Timestamp.fromUnix(sec, ticks * 100).getOrElse(sys.error("valid timestamp"))

  private enum Priority derives CanEqual:
    case Low
    case Normal
    case High

  private val genPriority: Gen[Priority] =
    Gen.oneOf(Priority.Low, Priority.Normal, Priority.High)

  final private case class ChatNote(
      userName: String,
      priority: Priority,
      sentAt: Timestamp,
      payload: Chunk[Byte]
  ) derives CanEqual

  private val chatNoteCodec: Codec[ChatNote] =
    Codec.record4(
      ChatNote.apply,
      Codec.field("user_name", Codec.string, _.userName),
      Codec.field("priority", Codec.enumeration(Priority.values.toVector), _.priority),
      Codec.field("sent_at", Codec.timestamp, _.sentAt),
      Codec.field("payload", Codec.bytes, _.payload)
    )

  "R115 R116 Base64 round-trips arbitrary byte chunks" -
    forAll(genBytes) { bytes =>
      val encoded = Base64.encode(bytes)
      assert(Base64.decode(encoded).contains(bytes))
    }

  "R115 R116 100-ns UTC Timestamp round-trips through canonical ISO-8601 text" -
    forAll(genTimestamp) { ts =>
      val text = ts.toString
      assert(text.endsWith("Z"))
      assert(Timestamp.parse(text) == Result.succeed(ts))
    }

  "R115 R116 Record codec round-trips through JSON wire text with camelCase properties" -
    forAll(
      Gen.oneOf("ana", "bob", "carol_42"),
      genPriority,
      genTimestamp,
      genBytes
    ) { (user, priority, ts, payload) =>
      val note = ChatNote(user, priority, ts, payload)
      val hv = chatNoteCodec.encode(note).getOrElse(sys.error("encode"))
      val jsonText = hv.toJsonText
      assert(jsonText.contains("\"userName\":") && jsonText.contains("\"sentAt\":"))
      val reparsed = HubValue.parseJson(jsonText).getOrElse(sys.error("parseJson"))
      assert(chatNoteCodec.decode(reparsed) == Result.succeed(note))
    }

  "R116 Safe int64 codec accepts within ±(2^53 - 1) and rejects outside; int64AsText handles full Long" -
    forAll(Gen.long) { n =>
      val asText = Codec.int64AsText.encode(n).flatMap(Codec.int64AsText.decode(_))
      assert(asText == Result.succeed(n))

      val safe = Codec.int64.encode(n)
      if n >= -Codec.MaxSafeInteger && n <= Codec.MaxSafeInteger then
        assert(safe.flatMap(Codec.int64.decode(_)) == Result.succeed(n))
      else assert(safe.failure.exists(_.isInstanceOf[CodecError.IntegerOutOfRange]))
    }

  "R115 Positional args2 round-trips tuples" -
    forAll(Gen.oneOf("ana", "bob"), genSafeLong) { (name, count) =>
      val args = Arguments.args2(Codec.string, Codec.int64)
      val encoded = args.encode((name, count)).getOrElse(sys.error("encode"))
      assert(args.decode(encoded) == Result.succeed((name, count)))
    }
end CodecLaws
