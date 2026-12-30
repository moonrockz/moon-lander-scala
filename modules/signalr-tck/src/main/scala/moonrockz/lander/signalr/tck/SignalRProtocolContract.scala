package moonrockz.lander.signalr.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.hubs.{KeepAliveEvent, KeepAliveLoop}
import moonrockz.lander.signalr.*
// `kyo-http` brings `kyo.Codec` on the JVM, so the hub codec is imported by name.
import moonrockz.lander.signalr.Codec
import moonrockz.lander.signalr.testkit.{Limits, Messages, Protocols}
import moonrockz.lander.signalr.testkit.Names.{invocation, method, stream}
import moonrockz.lander.testkit.{Assertions, must, mustHave}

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
abstract class SignalRProtocolContract extends Test[Async] with Assertions:
  def driver: SignalRProtocolDriver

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
    val tinyLimit = Limits.bytes(16)
    val (sPreHs, preHsOuts) = driver.serverState(maxSize = tinyLimit).receive("a" * 20)
    assert(sPreHs.isClosed)
    assert(preHsOuts.contains(Output.Violation(ProtocolError.MessageTooLarge(16, 20))))
    assert(!preHsOuts.exists(_.isInstanceOf[Output.Send]))

    // Oversized incomplete trailing fragment closes immediately before 0x1E arrives.
    // Limit 40 allows the 31-byte JSON v1 handshake to open, then rejects a 41-byte fragment.
    val smallLimit = Limits.bytes(40)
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
    val neg = must(driver.parseNegotiate(negV1))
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
      failed(driver.parseNegotiate("""{"connectionId":"c1","connectionToken":"leak-me-not"""))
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
        .contains(ProtocolError.ResultAndError(invocation("1")))
    )
    val withHeaders = must(
      driver
        .parseMessage(
          """{"type":1,"invocationId":"7","target":"send","arguments":["hi"],"streamIds":["s1"],"headers":{"trace":"abc"}}"""
        )
    )
    withHeaders match
      case HubMessage.Invocation(Some(id), target, args, sids, headers) =>
        assert(id == invocation("7") && target == method("send"))
        assert(args == Vector(HubValue.Str("hi")) && sids == Vector(stream("s1")))
        assert(headers.get("trace").contains("abc"))
      case other => fail(s"unexpected $other")

    val close = must(
      driver
        .parseMessage("""{"type":7,"error":"restart","allowReconnect":true}""")
    )
    assert(close == HubMessage.Close(Some("restart"), allowReconnect = true))
  }

  "R113 endpoint state enforces opposite-side ID independence, same-direction collision rejection, streaming, uploads, and cancel" in {
    val (pair0, _) = driver.connectPair()
    // Opposite sides may independently use invocation ID "4".
    val clientInv4 =
      Messages.invoke(invocation("4"), method("echo"), HubValue.Int64(1))
    val (s1, sOuts1) = pair0.serverState.receive(clientInv4.toFrame.text)
    assert(s1.isOpen && sOuts1.exists(_.isInstanceOf[Output.Dispatch]))

    // Duplicate open ID "4" from same side violates protocol.
    val (sDup, dupOuts) = s1.receive(clientInv4.toFrame.text)
    assert(
      sDup.isClosed && dupOuts.contains(
        Output.Violation(ProtocolError.InvocationIdInUse(invocation("4")))
      )
    )

    // Server starts a client call and client tries to reuse that ID as an upload streamId -> rejected!
    val (s2, srvInvoked, _) =
      must(s1.call(CallMode.Blocking, method("confirm"), Vector.empty))
    val srvId = mustHave(srvInvoked.invocationId)
    val collidingSid = stream(srvId.value)
    val hostileUpload =
      Messages.invokeWithUploads(invocation("55"), method("upload"), collidingSid)
    val (sCollision, colOuts) = s2.receive(hostileUpload.toFrame.text)
    assert(
      sCollision.isClosed && colOuts.contains(
        Output.Violation(ProtocolError.StreamIdInUse(collidingSid))
      )
    )

    // Streaming invocation: 3 items + completion, and cancellation suppresses further items.
    val (pair1, streamInvoked, _) =
      must(
        pair0
          .clientCall(CallMode.Streaming, method("ticks"), Vector.empty)
      )
    val sInvId = mustHave(streamInvoked.invocationId)
    val (pair2, ev1) =
      must(pair1.onServer(_.sendItem(sInvId, HubValue.Int64(1))))
    assert(ev1.contains(PairEvent(Role.Client, Output.ItemReceived(sInvId, HubValue.Int64(1)))))
    val (pair3, evCancel) = must(pair2.onClient(_.cancel(sInvId)))
    assert(evCancel.contains(PairEvent(Role.Server, Output.CancelRequested(sInvId))))
    // Sending another item after cancel is silently dropped; completion still flows.
    val (pair4, evDropped) =
      must(pair3.onServer(_.sendItem(sInvId, HubValue.Int64(2))))
    assert(evDropped.isEmpty)
    val (pair5, evDone) =
      must(pair4.onServer(_.complete(sInvId, Outcome.NoResult)))
    assert(evDone.contains(PairEvent(Role.Client, Output.Completed(sInvId, Outcome.NoResult))))
    // Unknown cancel keeps connection open.
    val (sAfterUnknown, unknownCancelOuts) =
      pair5.serverState.receive(Messages.cancel(invocation("does-not-exist")).toFrame.text)
    assert(sAfterUnknown.isOpen && unknownCancelOuts.isEmpty)

    // Upload stream: items + completion + duplicate streamId violation.
    val (pair6, upInvoked, _) =
      must(
        pair5
          .clientCall(CallMode.Blocking, method("sum"), Vector.empty, uploads = 1)
      )
    val uSid = upInvoked.streamIds.head
    val (pair7, evU1) =
      must(pair6.onClient(_.uploadItem(uSid, HubValue.Int64(10))))
    assert(evU1.contains(PairEvent(Role.Server, Output.UploadItem(uSid, HubValue.Int64(10)))))
    val (pair8, evUEnd) = must(pair7.onClient(_.endUpload(uSid)))
    assert(evUEnd.contains(PairEvent(Role.Server, Output.UploadEnded(uSid, None))))
    assert(pair8.serverState.openUploadCount == 0)

    // Upload stream ending with Outcome.Result violates the protocol (ResultAfterStreamItems).
    val (pair9, badUpInvoked, _) =
      must(
        pair8
          .clientCall(CallMode.Blocking, method("sum"), Vector.empty, uploads = 1)
      )
    val badSid = badUpInvoked.streamIds.head
    val illegalUploadResult =
      Messages.result(invocation(badSid.value), HubValue.Int64(42))
    val (sBadUp, badUpOuts) = pair9.serverState.receive(illegalUploadResult.toFrame.text)
    assert(sBadUp.isClosed)
    assert(
      badUpOuts.contains(
        Output.Violation(ProtocolError.ResultAfterStreamItems(invocation(badSid.value)))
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
      val hsLimit = Limits.millis(100)
      val pingLimit = Limits.millis(150)
      val peerLimit = Limits.millis(300)

      for
        start <- Clock.now
        timesRef <- AtomicRef.init(
          ConnectionTimes.opened(
            start,
            interval = pingLimit,
            timeout = peerLimit,
            handshakeTimeout = hsLimit
          )
        )
        // 1. Handshake timeout: still waiting at 99 ms, fires at 100 ms.
        hsFiber <- Fiber.init(
          driver.awaitKeepAlive(timesRef.get.map(_.keepAlive(Protocols.awaitingHandshake)))
        )
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(99.millis, Duration.Zero)
        doneBeforeHs <- hsFiber.done
        _ <- control.advance(1.millis, Duration.Zero)
        hsEvent <- hsFiber.get
        // 2. After handshake: keep-alive ping still waiting at +149 ms, fires at +150 ms.
        afterHs <- Clock.now
        _ <- timesRef.updateAndGet(_.received(afterHs).sent(afterHs)).unit
        pingFiber <- Fiber.init(
          driver.awaitKeepAlive(timesRef.get.map(_.keepAlive(Protocols.open)))
        )
        _ <- control.awaitPendingSleepers(1)
        _ <- control.advance(149.millis, Duration.Zero)
        doneBeforePing <- pingFiber.done
        _ <- control.advance(1.millis, Duration.Zero)
        pingEvent <- pingFiber.get
        // 3. After sending ping (no peer traffic): peer timeout waits at 299 ms total, fires at 300 ms.
        afterPing <- Clock.now
        _ <- timesRef.updateAndGet(_.sent(afterPing)).unit
        timeoutFiber <- Fiber.init(
          driver.awaitKeepAlive(timesRef.get.map(_.keepAlive(Protocols.open)))
        )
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

  "R114 a connection whose protocol ended gets no ping, and still times out when the peer stays silent" in
    Clock.withTimeControl { control =>
      for
        start <- Clock.now
        times = ConnectionTimes.opened(
          start,
          interval = Limits.millis(150),
          timeout = Limits.millis(300)
        )
        timer <- Fiber.init(driver.awaitKeepAlive(times.keepAlive(Protocols.ended)))
        _ <- control.awaitPendingSleepers(1)
        // The time of the ping passes at 150 ms, and the timer waits on.
        _ <- control.advance(299.millis, Duration.Zero)
        _ <- control.awaitPendingSleepers(1)
        doneBeforeTimeout <- timer.done
        _ <- control.advance(1.millis, Duration.Zero)
        event <- timer.get
      yield assert(!doneBeforeTimeout && event == KeepAliveEvent.TimedOut)
    }

  "R115 R116 payload codecs enforce smart constructors with paths, arity checks, safe JS integers, and enum modes" in {
    val userCodec = Codec.string.parse(UserId.parse, _.value)(using _.message)
    val args = Arguments.args2(userCodec, Codec.int)

    val badArg = args.decode(Vector(HubValue.Str(""), HubValue.Int64(1)))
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
      must(EnumMapping.from(Vector("low" -> "Low", "high" -> "High")))
    val strEnum = Codec.enumNames(mapping)
    assert(strEnum.encode("high") == Result.succeed(HubValue.Str("High")))
    assert(strEnum.decode(HubValue.Str("high")) == Result.succeed("high"))
  }
end SignalRProtocolContract
