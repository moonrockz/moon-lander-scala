package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Codec as _, Hub as _, *}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*

final class SignalRSteps extends ScalaDsl with EN:
  private var handshakeFrameOk = false
  private var codecOk = false
  private var hubRoutingOk = false
  private var streamAndTimingOk = false

  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private def method(s: String): MethodName = MethodName.parse(s).getOrElse(sys.error(s))
  private def cid(s: String): ConnectionId = ConnectionId.parse(s).getOrElse(sys.error(s))
  private def grp(s: String): GroupName = GroupName.parse(s).getOrElse(sys.error(s))
  private def inv(s: String): InvocationId = InvocationId.parse(s).getOrElse(sys.error(s))
  private def hubName(s: String): HubName = HubName.parse(s).getOrElse(sys.error(s))

  private def nextMsg(pipe: FramePipe): HubMessage < Async =
    pipe.receiveFrame.map {
      case None => sys.error("unexpected closed pipe")
      case Some(frame) =>
        val (_, msgs) = FrameBuffer.Empty.push(frame.text)
        HubMessage.parse(msgs.head).getOrElse(sys.error(s"bad msg ${msgs.head}"))
    }

  When(
    "a client negotiates version 1, completes the JSON handshake, and sends a batched Ping and a 65-level deep frame"
  ) { () =>
    val negJson =
      """{"negotiateVersion":1,"connectionId":"conn-42","connectionToken":"top-secret-token","useStatefulReconnect":true,"availableTransports":[{"transport":"WebSockets","transferFormats":["Text"]}]}"""
    val neg = NegotiateResponse.parse(negJson).getOrElse(sys.error("negotiate"))
    val redactedOk = neg.toString.contains("conn-42") && !neg.toString.contains("top-secret-token")

    val (pair0, _) = MemoryPair.connect()
    val twoPings = HubMessage.Ping.toFrame.text + HubMessage.Ping.toFrame.text
    val (s1, pingOuts) = pair0.serverState.receive(twoPings)
    val deepPayload = "[" * 63 + "]" * 63
    val deepFrame = Framing.frame(s"""{"type":1,"target":"m","arguments":[$deepPayload]}""")
    val (s2, deepOuts) = s1.receive(deepFrame)

    handshakeFrameOk = redactedOk &&
      s1.isOpen &&
      pingOuts.isEmpty &&
      s2.isClosed &&
      deepOuts.contains(Output.Violation(ProtocolError.MessageTooDeep(64)))
  }

  Then(
    "the connection token stays redacted, the batched Pings decode in order, and the deep frame closes the connection with a depth error"
  ) { () =>
    assert(handshakeFrameOk)
  }

  When(
    "a chat payload with camelCase fields, Base64 bytes, 100-ns timestamp, and safe integer is round-tripped and an invalid user name is decoded"
  ) { () =>
    final case class ChatPayload(
        userName: UserId,
        sentAt: Timestamp,
        payload: Chunk[Byte],
        seq: Long
    ) derives CanEqual

    val userCodec = Codec.string.parse(UserId.parse, _.value)(using _.message)
    val payloadCodec = Codec.record4(
      ChatPayload.apply,
      Codec.field("user_name", userCodec, _.userName),
      Codec.field("sent_at", Codec.timestamp, _.sentAt),
      Codec.field("payload", Codec.bytes, _.payload),
      Codec.field("seq", Codec.int64, _.seq)
    )

    val original = ChatPayload(
      UserId.parse("ana").getOrElse(sys.error("uid")),
      Timestamp.parse("2026-12-01T10:15:00.1234567Z").getOrElse(sys.error("ts")),
      Chunk[Byte](1, 2),
      9007199254740991L
    )
    val json = payloadCodec.encode(original).getOrElse(sys.error("enc")).toJsonText
    val reparsed = HubValue.parseJson(json).flatMap(payloadCodec.decode(_))

    val argCodec = Arguments.args1(userCodec)
    val badArg = argCodec.decode(Vector(HubValue.Str("")))
    val badPathOk = badArg match
      case Result.Failure(CodecError.Rejected(path, _, _)) =>
        path == ValuePath.named("arguments").index(0)
      case _ => false

    codecOk = json.contains("\"userName\":\"ana\"") &&
      json.contains("\"payload\":\"AQI=\"") &&
      reparsed == Result.succeed(original) &&
      badPathOk
  }

  Then(
    "the valid record round-trips through JSON and the invalid argument fails at arguments[0]"
  ) { () =>
    assert(codecOk)
  }

  When("Alice and Bob join room1 on a typed chat hub and Alice posts a message") { () =>
    val joinRoom = HubMethod.call(method("joinRoom"), Arguments.args1(Codec.string), Codec.unit)
    val post =
      HubMethod.call(method("post"), Arguments.args2(Codec.string, Codec.string), Codec.unit)
    val recv = ClientMethod(method("receiveMessage"), Arguments.args1(Codec.string))

    val contract = (for
      c1 <- HubContract.create(hubName("chat")).server(joinRoom)
      c2 <- c1.server(post)
      c3 <- c2.client(recv)
    yield c3).getOrElse(sys.error("contract"))

    val hub = (for
      b1 <- Hub.bind(contract).on(joinRoom)((ctx, r) => ctx.groups.add(ctx.connectionId, grp(r)))
      b2 <- b1.on(post) { (ctx, args) =>
        ctx.clients.othersInGroup(grp(args._1)).send(recv, args._2)
      }
      built <- b2.build
    yield built).getOrElse(sys.error("hub"))

    hubRoutingOk = run {
      for
        rt <- HubRuntime.start(hub)
        alice <- rt.connect(cid("alice"))
        bob <- rt.connect(cid("bob"))
        _ <- alice.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- bob.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        hsA <- alice.receiveFrame
        hsB <- bob.receiveFrame
        _ <- alice.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("joinRoom"), Vector(HubValue.Str("room1")))
            .toFrame
            .text
        )
        _ <- bob.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("joinRoom"), Vector(HubValue.Str("room1")))
            .toFrame
            .text
        )
        _ <- nextMsg(alice)
        _ <- nextMsg(bob)
        _ <- alice.sendChunk(
          HubMessage
            .Invocation(
              Some(inv("2")),
              method("post"),
              Vector(HubValue.Str("room1"), HubValue.Str("hello room"))
            )
            .toFrame
            .text
        )
        aliceDone <- nextMsg(alice)
        bobBroadcast <- nextMsg(bob)
        // Invalid argument type on post returns Completion error and keeps Alice connected.
        _ <- alice.sendChunk(
          HubMessage
            .Invocation(
              Some(inv("3")),
              method("post"),
              Vector(HubValue.Int64(99L), HubValue.Str("bad"))
            )
            .toFrame
            .text
        )
        aliceErr <- nextMsg(alice)
        conns <- rt.connectionCount
      yield hsA.contains(HandshakeResponse.Accepted.toFrame) &&
        hsB.contains(HandshakeResponse.Accepted.toFrame) &&
        aliceDone == HubMessage.Completion(inv("2"), Outcome.NoResult) &&
        bobBroadcast == HubMessage.Invocation(
          None,
          method("receiveMessage"),
          Vector(HubValue.Str("hello room"))
        ) &&
        (aliceErr match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            id == inv("3") && msg.contains("post") && msg.contains("arguments[0]")
          case _ => false) &&
        conns == 2
    }
  }

  Then(
    "Bob receives the typed broadcast while Alice does not, and invalid arguments keep the connection open"
  ) { () =>
    assert(hubRoutingOk)
  }

  When(
    "a hub streams items, runs gated invocations in order, evicts a stalled peer, and advances virtual time across keep-alive and timeout deadlines"
  ) { () =>
    val ticks = HubMethod.stream(method("ticks"), Arguments.args1(Codec.int), Codec.int)
    val gateCall = HubMethod.call(method("gateCall"), Arguments.args0, Codec.unit)
    val afterGate = HubMethod.call(method("afterGate"), Arguments.args0, Codec.unit)
    val notify = ClientMethod(method("notify"), Arguments.args1(Codec.int))

    val contract = (for
      c1 <- HubContract.create(hubName("live")).server(ticks)
      c2 <- c1.server(gateCall)
      c3 <- c2.server(afterGate)
      c4 <- c3.client(notify)
    yield c4).getOrElse(sys.error("contract"))

    val runtimeOk = run {
      for
        order <- AtomicRef.init(Vector.empty[String])
        entered <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        hub = (for
          b1 <- Hub
            .bind(contract)
            .onStream(ticks)((_, n, emit) => Kyo.foreachDiscard((1 to n).toList)(emit))
          b2 <- b1.on(gateCall)((_, _) =>
            order.updateAndGet(_ :+ "1").andThen(entered.completeUnitDiscard).andThen(release.get)
          )
          b3 <- b2.on(afterGate)((_, _) => order.updateAndGet(_ :+ "2").unit)
          built <- b3.build
        yield built).getOrElse(sys.error("hub"))
        opts = HubOptions(outgoingQueueLimit = CountLimit.of(2).getOrElse(sys.error("limit")))
        rt <- HubRuntime.start(hub, opts)
        healthy <- rt.connect(cid("healthy"))
        slow <- rt.connect(cid("slow"))
        _ <- healthy.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- slow.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- healthy.receiveFrame
        _ <- slow.receiveFrame
        // Sequential invocations
        _ <- healthy.sendChunk(
          HubMessage.Invocation(Some(inv("1")), method("gateCall"), Vector.empty).toFrame.text +
            HubMessage.Invocation(Some(inv("2")), method("afterGate"), Vector.empty).toFrame.text
        )
        _ <- entered.get
        midOrder <- order.get
        _ <- release.completeUnitDiscard
        _ <- nextMsg(healthy)
        _ <- nextMsg(healthy)
        finalOrder <- order.get
        // Stream 10 items (> outgoingQueueLimit = 2)
        _ <- healthy.sendChunk(
          HubMessage
            .StreamInvocation(inv("3"), method("ticks"), Vector(HubValue.Int64(10L)))
            .toFrame
            .text
        )
        streamed <- Kyo.foreach((1 to 10).toList)(_ => nextMsg(healthy))
        streamDone <- nextMsg(healthy)
        // Broadcast evicts slow peer without blocking healthy peer (explicit synchronization, no sleeps)
        healthyMsgs <- Kyo.foreach((1 to 6).toList) { n =>
          Abort.run[HubFailure](rt.clients.all.send(notify, n)).andThen(nextMsg(healthy))
        }
        slowCause <- slow.awaitClosed
      yield midOrder == Vector("1") &&
        finalOrder == Vector("1", "2") &&
        streamed.length == 10 &&
        streamDone == HubMessage.Completion(inv("3"), Outcome.NoResult) &&
        slowCause == DisconnectCause.SlowClient &&
        healthyMsgs.length == 6
    }

    val virtualTimeOk = run {
      Clock.withTimeControl { control =>
        val pingLimit = TimeLimit.ofMillis(100).getOrElse(sys.error("p"))
        val peerLimit = TimeLimit.ofMillis(200).getOrElse(sys.error("t"))
        for
          start <- Clock.now
          stRef <- AtomicRef.init(
            KeepAlive
              .create(start.toJava.toEpochMilli, interval = pingLimit, timeout = peerLimit)
              .handshakeCompleted(start.toJava.toEpochMilli)
          )
          fPing <- Fiber.init(KeepAliveLoop.awaitNext(stRef.get))
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(99.millis, Duration.Zero)
          beforePing <- fPing.done
          _ <- control.advance(1.millis, Duration.Zero)
          evPing <- fPing.get
          afterPing <- Clock.now
          _ <- stRef.updateAndGet(_.sent(afterPing.toJava.toEpochMilli)).unit
          fTimeout <- Fiber.init(KeepAliveLoop.awaitNext(stRef.get))
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(99.millis, Duration.Zero)
          beforeTimeout <- fTimeout.done
          _ <- control.advance(1.millis, Duration.Zero)
          evTimeout <- fTimeout.get
        yield !beforePing && evPing == KeepAliveEvent.SendPing &&
          !beforeTimeout && evTimeout == KeepAliveEvent.TimedOut
        end for
      }
    }

    streamAndTimingOk = runtimeOk && virtualTimeOk
  }

  Then(
    "streaming succeeds, invocations finish in order, the slow peer closes without delaying healthy peers, and virtual-time deadlines fire exactly at boundary"
  ) { () =>
    assert(streamAndTimingOk)
  }
end SignalRSteps
