package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Codec as _, Hub as _, *}
import moonrockz.lander.hubs.*
import moonrockz.lander.hubs.Pipes.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Contracts, Limits, Messages, Names, Protocols}
import moonrockz.lander.signalr.testkit.Names.{connection, group, invocation, method}
import moonrockz.lander.testkit.Waits.eventually
import moonrockz.lander.testkit.must

final class SignalRSteps extends ScalaDsl with EN:
  private var handshakeFrameOk = false
  private var codecOk = false
  private var hubRoutingOk = false
  private var streamAndTimingOk = false

  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  When(
    "a client negotiates version 1, completes the JSON handshake, and sends a batched Ping and a 65-level deep frame"
  ) { () =>
    val negJson =
      """{"negotiateVersion":1,"connectionId":"conn-42","connectionToken":"top-secret-token","useStatefulReconnect":true,"availableTransports":[{"transport":"WebSockets","transferFormats":["Text"]}]}"""
    val neg = must(NegotiateResponse.parse(negJson))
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
      Names.user("ana"),
      must(Timestamp.parse("2026-12-01T10:15:00.1234567Z")),
      Chunk[Byte](1, 2),
      9007199254740991L
    )
    val json = must(payloadCodec.encode(original)).toJsonText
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

    val contract = must(Contracts.serving(Names.hub("chat"), joinRoom, post).client(recv))

    val hub = must(for
      b1 <- Hub.bind(contract).on(joinRoom)((ctx, r) => ctx.groups.add(ctx.connectionId, group(r)))
      b2 <- b1.on(post) { (ctx, args) =>
        ctx.clients.othersInGroup(group(args._1)).send(recv, args._2)
      }
      built <- b2.build
    yield built)

    hubRoutingOk = run {
      for
        rt <- HubRuntime.start(hub)
        alice <- rt.connect(connection("alice"))
        bob <- rt.connect(connection("bob"))
        hsA <- alice.handshake
        hsB <- bob.handshake
        _ <- alice.send(Messages.invoke(invocation("1"), method("joinRoom"), HubValue.Str("room1")))
        _ <- bob.send(Messages.invoke(invocation("1"), method("joinRoom"), HubValue.Str("room1")))
        _ <- alice.message
        _ <- bob.message
        _ <- alice.send(
          Messages.invoke(
            invocation("2"),
            method("post"),
            HubValue.Str("room1"),
            HubValue.Str("hello room")
          )
        )
        aliceDone <- alice.message
        bobBroadcast <- bob.message
        // Invalid argument type on post returns Completion error and keeps Alice connected.
        _ <- alice.send(
          Messages.invoke(invocation("3"), method("post"), HubValue.Int64(99L), HubValue.Str("bad"))
        )
        aliceErr <- alice.message
        conns <- rt.connectionCount
      yield hsA.contains(HandshakeResponse.Accepted.toFrame) &&
        hsB.contains(HandshakeResponse.Accepted.toFrame) &&
        aliceDone == Messages.done(invocation("2")) &&
        bobBroadcast == Messages.post(method("receiveMessage"), HubValue.Str("hello room")) &&
        (aliceErr match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            id == invocation("3") && msg.contains("post") && msg.contains("arguments[0]")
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

    val contract =
      must(Contracts.serving(Names.hub("live"), ticks, gateCall, afterGate).client(notify))

    val runtimeOk = run {
      for
        order <- AtomicRef.init(Vector.empty[String])
        entered <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        hub = must(for
          b1 <- Hub
            .bind(contract)
            .onStream(ticks)((_, n, emit) => Kyo.foreachDiscard((1 to n).toList)(emit))
          b2 <- b1.on(gateCall)((_, _) =>
            order.updateAndGet(_ :+ "1").andThen(entered.completeUnitDiscard).andThen(release.get)
          )
          b3 <- b2.on(afterGate)((_, _) => order.updateAndGet(_ :+ "2").unit)
          built <- b3.build
        yield built)
        opts = HubOptions(outgoingQueueLimit = Limits.count(2))
        rt <- HubRuntime.start(hub, opts)
        healthy <- rt.connected(connection("healthy"))
        slow <- rt.connected(connection("slow"))
        // The hub adds a connection after the answer to its handshake, so wait for that.
        _ <- eventually(rt.connectionCount)(_ == 2)
        // Sequential invocations
        _ <- healthy.send(
          Messages.invoke(invocation("1"), method("gateCall")),
          Messages.invoke(invocation("2"), method("afterGate"))
        )
        _ <- entered.get
        midOrder <- order.get
        _ <- release.completeUnitDiscard
        _ <- healthy.message
        _ <- healthy.message
        finalOrder <- order.get
        // Stream 10 items (> outgoingQueueLimit = 2)
        _ <- healthy.send(
          Messages.openStream(invocation("3"), method("ticks"), HubValue.Int64(10L))
        )
        streamed <- Kyo.foreach((1 to 10).toList)(_ => healthy.message)
        streamDone <- healthy.message
        // Broadcast evicts slow peer without blocking healthy peer (explicit synchronization, no sleeps)
        healthyMsgs <- Kyo.foreach((1 to 6).toList) { n =>
          Abort.run[HubFailure](rt.clients.all.send(notify, n)).andThen(healthy.message)
        }
        slowCause <- slow.awaitClosed
      yield midOrder == Vector("1") &&
        finalOrder == Vector("1", "2") &&
        streamed.length == 10 &&
        streamDone == Messages.done(invocation("3")) &&
        slowCause == DisconnectCause.SlowClient &&
        healthyMsgs.length == 6
    }

    val virtualTimeOk = run {
      Clock.withTimeControl { control =>
        val pingLimit = Limits.millis(100)
        val peerLimit = Limits.millis(200)
        for
          start <- Clock.now
          timesRef <- AtomicRef.init(
            ConnectionTimes.opened(start, interval = pingLimit, timeout = peerLimit)
          )
          open = timesRef.get.map(_.keepAlive(Protocols.open))
          fPing <- Fiber.init(KeepAliveLoop.awaitNext(open))
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(99.millis, Duration.Zero)
          beforePing <- fPing.done
          _ <- control.advance(1.millis, Duration.Zero)
          evPing <- fPing.get
          afterPing <- Clock.now
          _ <- timesRef.updateAndGet(_.sent(afterPing)).unit
          fTimeout <- Fiber.init(KeepAliveLoop.awaitNext(open))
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
