package moonrockz.lander.signalr

import kyo.Chunk
import kyo.Result
import scala.compiletime.testing.typeChecks
import kyo.test.*

/** Unit and boundary tests for SignalR protocol parsing, depth/size limits, state machine, and
  * codecs (`R110–R116`).
  */
class SignalRProtocolTest extends Test[Any]:

  "R110 JSON nesting depth accepts 64 levels, rejects 65, ignores brackets in strings, and serializes 3000 levels" in {
    // {"type":1,"target":"m","arguments":[...]} uses 2 levels for outer object + arguments array,
    // so 62 nested arrays inside arguments reaches total depth 64; 63 reaches depth 65.
    val depth62 = "[" * 62 + "]" * 62
    val depth63 = "[" * 63 + "]" * 63
    val okMsg = s"""{"type":1,"target":"m","arguments":[$depth62]}"""
    val deepMsg = s"""{"type":1,"target":"m","arguments":[$depth63]}"""

    assert(HubMessage.parse(okMsg).isSuccess)
    assert(HubMessage.parse(deepMsg).failure.contains(ProtocolError.MessageTooDeep(64)))

    val stringBrackets = "[" * 200 + "\\\"quoted\\\"" + "]" * 200
    val inStr = s"""{"type":1,"target":"m","arguments":["$stringBrackets"]}"""
    assert(HubMessage.parse(inStr).isSuccess)

    // Deep outgoing HubValue serialization (3,000 nested arrays) must not overflow the call stack.
    var deepVal: HubValue = HubValue.Int64(1L)
    var i = 0
    while i < 3000 do
      deepVal = HubValue.Arr(Vector(deepVal))
      i += 1
    val jsonText = deepVal.toJsonText
    assert(jsonText.startsWith("[" * 3000) && jsonText.endsWith("]" * 3000))
  }

  "R110 SizeLimit applies per unframed message and pending fragment, not across batched messages" in {
    val (pair0, _) = MemoryPair.connect()
    val payload20k = "a" * 20000
    val msg1 = HubMessage
      .Invocation(
        None,
        MethodName.parse("m").getOrElse(sys.error("m")),
        Vector(HubValue.Str(payload20k))
      )
      .toFrame
      .text
    val batched = msg1 + msg1
    // Combined chunk is > 40,000 bytes (> 32,768), but each message is ~20,040 bytes <= 32,768.
    val (server1, outs1) = pair0.serverState.receive(batched)
    assert(server1.isOpen && outs1.count(_.isInstanceOf[Output.Dispatch]) == 2)

    // Exact 32,768-byte message succeeds; 32,769-byte message fails with MessageTooLarge(32768, 32769).
    val prefix = """{"type":1,"target":"m","arguments":[""""
    val suffix = """"]}"""
    val exactStr = "x" * (32768 - prefix.length - suffix.length)
    val exactMsg = prefix + exactStr + suffix
    assert(Utf8.byteLength(exactMsg) == 32768)
    val (server2, outs2) = server1.receive(Framing.frame(exactMsg))
    assert(server2.isOpen && outs2.count(_.isInstanceOf[Output.Dispatch]) == 1)

    val overMsg = prefix + exactStr + "y" + suffix
    assert(Utf8.byteLength(overMsg) == 32769)
    val (server3, outs3) = server2.receive(Framing.frame(overMsg))
    assert(server3.isClosed)
    assert(outs3.contains(Output.Violation(ProtocolError.MessageTooLarge(32768, 32769))))
  }

  "R111 Handshake, negotiate v0/v1/redirect/refused, and secret redaction on invalid JSON" in {
    val s0 = ProtocolState.server()
    val (sBadProto, badOuts) = s0.receive(HandshakeRequest("messagepack", 1).toFrame.text)
    assert(sBadProto.isClosed)
    assert(badOuts.exists {
      case Output.Send(f) => f.text.contains("messagepack")
      case _ => false
    })

    // Hub message before handshake closes with MessageBeforeHandshake and sends no handshake reply.
    val (sEarly, earlyOuts) = s0.receive(HubMessage.Ping.toFrame.text)
    assert(sEarly.isClosed)
    assert(earlyOuts.contains(Output.Violation(ProtocolError.MessageBeforeHandshake)))
    assert(!earlyOuts.exists(_.isInstanceOf[Output.Send]))

    // Negotiate v1 with unknown property + redaction.
    val negJson =
      """{"negotiateVersion":1,"connectionId":"conn-1","connectionToken":"super-secret-tok","useStatefulReconnect":true,"availableTransports":[{"transport":"WebSockets","transferFormats":["Text"]}]}"""
    val parsed = NegotiateResponse.parse(negJson).getOrElse(sys.error("negotiate"))
    assert(parsed.toString.contains("conn-1"))
    assert(!parsed.toString.contains("super-secret-tok"))
    assert(parsed.toString.contains("[REDACTED]"))

    // Truncated token-bearing negotiate JSON must not leak the secret in InvalidJson.
    val truncated = """{"connectionId":"c1","connectionToken":"very-secret-bearer"""
    val err = NegotiateResponse.parse(truncated).failure.getOrElse(sys.error("must fail"))
    assert(
      !err.message.contains("very-secret-bearer") && !err.toString.contains("very-secret-bearer")
    )
  }

  "R112 Invocation ID Unicode scalar length boundary and unpaired surrogate rejection" in {
    val ok128 = "🚀" * 128 // 128 Unicode scalars (256 UTF-16 code units)
    val tooLong129 = "🚀" * 129
    assert(InvocationId.parse(ok128).isSuccess)
    assert(
      InvocationId
        .parse(tooLong129)
        .failure
        .exists(_.rule == IdentifierRule.TooLong(128, 129))
    )
    assert(
      InvocationId
        .parse("bad\uD83Did")
        .failure
        .exists(_.rule == IdentifierRule.UnpairedSurrogate)
    )
  }

  "R112 Smart-constructor boundaries on both sides for every identifier type including EndpointPath" in {
    // EndpointPath: leading '/', non-empty unreserved segments, max 256 chars
    assert(EndpointPath.parse("/chat").exists(_.negotiate == "/chat/negotiate"))
    assert(EndpointPath.parse("/hubs/v1_a-b.c~d").isSuccess)
    assert(EndpointPath.parse("/" + "a" * 255).isSuccess)
    assert(
      EndpointPath.parse("/" + "a" * 256).failure.exists(_.rule == IdentifierRule.TooLong(256, 257))
    )
    assert(EndpointPath.parse("chat").failure.exists(_.rule == IdentifierRule.NoLeadingSlash))
    assert(EndpointPath.parse("/").failure.exists(_.rule == IdentifierRule.EmptySegment))
    assert(EndpointPath.parse("//chat").failure.exists(_.rule == IdentifierRule.EmptySegment))
    assert(EndpointPath.parse("/chat/").failure.exists(_.rule == IdentifierRule.EmptySegment))
    assert(
      EndpointPath.parse("/chat?x=1").failure.exists(_.rule == IdentifierRule.CharNotAllowed('?'))
    )

    // HubName: 1..128 ASCII, starts with letter
    assert(HubName.parse("a" * 128).isSuccess)
    assert(HubName.parse("a" * 129).failure.exists(_.rule == IdentifierRule.TooLong(128, 129)))
    assert(HubName.parse("1hub").failure.exists(_.rule == IdentifierRule.FirstCharNotAllowed('1')))
    assert(HubName.parse("hub.bad").failure.exists(_.rule == IdentifierRule.CharNotAllowed('.')))

    // MethodName & StreamId: 1..128 scalars; MethodName forbids whitespace
    assert(MethodName.parse("m" * 128).isSuccess)
    assert(MethodName.parse("m" * 129).failure.exists(_.rule == IdentifierRule.TooLong(128, 129)))
    assert(
      MethodName.parse("bad method").failure.exists(_.rule == IdentifierRule.CharNotAllowed(' '))
    )
    assert(StreamId.parse("s" * 128).isSuccess)
    assert(StreamId.parse("s" * 129).failure.exists(_.rule == IdentifierRule.TooLong(128, 129)))

    // ConnectionId, ConnectionToken, UserId, GroupName: 1..256 scalars
    assert(ConnectionId.parse("c" * 256).isSuccess)
    assert(ConnectionId.parse("c" * 257).failure.exists(_.rule == IdentifierRule.TooLong(256, 257)))
    assert(ConnectionToken.parse("t" * 256).isSuccess)
    assert(
      ConnectionToken
        .parse("t" * 257)
        .failure
        .exists(e => e.rule == IdentifierRule.TooLong(256, 257) && e.text == "[REDACTED]")
    )
    assert(UserId.parse("u" * 256).isSuccess)
    assert(UserId.parse("u" * 257).failure.exists(_.rule == IdentifierRule.TooLong(256, 257)))
    assert(GroupName.parse("g" * 256).isSuccess)
    assert(GroupName.parse("g" * 257).failure.exists(_.rule == IdentifierRule.TooLong(256, 257)))

    // AccessToken: 1..16384 scalars, redacted errors
    assert(AccessToken.parse("k" * 16384).isSuccess)
    assert(
      AccessToken
        .parse("k" * 16385)
        .failure
        .exists(e => e.rule == IdentifierRule.TooLong(16384, 16385) && e.text == "[REDACTED]")
    )
  }

  "R111 NegotiateResponse accepts versions 0 and 1 and rejects unsupported versions >= 2" in {
    assert(
      NegotiateResponse
        .parse("""{"connectionId":"c0","availableTransports":[]}""")
        .exists {
          case NegotiateResponse.Connection(c) => c.negotiateVersion == NegotiateVersion.Version0
          case _ => false
        }
    )
    assert(
      NegotiateResponse
        .parse(
          """{"negotiateVersion":2,"connectionId":"c2","connectionToken":"t2","availableTransports":[]}"""
        )
        .failure
        .contains(ProtocolError.UnsupportedNegotiateVersion(2))
    )
    assert(
      NegotiateResponse
        .parse(
          """{"negotiateVersion":99,"connectionId":"c99","connectionToken":"t99","availableTransports":[]}"""
        )
        .failure
        .contains(ProtocolError.UnsupportedNegotiateVersion(99))
    )
  }

  "R113 Same-direction streamId vs server-started invocationId collision is rejected" in {
    val (pair0, _) = MemoryPair.connect()
    val confirm = MethodName.parse("confirm").getOrElse(sys.error("confirm"))
    val upload = MethodName.parse("upload").getOrElse(sys.error("upload"))
    // Server starts a client call -> allocates "s0" in Server.started.
    val (server1, invoked, _) = pair0.serverState
      .call(CallMode.Blocking, confirm, Vector.empty)
      .getOrElse(sys.error("server call"))
    val serverCallId = invoked.invocationId.getOrElse(sys.error("id"))
    val collidingStream = StreamId.parse(serverCallId.value).getOrElse(sys.error("sid"))

    // Client sends Invocation declaring streamIds = [serverCallId] -> must be rejected!
    val hostile = HubMessage.Invocation(
      Some(InvocationId.parse("99").getOrElse(sys.error("99"))),
      upload,
      Vector.empty,
      Vector(collidingStream)
    )
    val (server2, outs) = server1.receive(hostile.toFrame.text)
    assert(server2.isClosed)
    assert(outs.contains(Output.Violation(ProtocolError.StreamIdInUse(collidingStream))))
  }

  "R115 R116 Timestamp 7-digit vs 8-digit precision, strict integers, and HubMap order" in {
    val ts7 = Timestamp.parse("2026-12-01T10:15:00.1234567+02:00").getOrElse(sys.error("ts7"))
    assert(ts7.toString == "2026-12-01T08:15:00.1234567Z")
    val ts8 = Timestamp.parse("2026-12-01T10:15:00.12345678Z")
    assert(ts8.failure.exists(_.rule == TimestampRule.TooPrecise))
    assert(
      Timestamp.fromUnix(0L, 50).failure.exists(_.rule == TimestampRule.InvalidNanoseconds(50))
    )

    val expInt = HubValue.parseJson("1e2").getOrElse(sys.error("1e2"))
    assert(Codec.int.decode(expInt) == Result.succeed(100))

    val frac = HubValue.parseJson("1.5").getOrElse(sys.error("1.5"))
    assert(Codec.int.decode(frac).failure.exists(_.isInstanceOf[CodecError.NotAnInteger]))

    val map = HubMap.Empty
      .add("b", HubValue.Int64(1L))
      .flatMap(_.add("a", HubValue.Int64(2L)))
      .getOrElse(sys.error("map"))
    assert(HubValue.Obj(map).toJsonText == """{"b":1,"a":2}""")
    assert(map.add("a", HubValue.Int64(3L)).failure.contains(HubValueError.DuplicateKey("a")))

    val bytesJson = Codec.bytes.encode(Chunk[Byte](1, 2)).getOrElse(sys.error("bytes")).toJsonText
    assert(bytesJson == "\"AQI=\"")
  }

  "R110 a text cannot take the place of a frame" in {
    assert(typeChecks("Output.Send(HubMessage.Ping.toFrame)"))
    assert(!typeChecks("Output.Send(HubMessage.Ping.toJsonText)"))
    assert(!typeChecks("""Output.Send(Framing.frame("{}"))"""))
    assert(typeChecks("HubMessage.parse(HubMessage.Ping.toJsonText)"))
    assert(!typeChecks("HubMessage.parse(HubMessage.Ping.toFrame)"))
  }
end SignalRProtocolTest
