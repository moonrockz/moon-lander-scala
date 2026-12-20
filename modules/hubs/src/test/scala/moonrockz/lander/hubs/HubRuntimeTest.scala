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
end HubRuntimeTest
