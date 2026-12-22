package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.*

/** Targeted unit tests for `HubRuntime` upload streams, server-to-client calls, detailedErrors, and
  * virtual-time session timeouts (`R114`, `R117–R119`).
  */
class HubRuntimeTest extends Test[Async]:

  private def hubName(s: String): HubName = HubName.parse(s).getOrElse(sys.error(s))
  private def method(s: String): MethodName = MethodName.parse(s).getOrElse(sys.error(s))
  private def cid(s: String): ConnectionId = ConnectionId.parse(s).getOrElse(sys.error(s))
  private def inv(s: String): InvocationId = InvocationId.parse(s).getOrElse(sys.error(s))
  private def sid(s: String): StreamId = StreamId.parse(s).getOrElse(sys.error(s))

  private def nextMsg(pipe: FramePipe)(using AssertScope): HubMessage < Async =
    pipe.receiveFrame.map {
      case None => fail("unexpected closed pipe")
      case Some(frame) =>
        val (_, msgs) = FrameBuffer.Empty.push(frame)
        HubMessage.parse(msgs.head).getOrElse(sys.error(s"bad msg ${msgs.head}"))
    }

  "R113 R119 upload streams deliver items in order and unread uploads clean up on early return" in {
    val sum = HubMethod.call(method("sum"), Arguments.args0, Codec.int)
    val ignoreUpload = HubMethod.call(method("ignoreUpload"), Arguments.args0, Codec.string)
    val contract = (for
      c1 <- HubContract.create(hubName("uploads")).server(sum)
      c2 <- c1.server(ignoreUpload)
    yield c2).getOrElse(sys.error("contract"))

    val hub = (for
      b1 <- Hub.bind(contract).on(sum) { (ctx, _) =>
        val stream = ctx.uploads.head
        def loop(acc: Int): Int < (Async & Abort[HubFailure]) =
          ctx.readUpload(stream, Codec.int).map {
            case Some(n) => loop(acc + n)
            case None => acc
          }
        loop(0)
      }
      b2 <- b1.on(ignoreUpload)((_, _) => "ignored")
      built <- b2.build
    yield built).getOrElse(sys.error("hub"))

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(cid("u1"))
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- pipe.receiveFrame
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("sum"), Vector.empty, Vector(sid("up1")))
            .toFrame +
            HubMessage.StreamItem(inv("up1"), HubValue.Int64(10L)).toFrame +
            HubMessage.StreamItem(inv("up1"), HubValue.Int64(32L)).toFrame +
            HubMessage.Completion(inv("up1"), Outcome.NoResult).toFrame
        )
        m1 <- nextMsg(pipe)
        // Early return without reading upload stream must clean up without crashing or hanging.
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("2")), method("ignoreUpload"), Vector.empty, Vector(sid("up2")))
            .toFrame
        )
        m2 <- nextMsg(pipe)
      yield
        assert(m1 == HubMessage.Completion(inv("1"), Outcome.Result(HubValue.Int64(42L))))
        assert(m2 == HubMessage.Completion(inv("2"), Outcome.Result(HubValue.Str("ignored"))))
    }
  }

  "R118 SingleClient.invoke over FramePipe returns typed result and reports Disconnected on drop" in {
    val confirm = ClientCall(method("confirm"), Arguments.args1(Codec.string), Codec.bool)
    val askClient = HubMethod.call(method("askClient"), Arguments.args1(Codec.string), Codec.string)
    val contract = (for
      c1 <- HubContract.create(hubName("rpc")).server(askClient)
      c2 <- c1.clientCall(confirm)
    yield c2).getOrElse(sys.error("contract"))

    val hub = Hub
      .bind(contract)
      .on(askClient) { (ctx, prompt) =>
        Abort.run[ClientCallError](ctx.clients.caller.invoke(confirm, prompt)).map {
          case Result.Success(true) => "confirmed"
          case Result.Success(false) => "declined"
          case Result.Failure(ClientCallError.Disconnected(_)) => "disconnected"
          case Result.Failure(ClientCallError.ClientFailed(m)) => s"failed:$m"
          case _ => "other"
        }
      }
      .getOrElse(sys.error("bind"))
      .build
      .getOrElse(sys.error("hub"))

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(cid("rpc1"))
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- pipe.receiveFrame
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("askClient"), Vector(HubValue.Str("proceed?")))
            .toFrame
        )
        serverCall <- nextMsg(pipe)
        callId = serverCall match
          case HubMessage.Invocation(Some(id), target, args, _, _) =>
            assert(target == method("confirm") && args == Vector(HubValue.Str("proceed?")))
            id
          case other => fail(s"expected server Invocation, got $other")
        _ <- pipe.sendChunk(
          HubMessage.Completion(callId, Outcome.Result(HubValue.Bool(true))).toFrame
        )
        reply <- nextMsg(pipe)
        // Drop a second peer mid-SingleClient.invoke -> handler receives ClientCallError.Disconnected.
        dropObserved <- Fiber.Promise.init[String, Any]
        pipe2 <- rt.connect(cid("rpc2"))
        _ <- pipe2.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- pipe2.receiveFrame
        dropResFiber <- Fiber.init(
          Abort
            .run[ClientCallError](rt.clients.client(cid("rpc2")).invoke(confirm, "drop?"))
            .map {
              case Result.Failure(ClientCallError.Disconnected(id)) if id == cid("rpc2") =>
                dropObserved.completeDiscard(Result.succeed("disconnected"))
              case other =>
                dropObserved.completeDiscard(Result.succeed(s"unexpected:$other"))
            }
        )
        _ <- nextMsg(pipe2) // server confirm invocation arrives
        _ <- pipe2.closeTransport
        _ <- pipe2.awaitClosed
        _ <- dropResFiber.get
        dropOutcome <- dropObserved.get
      yield
        assert(reply == HubMessage.Completion(inv("1"), Outcome.Result(HubValue.Str("confirmed"))))
        assert(dropOutcome == "disconnected")
    }
  }

  "R119 upload stream and item limits, duplicate ConnectionId rejection, parallel disconnect, and null-message panic safety" in {
    val ignoreUp = HubMethod.call(method("ignoreUp"), Arguments.args0, Codec.string)
    val holdUp = HubMethod.call(method("holdUp"), Arguments.args0, Codec.unit)
    val badSend = HubMethod.call(method("badSend"), Arguments.args0, Codec.unit)
    val panicCodec: Codec[String] =
      Codec.make((_, _) => Result.panic(new RuntimeException()), (_, _) => Result.succeed(""))
    val panicClientMethod = ClientMethod(method("panicClient"), Arguments.args1(panicCodec))

    val contract = (for
      c1 <- HubContract.create(hubName("bounds")).server(ignoreUp)
      c2 <- c1.server(holdUp)
      c3 <- c2.server(badSend)
      c4 <- c3.client(panicClientMethod)
    yield c4).getOrElse(sys.error("c"))

    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        hub = (for
          b1 <- Hub.bind(contract).on(ignoreUp)((_, _) => "ok")
          b2 <- b1.on(holdUp)((_, _) => gate.get)
          b3 <- b2.on(badSend)((ctx, _) => ctx.clients.caller.send(panicClientMethod, "boom"))
          built <- b3.build
        yield built).getOrElse(sys.error("h"))
        opts = HubOptions(
          maxUploadStreams = CountLimit.of(2).getOrElse(sys.error("s")),
          maxUploadItems = CountLimit.of(2).getOrElse(sys.error("i")),
          parallelCalls = CountLimit.of(2).getOrElse(sys.error("p")),
          detailedErrors = true
        )
        rt <- HubRuntime.start(hub, opts)

        // 1. Duplicate ConnectionId closes duplicate pipe without disturbing the live connection.
        p1 <- rt.connect(cid("dup"))
        _ <- p1.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- p1.receiveFrame
        pDup <- rt.connect(cid("dup"))
        dupCause <- pDup.awaitClosed
        countAfterDup <- rt.connectionCount

        // 2. Null-message RuntimeException in ClientMethod codec produces non-null Completion error.
        _ <- p1.sendChunk(
          HubMessage.Invocation(Some(inv("p")), method("badSend"), Vector.empty).toFrame
        )
        panicReply <- nextMsg(p1)

        // 3. maxUploadStreams = 2 enforced against ProtocolState.openUploadCount even across
        // already-returned ignoreUp calls that never received upload Completion.
        _ <- p1.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("ignoreUp"), Vector.empty, Vector(sid("u1")))
            .toFrame
        )
        _ <- nextMsg(p1)
        _ <- p1.sendChunk(
          HubMessage
            .Invocation(Some(inv("2")), method("ignoreUp"), Vector.empty, Vector(sid("u2")))
            .toFrame
        )
        _ <- nextMsg(p1)
        _ <- p1.sendChunk(
          HubMessage
            .Invocation(Some(inv("3")), method("ignoreUp"), Vector.empty, Vector(sid("u3")))
            .toFrame
        )
        overStreamsCause <- p1.awaitClosed

        // 4. maxUploadItems = 2 closes session on 3rd unread upload item.
        p2 <- rt.connect(cid("items"))
        _ <- p2.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- p2.receiveFrame
        _ <- p2.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("holdUp"), Vector.empty, Vector(sid("b1")))
            .toFrame +
            HubMessage.StreamItem(inv("b1"), HubValue.Int64(1L)).toFrame +
            HubMessage.StreamItem(inv("b1"), HubValue.Int64(2L)).toFrame +
            HubMessage.StreamItem(inv("b1"), HubValue.Int64(3L)).toFrame
        )
        overItemsCause <- p2.awaitClosed
        _ <- gate.completeUnitDiscard
      yield
        assert(dupCause.isInstanceOf[DisconnectCause.ProtocolViolation] && countAfterDup == 1)
        assert(panicReply == HubMessage.Completion(inv("p"), Outcome.Error("encode panic")))
        assert(overStreamsCause.isInstanceOf[DisconnectCause.ProtocolViolation])
        assert(overItemsCause.isInstanceOf[DisconnectCause.ProtocolViolation])
    }
  }

  "R114 R119 virtual-time HubRuntime enforces handshake timeout without onDisconnected and peer timeout with onDisconnected" in {
    val pingMethod = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
    val contract = HubContract.create(hubName("timed")).server(pingMethod).getOrElse(sys.error("c"))

    Clock.withTimeControl { control =>
      Scope.run {
        for
          disconnected <- AtomicRef.init(Vector.empty[(ConnectionId, DisconnectCause)])
          hub = Hub
            .bind(contract)
            .on(pingMethod)((_, _) => ())
            .getOrElse(sys.error("b"))
            .onDisconnected((ctx, cause) =>
              disconnected.updateAndGet(_ :+ (ctx.connectionId -> cause)).unit
            )
            .build
            .getOrElse(sys.error("h"))
          opts = HubOptions(
            handshakeTimeout = TimeLimit.ofMillis(100).getOrElse(sys.error("hs")),
            keepAliveInterval = TimeLimit.ofMillis(150).getOrElse(sys.error("ka")),
            clientTimeout = TimeLimit.ofMillis(300).getOrElse(sys.error("ct"))
          )
          rt <- HubRuntime.start(hub, opts)
          // 1. Silent pre-handshake client times out at 100 ms with zero onDisconnected calls.
          silentHs <- rt.connect(cid("nohs"))
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(100.millis, Duration.Zero)
          hsCause <- silentHs.awaitClosed
          // 2. Handshaked client receives Ping at +150 ms and times out at +300 ms with onDisconnected.
          silentPeer <- rt.connect(cid("silent"))
          _ <- silentPeer.sendChunk(HandshakeRequest.JsonV1.toFrame)
          hsReply <- silentPeer.receiveFrame
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(150.millis, Duration.Zero)
          pingMsg <- nextMsg(silentPeer)
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(150.millis, Duration.Zero)
          peerCause <- silentPeer.awaitClosed
          discLog <- disconnected.get
        yield
          assert(hsCause == DisconnectCause.HandshakeTimedOut)
          assert(hsReply.contains(HandshakeResponse.Accepted.toFrame))
          assert(pingMsg == HubMessage.Ping)
          assert(peerCause == DisconnectCause.TimedOut)
          assert(discLog == Vector(cid("silent") -> DisconnectCause.TimedOut))
      }
    }
  }

  "R119 panicking onDisconnected still completes teardown, removes membership, and frees ConnectionId for reuse" in {
    val joinMethod = HubMethod.call(method("join"), Arguments.args0, Codec.unit)
    val contract = HubContract.create(hubName("panic")).server(joinMethod).getOrElse(sys.error("c"))
    val room = GroupName.parse("room-1").getOrElse(sys.error("g"))

    Scope.run {
      for
        rtRef <- AtomicRef.init(Option.empty[HubRuntime])
        sawMemberDuringDisc <- AtomicBoolean.init(false)
        hub = Hub
          .bind(contract)
          .on(joinMethod)((ctx, _) => ctx.groups.add(ctx.connectionId, room))
          .getOrElse(sys.error("b"))
          .onDisconnected { (_, _) =>
            rtRef.get.map {
              case Some(rt) =>
                for
                  c <- rt.connectionCount
                  g <- rt.groupCount
                  _ <- sawMemberDuringDisc.set(c == 1 && g == 1)
                  _ <- Sync.defer(sys.error("boom in onDisconnected"))
                yield ()
              case None =>
                Sync.defer(sys.error("boom in onDisconnected"))
            }
          }
          .build
          .getOrElse(sys.error("h"))
        rt <- HubRuntime.start(hub)
        _ <- rtRef.set(Some(rt))
        p1 <- rt.connect(cid("reuse-id"))
        _ <- p1.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- p1.receiveFrame
        _ <- p1.sendChunk(
          HubMessage.Invocation(Some(inv("j")), method("join"), Vector.empty).toFrame
        )
        _ <- nextMsg(p1)
        _ <- p1.sendChunk(HubMessage.Close(None, allowReconnect = false).toFrame)
        cause1 <- p1.awaitClosed
        eof1 <- p1.receiveFrame
        connsAfter <- rt.connectionCount
        groupsAfter <- rt.groupCount
        sawDuring <- sawMemberDuringDisc.get
        // Same ConnectionId must be reusable once teardown completes.
        p2 <- rt.connect(cid("reuse-id"))
        _ <- p2.sendChunk(HandshakeRequest.JsonV1.toFrame)
        hs2 <- p2.receiveFrame
        connsReconnected <- rt.connectionCount
      yield
        assert(sawDuring)
        assert(cause1 == DisconnectCause.ClientClosed(None))
        assert(eof1.isEmpty)
        assert(connsAfter == 0 && groupsAfter == 0)
        assert(hs2.contains(HandshakeResponse.Accepted.toFrame))
        assert(connsReconnected == 1)
    }
  }

  "R119 slow-client teardown is decoupled from broadcast delivery even while onDisconnected suspends" in {
    val broadcastMethod =
      HubMethod.call(method("broadcast"), Arguments.args1(Codec.string), Codec.unit)
    val notifyClient = ClientMethod(method("notify"), Arguments.args1(Codec.string))
    val contract = HubContract
      .create(hubName("iso"))
      .server(broadcastMethod)
      .getOrElse(sys.error("s"))
      .client(notifyClient)
      .getOrElse(sys.error("c"))

    Scope.run {
      for
        discStarted <- Fiber.Promise.init[Unit, Any]
        releaseDisc <- Fiber.Promise.init[Unit, Any]
        hub = Hub
          .bind(contract)
          .on(broadcastMethod)((ctx, msg) => ctx.clients.all.send(notifyClient, msg))
          .getOrElse(sys.error("b"))
          .onDisconnected { (ctx, _) =>
            if ctx.connectionId == cid("a-slow") then
              discStarted.completeUnitDiscard.andThen(releaseDisc.get)
            else ()
          }
          .build
          .getOrElse(sys.error("h"))
        opts = HubOptions(outgoingQueueLimit = CountLimit.of(2).getOrElse(sys.error("lim")))
        rt <- HubRuntime.start(hub, opts)
        // Connect slow peer first so Target.All visits it before healthy peer.
        slow <- rt.connect(cid("a-slow"))
        _ <- slow.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- slow.receiveFrame
        healthy <- rt.connect(cid("z-healthy"))
        _ <- healthy.sendChunk(HandshakeRequest.JsonV1.toFrame)
        _ <- healthy.receiveFrame
        // Healthy peer sends m1 and m2 and drains its own replies; slow never reads (fills limit=2).
        _ <- healthy.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("broadcast"), Vector(HubValue.Str("m1")))
            .toFrame
        )
        m1Msgs <- Kyo.fill(2)(nextMsg(healthy))
        _ <- healthy.sendChunk(
          HubMessage
            .Invocation(Some(inv("2")), method("broadcast"), Vector(HubValue.Str("m2")))
            .toFrame
        )
        m2Msgs <- Kyo.fill(2)(nextMsg(healthy))
        // Broadcast #3 overflows slow's queue and triggers slow's suspended onDisconnected.
        _ <- healthy.sendChunk(
          HubMessage
            .Invocation(Some(inv("3")), method("broadcast"), Vector(HubValue.Str("m3")))
            .toFrame
        )
        // Healthy must receive m3 + completion immediately WHILE slow's onDisconnected is still blocked!
        m3Msgs <- Kyo.fill(2)(nextMsg(healthy))
        healthyMsgs = m1Msgs ++ m2Msgs ++ m3Msgs
        _ <- discStarted.get
        slowClosedProbe <- Fiber.init(slow.awaitClosed)
        slowClosedWhileBlocked <- slowClosedProbe.poll.map(_.isDefined)
        _ <- releaseDisc.completeUnitDiscard
        slowCause <- slowClosedProbe.get
        slowCloseFrame <- nextMsg(slow)
        slowEof <- slow.receiveFrame
      yield
        val delivered = healthyMsgs.collect {
          case HubMessage.Invocation(None, m, Vector(HubValue.Str(s)), _, _)
              if m == method("notify") =>
            s
        }
        assert(delivered == Vector("m1", "m2", "m3"))
        assert(!slowClosedWhileBlocked)
        assert(slowCause == DisconnectCause.SlowClient)
        assert(slowCloseFrame match
          case HubMessage.Close(Some(_), false, _) => true
          case _ => false)
        assert(slowEof.isEmpty)
    }
  }

  "R112 R119 post-handshake protocol violation flushes error Close frame before EOF" in {
    val noopMethod = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
    val contract = HubContract.create(hubName("viol")).server(noopMethod).getOrElse(sys.error("c"))

    Scope.run {
      for
        hub <- Sync.defer(
          Hub
            .bind(contract)
            .on(noopMethod)((_, _) => ())
            .getOrElse(sys.error("b"))
            .build
            .getOrElse(sys.error("h"))
        )
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(cid("bad-msg"))
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame)
        hs <- pipe.receiveFrame
        // Send invalid SignalR message type 8 after handshake.
        _ <- pipe.sendChunk("{\"type\":8}\u001e")
        closeMsg <- nextMsg(pipe)
        eof <- pipe.receiveFrame
        cause <- pipe.awaitClosed
      yield
        assert(hs.contains(HandshakeResponse.Accepted.toFrame))
        assert(closeMsg match
          case HubMessage.Close(Some(err), false, _) => err.nonEmpty
          case _ => false)
        assert(eof.isEmpty)
        assert(cause.isInstanceOf[DisconnectCause.ProtocolViolation])
    }
  }

  "R114 handshake completion wakes a longer pre-handshake timer to enforce earlier keepAlive and peer timeout" in {
    val noopMethod = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
    val contract = HubContract.create(hubName("wake")).server(noopMethod).getOrElse(sys.error("c"))

    Clock.withTimeControl { control =>
      Scope.run {
        for
          // 1. Direct KeepAliveLoop + KeepAliveSignal wakeup test (60s handshake -> 15s keep-alive).
          t0 <- Clock.now
          hs60 = TimeLimit.ofSeconds(60).getOrElse(sys.error("60s"))
          ka15 = TimeLimit.ofSeconds(15).getOrElse(sys.error("15s"))
          to30 = TimeLimit.ofSeconds(30).getOrElse(sys.error("30s"))
          kaRef <- AtomicRef.init(KeepAlive.create(t0.toJava.toEpochMilli, ka15, to30, hs60))
          sig <- KeepAliveSignal.init
          reads <- AtomicInt.init(0)
          reentered <- Fiber.Promise.init[Unit, Any]
          readWithHook: (KeepAlive < Sync) = reads.incrementAndGet.map { n =>
            ((if n >= 2 then reentered.completeUnitDiscard else ()): Unit < Sync)
              .andThen(kaRef.get)
          }
          loopFiber <- Fiber.init(KeepAliveLoop.awaitNext(readWithHook, sig))
          _ <- control.awaitPendingSleepers(1)
          _ <- kaRef.updateAndGet(_.handshakeCompleted(t0.toJava.toEpochMilli)).unit
          _ <- sig.notifyChanged
          _ <- reentered.get
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(14999.millis, Duration.Zero)
          beforeDirectPing <- loopFiber.poll
          _ <- control.advance(1.millis, Duration.Zero)
          directEv <- loopFiber.get

          // 2. Full HubRuntime with 60s handshakeTimeout, 15s keepAliveInterval, 30s clientTimeout.
          hub = Hub
            .bind(contract)
            .on(noopMethod)((_, _) => ())
            .getOrElse(sys.error("b"))
            .build
            .getOrElse(sys.error("h"))
          opts = HubOptions(
            handshakeTimeout = hs60,
            keepAliveInterval = ka15,
            clientTimeout = to30
          )
          rt <- HubRuntime.start(hub, opts)
          pipe <- rt.connect(cid("fast-hs"))
          // Ensure pre-handshake timer is genuinely parked on the 60s sleep before handshake arrives.
          _ <- control.awaitPendingSleepers(1)
          _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame)
          hsReply <- pipe.receiveFrame
          _ <- control.awaitPendingSleepers(1)
          // At +14,999ms: no ping yet; at +15,000ms (well before 60s): Ping arrives.
          _ <- control.advance(14999.millis, Duration.Zero)
          pingFiber <- Fiber.init(nextMsg(pipe))
          pingBefore <- pingFiber.poll
          _ <- control.advance(1.millis, Duration.Zero)
          pingMsg <- pingFiber.get
          _ <- control.awaitPendingSleepers(1)
          // At +29,999ms: still open; at +30,000ms (well before 60s): TimedOut closes session.
          _ <- control.advance(14999.millis, Duration.Zero)
          closeFiber <- Fiber.init(pipe.awaitClosed)
          closeBefore <- closeFiber.poll
          _ <- control.advance(1.millis, Duration.Zero)
          timeoutCause <- closeFiber.get
        yield
          assert(beforeDirectPing.isEmpty && directEv == KeepAliveEvent.SendPing)
          assert(hsReply.contains(HandshakeResponse.Accepted.toFrame))
          assert(pingBefore.isEmpty && pingMsg == HubMessage.Ping)
          assert(closeBefore.isEmpty && timeoutCause == DisconnectCause.TimedOut)
      }
    }
  }
end HubRuntimeTest
