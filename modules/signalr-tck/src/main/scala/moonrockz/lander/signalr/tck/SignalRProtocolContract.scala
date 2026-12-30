package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.{KeepAliveEvent, KeepAliveLoop}
import moonrockz.lander.signalr.*
// `kyo-http` brings `kyo.Codec` on the JVM, so the hub codec is imported by name.
import moonrockz.lander.signalr.Codec

/** Public black-box driver facade for `SignalRProtocolContract`.
  *
  * Supply any implementation of the SignalR Hub Protocol v1, payload codecs, and keep-alive timer
  * without granting access to internal classes.
  */
trait SignalRProtocolDriver:
  def serverState(
      maxSize: SizeLimit = SizeLimit.DefaultMessageSize,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): ProtocolState = ProtocolState.server(maxSize, maxDepth)

  def clientState(
      maxSize: Option[SizeLimit] = None,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): (ProtocolState, Vector[Output]) = ProtocolState.client(maxSize, maxDepth)

  def connectPair(
      serverMaxSize: SizeLimit = SizeLimit.DefaultMessageSize,
      serverMaxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): (MemoryPair, Vector[PairEvent]) =
    MemoryPair.connect(serverMaxSize = serverMaxSize, serverMaxDepth = serverMaxDepth)

  def parseMessage(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, HubMessage] =
    HubMessage.parse(text, maxDepth)

  def parseNegotiate(
      text: String,
      maxDepth: DepthLimit = DepthLimit.DefaultMessageDepth
  ): Result[ProtocolError, NegotiateResponse] =
    NegotiateResponse.parse(text, maxDepth)

  def awaitKeepAlive(readState: => KeepAlive < Sync): KeepAliveEvent < Async =
    KeepAliveLoop.awaitNext(readState)
end SignalRProtocolDriver

/** Reusable cross-platform black-box Technology Compatibility Kit for SignalR Hub Protocol v1,
  * payload codecs, and virtual-time keep-alive boundaries (`R110–R116`).
  */
abstract class SignalRProtocolContract extends Test[Async]:
  def driver: SignalRProtocolDriver

  private def method(name: String): MethodName =
    MethodName.parse(name).getOrElse(sys.error(s"invalid method $name"))

  private def invId(id: String): InvocationId =
    InvocationId.parse(id).getOrElse(sys.error(s"invalid invId $id"))

  private def streamId(id: String): StreamId =
    StreamId.parse(id).getOrElse(sys.error(s"invalid streamId $id"))

  "R110 framing handles batched messages, split frames, surrogate pairs, depth 64/65, and per-message size limits" in {
    val rs = Framing.RecordSeparator
    val (buf1, msgs1) = FrameBuffer.Empty.push(s"""{"type":6}$rs{"type":6}$rs""")
    assert(buf1.pendingText.isEmpty && msgs1 == Vector("""{"type":6}""", """{"type":6}"""))

    val (buf2, msgs2) = FrameBuffer.Empty.push("""{"type":""")
    assert(msgs2.isEmpty)
    val (buf3, msgs3) = buf2.push(s"""6}$rs""")
    assert(buf3.pendingText.isEmpty && msgs3 == Vector("""{"type":6}"""))

    // Split surrogate pair across two chunks must preserve exact UTF-8 byte count.
    val (sBuf1, _) = FrameBuffer.Empty.push("\uD83D")
    val (sBuf2, _) = sBuf1.push("\uDE80")
    assert(sBuf2.pendingText == "🚀" && sBuf2.pendingUtf8Length == 4)

    // Depth 64 succeeds, 65 fails with MessageTooDeep(64); brackets inside strings do not count.
    val d62 = "[" * 62 + "]" * 62
    val d63 = "[" * 63 + "]" * 63
    assert(driver.parseMessage(s"""{"type":1,"target":"m","arguments":[$d62]}""").isSuccess)
    assert(
      driver
        .parseMessage(s"""{"type":1,"target":"m","arguments":[$d63]}""")
        .failure
        .contains(ProtocolError.MessageTooDeep(64))
    )
    assert(
      driver
        .parseMessage(s"""{"type":1,"target":"m","arguments":["${"[" * 200}"]}""")
        .isSuccess
    )

    // Oversized pre-handshake fragment closes with Violation and Closed, emitting NO type-7 Close frame.
    val tinyLimit = SizeLimit.bytes(16).getOrElse(sys.error("tiny"))
    val (sPreHs, preHsOuts) = driver.serverState(maxSize = tinyLimit).receive("a" * 20)
    assert(sPreHs.isClosed)
    assert(preHsOuts.contains(Output.Violation(ProtocolError.MessageTooLarge(16, 20))))
    assert(!preHsOuts.exists(_.isInstanceOf[Output.Send]))

    // Oversized incomplete trailing fragment closes immediately before 0x1E arrives.
    // Limit 40 allows the 31-byte JSON v1 handshake to open, then rejects a 41-byte fragment.
    val smallLimit = SizeLimit.bytes(40).getOrElse(sys.error("size"))
    val (pair0, _) = driver.connectPair(serverMaxSize = smallLimit)
    assert(pair0.serverState.isOpen)
    val (sClosed, outs) = pair0.serverState.receive("a" * 41)
    assert(sClosed.isClosed)
    assert(outs.contains(Output.Violation(ProtocolError.MessageTooLarge(40, 41))))
    assert(outs.exists {
      case Output.Send(f) => f.text.contains("40") && !f.text.contains("\"allowReconnect\":true")
      case _ => false
    })
  }

  "R111 handshake accepts json v1, refuses other protocols, closes on early hub frame, and redacts negotiate secrets" in {
    val s0 = driver.serverState()
    val (sOk, okOuts) = s0.receive(HandshakeRequest.JsonV1.toFrame.text)
    assert(sOk.isOpen && okOuts.contains(Output.Send(HandshakeResponse.Accepted.toFrame)))
    assert(okOuts.contains(Output.HandshakeCompleted))

    val (sRefused, refOuts) = s0.receive(HandshakeRequest("messagepack", 1).toFrame.text)
    assert(sRefused.isClosed)
    assert(refOuts.exists {
      case Output.Send(f) => f.text.contains("messagepack")
      case _ => false
    })

    val (sEarly, earlyOuts) = s0.receive(HubMessage.Ping.toFrame.text)
    assert(
      sEarly.isClosed && earlyOuts.contains(Output.Violation(ProtocolError.MessageBeforeHandshake))
    )
    assert(!earlyOuts.exists(_.isInstanceOf[Output.Send]))

    val negV1 =
      """{"negotiateVersion":1,"connectionId":"cid-9","connectionToken":"tok-secret-99","useStatefulReconnect":true,"availableTransports":[{"transport":"WebSockets","transferFormats":["Text"]}]}"""
    val neg = driver.parseNegotiate(negV1).getOrElse(sys.error("neg"))
    assert(neg.toString.contains("cid-9") && !neg.toString.contains("tok-secret-99"))

    val negRefused = driver.parseNegotiate("""{"error":"This connection is not allowed."}""")
    assert(
      negRefused == Result.succeed(NegotiateResponse.Refused("This connection is not allowed."))
    )

    val negRedirect =
      driver.parseNegotiate("""{"url":"https://hub.example/chat","accessToken":"jwt-secret-1"}""")
    assert(
      negRedirect.exists(r =>
        !r.toString.contains("jwt-secret-1") && r.toString.contains("[REDACTED]")
      )
    )

    val badNegErr =
      driver
        .parseNegotiate("""{"connectionId":"c1","connectionToken":"leak-me-not""")
        .failure
        .getOrElse(sys.error("fail"))
    assert(
      !badNegErr.message.contains("leak-me-not") && !badNegErr.toString.contains("leak-me-not")
    )
    assert(
      driver
        .parseNegotiate("""{"negotiateVersion":2,"connectionId":"c2","connectionToken":"t2"}""")
        .failure
        .contains(ProtocolError.UnsupportedNegotiateVersion(2))
    )
  }

  "R112 strict message validation rejects unknown fields, dual result+error completions, type 8, and headers on Ping" in {
    assert(
      driver
        .parseMessage("""{"type":1,"arguments":[]}""")
        .failure
        .contains(ProtocolError.MissingField("target"))
    )
    assert(
      driver
        .parseMessage("""{"type":6,"extra":1}""")
        .failure
        .contains(ProtocolError.UnknownField("extra"))
    )
    assert(
      driver
        .parseMessage("""{"type":6,"headers":{"a":"b"}}""")
        .failure
        .contains(ProtocolError.UnknownField("headers"))
    )
    assert(
      driver
        .parseMessage("""{"type":8,"sequenceId":1}""")
        .failure
        .contains(ProtocolError.UnsupportedMessageType(8))
    )
    assert(
      driver
        .parseMessage("""{"type":3,"invocationId":"1","result":1,"error":"x"}""")
        .failure
        .contains(ProtocolError.ResultAndError(invId("1")))
    )
    val withHeaders = driver
      .parseMessage(
        """{"type":1,"invocationId":"7","target":"send","arguments":["hi"],"streamIds":["s1"],"headers":{"trace":"abc"}}"""
      )
      .getOrElse(sys.error("valid inv"))
    withHeaders match
      case HubMessage.Invocation(Some(id), target, args, sids, headers) =>
        assert(id == invId("7") && target == method("send"))
        assert(args == Vector(HubValue.Str("hi")) && sids == Vector(streamId("s1")))
        assert(headers.get("trace").contains("abc"))
      case other => fail(s"unexpected $other")

    val close = driver
      .parseMessage("""{"type":7,"error":"restart","allowReconnect":true}""")
      .getOrElse(sys.error("close"))
    assert(close == HubMessage.Close(Some("restart"), allowReconnect = true))
  }

  "R113 endpoint state enforces opposite-side ID independence, same-direction collision rejection, streaming, uploads, and cancel" in {
    val (pair0, _) = driver.connectPair()
    // Opposite sides may independently use invocation ID "4".
    val clientInv4 =
      HubMessage.Invocation(Some(invId("4")), method("echo"), Vector(HubValue.Int64(1L)))
    val (s1, sOuts1) = pair0.serverState.receive(clientInv4.toFrame.text)
    assert(s1.isOpen && sOuts1.exists(_.isInstanceOf[Output.Dispatch]))

    // Duplicate open ID "4" from same side violates protocol.
    val (sDup, dupOuts) = s1.receive(clientInv4.toFrame.text)
    assert(
      sDup.isClosed && dupOuts.contains(
        Output.Violation(ProtocolError.InvocationIdInUse(invId("4")))
      )
    )

    // Server starts a client call and client tries to reuse that ID as an upload streamId -> rejected!
    val (s2, srvInvoked, _) =
      s1.call(CallMode.Blocking, method("confirm"), Vector.empty).getOrElse(sys.error("call"))
    val srvId = srvInvoked.invocationId.getOrElse(sys.error("srvId"))
    val collidingSid = streamId(srvId.value)
    val hostileUpload =
      HubMessage.Invocation(Some(invId("55")), method("upload"), Vector.empty, Vector(collidingSid))
    val (sCollision, colOuts) = s2.receive(hostileUpload.toFrame.text)
    assert(
      sCollision.isClosed && colOuts.contains(
        Output.Violation(ProtocolError.StreamIdInUse(collidingSid))
      )
    )

    // Streaming invocation: 3 items + completion, and cancellation suppresses further items.
    val (pair1, streamInvoked, _) =
      pair0
        .clientCall(CallMode.Streaming, method("ticks"), Vector.empty)
        .getOrElse(sys.error("stream"))
    val sInvId = streamInvoked.invocationId.getOrElse(sys.error("sInvId"))
    val (pair2, ev1) =
      pair1.onServer(_.sendItem(sInvId, HubValue.Int64(1L))).getOrElse(sys.error("i1"))
    assert(ev1.contains(PairEvent(Role.Client, Output.ItemReceived(sInvId, HubValue.Int64(1L)))))
    val (pair3, evCancel) = pair2.onClient(_.cancel(sInvId)).getOrElse(sys.error("cancel"))
    assert(evCancel.contains(PairEvent(Role.Server, Output.CancelRequested(sInvId))))
    // Sending another item after cancel is silently dropped; completion still flows.
    val (pair4, evDropped) =
      pair3.onServer(_.sendItem(sInvId, HubValue.Int64(2L))).getOrElse(sys.error("i2"))
    assert(evDropped.isEmpty)
    val (pair5, evDone) =
      pair4.onServer(_.complete(sInvId, Outcome.NoResult)).getOrElse(sys.error("done"))
    assert(evDone.contains(PairEvent(Role.Client, Output.Completed(sInvId, Outcome.NoResult))))
    // Unknown cancel keeps connection open.
    val (sAfterUnknown, unknownCancelOuts) =
      pair5.serverState.receive(HubMessage.CancelInvocation(invId("does-not-exist")).toFrame.text)
    assert(sAfterUnknown.isOpen && unknownCancelOuts.isEmpty)

    // Upload stream: items + completion + duplicate streamId violation.
    val (pair6, upInvoked, _) =
      pair5
        .clientCall(CallMode.Blocking, method("sum"), Vector.empty, uploads = 1)
        .getOrElse(sys.error("up"))
    val uSid = upInvoked.streamIds.head
    val (pair7, evU1) =
      pair6.onClient(_.uploadItem(uSid, HubValue.Int64(10L))).getOrElse(sys.error("u1"))
    assert(evU1.contains(PairEvent(Role.Server, Output.UploadItem(uSid, HubValue.Int64(10L)))))
    val (pair8, evUEnd) = pair7.onClient(_.endUpload(uSid)).getOrElse(sys.error("uend"))
    assert(evUEnd.contains(PairEvent(Role.Server, Output.UploadEnded(uSid, None))))
    assert(pair8.serverState.openUploadCount == 0)

    // Upload stream ending with Outcome.Result violates the protocol (ResultAfterStreamItems).
    val (pair9, badUpInvoked, _) =
      pair8
        .clientCall(CallMode.Blocking, method("sum"), Vector.empty, uploads = 1)
        .getOrElse(sys.error("up2"))
    val badSid = badUpInvoked.streamIds.head
    val illegalUploadResult =
      HubMessage.Completion(invId(badSid.value), Outcome.Result(HubValue.Int64(42L)))
    val (sBadUp, badUpOuts) = pair9.serverState.receive(illegalUploadResult.toFrame.text)
    assert(sBadUp.isClosed)
    assert(
      badUpOuts.contains(
        Output.Violation(ProtocolError.ResultAfterStreamItems(invId(badSid.value)))
      )
    )
    assert(badUpOuts.exists {
      case Output.Send(f) =>
        f.text.contains("\"type\":7") && !f.text.contains("\"allowReconnect\":true")
      case _ => false
    })
  }

  "R114 virtual-time KeepAlive boundaries fire at exact handshake timeout, keep-alive interval, and peer timeout" in
    Clock.withTimeControl { control =>
      val hsLimit = TimeLimit.ofMillis(100).getOrElse(sys.error("hs"))
      val pingLimit = TimeLimit.ofMillis(150).getOrElse(sys.error("ping"))
      val peerLimit = TimeLimit.ofMillis(300).getOrElse(sys.error("peer"))

      for
        start <- Clock.now
        stateRef <- AtomicRef.init(
          KeepAlive.create(
            start.toJava.toEpochMilli,
            interval = pingLimit,
            timeout = peerLimit,
            handshakeTimeout = hsLimit
          )
        )
        // 1. Handshake timeout: still waiting at 99 ms, fires at 100 ms.
        hsFiber <- Fiber.init(driver.awaitKeepAlive(stateRef.get))
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(99.millis, Duration.Zero)
        doneBeforeHs <- hsFiber.done
        _ <- control.advance(1.millis, Duration.Zero)
        hsEvent <- hsFiber.get
        // 2. After handshake: keep-alive ping still waiting at +149 ms, fires at +150 ms.
        afterHs <- Clock.now
        _ <- stateRef
          .updateAndGet(
            _.handshakeCompleted(afterHs.toJava.toEpochMilli).sent(afterHs.toJava.toEpochMilli)
          )
          .unit
        pingFiber <- Fiber.init(driver.awaitKeepAlive(stateRef.get))
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(149.millis, Duration.Zero)
        doneBeforePing <- pingFiber.done
        _ <- control.advance(1.millis, Duration.Zero)
        pingEvent <- pingFiber.get
        // 3. After sending ping (no peer traffic): peer timeout waits at 299 ms total, fires at 300 ms.
        afterPing <- Clock.now
        _ <- stateRef.updateAndGet(_.sent(afterPing.toJava.toEpochMilli)).unit
        timeoutFiber <- Fiber.init(driver.awaitKeepAlive(stateRef.get))
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(149.millis, Duration.Zero)
        doneBeforeTimeout <- timeoutFiber.done
        _ <- control.advance(1.millis, Duration.Zero)
        timeoutEvent <- timeoutFiber.get
      yield
        assert(!doneBeforeHs && hsEvent == KeepAliveEvent.HandshakeTimedOut)
        assert(!doneBeforePing && pingEvent == KeepAliveEvent.SendPing)
        assert(!doneBeforeTimeout && timeoutEvent == KeepAliveEvent.TimedOut)
      end for
    }

  "R115 R116 payload codecs enforce smart constructors with paths, arity checks, safe JS integers, and enum modes" in {
    val userCodec = Codec.string.parse(UserId.parse, _.value)(using _.message)
    val args = Arguments.args2(userCodec, Codec.int)

    val badArg = args.decode(Vector(HubValue.Str(""), HubValue.Int64(1L)))
    badArg match
      case Result.Failure(CodecError.Rejected(path, _, _)) =>
        assert(path == ValuePath.named("arguments").index(0))
      case other => fail(s"expected Rejected at arguments[0], got $other")

    val badArity = args.decode(Vector(HubValue.Str("ana")))
    assert(badArity.failure.contains(CodecError.LengthMismatch(ValuePath.named("arguments"), 2, 1)))

    // Safe JS integer boundary: 2^53 - 1 succeeds, 2^53 fails unless int64AsText is chosen.
    assert(Codec.int64.encode(9007199254740991L).isSuccess)
    assert(
      Codec.int64
        .encode(9007199254740992L)
        .failure
        .exists(_.isInstanceOf[CodecError.IntegerOutOfRange])
    )
    assert(
      Codec.int64AsText.encode(9007199254740992L).map(_.toJsonText) ==
        Result.succeed("\"9007199254740992\"")
    )

    // Enum numeric default vs explicit string names.
    val mapping =
      EnumMapping.from(Vector("low" -> "Low", "high" -> "High")).getOrElse(sys.error("map"))
    val strEnum = Codec.enumNames(mapping)
    assert(strEnum.encode("high") == Result.succeed(HubValue.Str("High")))
    assert(strEnum.decode(HubValue.Str("high")) == Result.succeed("high"))
  }
end SignalRProtocolContract
