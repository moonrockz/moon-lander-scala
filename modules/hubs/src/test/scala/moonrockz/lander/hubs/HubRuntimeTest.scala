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
        val (_, msgs) = FrameBuffer.Empty.push(frame.text)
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
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- pipe.receiveFrame
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("sum"), Vector.empty, Vector(sid("up1")))
            .toFrame
            .text +
            HubMessage.StreamItem(inv("up1"), HubValue.Int64(10L)).toFrame.text +
            HubMessage.StreamItem(inv("up1"), HubValue.Int64(32L)).toFrame.text +
            HubMessage.Completion(inv("up1"), Outcome.NoResult).toFrame.text
        )
        m1 <- nextMsg(pipe)
        // Early return without reading upload stream must clean up without crashing or hanging.
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("2")), method("ignoreUpload"), Vector.empty, Vector(sid("up2")))
            .toFrame
            .text
        )
        m2 <- nextMsg(pipe)
      yield
        assert(m1 == HubMessage.Completion(inv("1"), Outcome.Result(HubValue.Int64(42L))))
        assert(m2 == HubMessage.Completion(inv("2"), Outcome.Result(HubValue.Str("ignored"))))
    }
  }

  "R135 the error of an upload stream reaches the handler with each secret of the connection replaced" in {
    val read = HubMethod.call(method("read"), Arguments.args0, Codec.string)
    val contract =
      HubContract.create(hubName("masked")).server(read).getOrElse(sys.error("contract"))
    val hub = Hub
      .bind(contract)
      .on(read) { (ctx, _) =>
        Abort.run[HubFailure](ctx.readUpload(ctx.uploads.head, Codec.int)).map(_.toString)
      }
      .getOrElse(sys.error("bind"))
      .build
      .getOrElse(sys.error("hub"))

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(cid("u1"), secrets = Vector("s3cr3t-token"))
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- pipe.receiveFrame
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("read"), Vector.empty, Vector(sid("up1")))
            .toFrame
            .text +
            HubMessage.Completion(inv("up1"), Outcome.Error("bad s3cr3t-token")).toFrame.text
        )
        answer <- nextMsg(pipe)
      yield answer match
        case HubMessage.Completion(_, Outcome.Result(HubValue.Str(text)), _) =>
          assert(text.contains("bad [REDACTED]"))
          assert(!text.contains("s3cr3t-token"))
        case other => fail(s"The handler gave no text: $other")
    }
  }

  "R135 a client result that does not decode reaches the hub with each secret of the answering connection replaced" in {
    // Three ways a codec can fail: an error with the text of the value, an error whose cause holds
    // the text, and a throw.
    val userId = Codec.string.parse(UserId.parse, (id: UserId) => id.value)
    val thrower = Codec.make[String](
      (text, _) => Result.succeed(HubValue.Str(text)),
      (value, _) => throw new IllegalArgumentException(s"cannot read $value")
    )
    val clock = ClientCall(method("clock"), Arguments.args0, Codec.timestamp)
    val owner = ClientCall(method("owner"), Arguments.args0, userId)
    val broken = ClientCall(method("broken"), Arguments.args0, thrower)
    val askTime = HubMethod.call(method("askTime"), Arguments.args0, Codec.string)
    val contract = (for
      c1 <- HubContract.create(hubName("clocks")).server(askTime)
      c2 <- c1.clientCall(clock)
      c3 <- c2.clientCall(owner)
      c4 <- c3.clientCall(broken)
    yield c4).getOrElse(sys.error("contract"))
    val hub = Hub
      .bind(contract)
      .on(askTime) { (ctx, _) =>
        Abort.run[ClientCallError](ctx.clients.caller.invoke(clock, ())).map {
          case Result.Success(time) => s"time: $time"
          case Result.Failure(error) => s"failed: $error"
          case Result.Panic(error) => s"panic: $error"
        }
      }
      .getOrElse(sys.error("bind"))
      .build
      .getOrElse(sys.error("hub"))

    def opened(rt: HubRuntime, id: String, secrets: Vector[String]): FramePipe < Async =
      for
        pipe <- rt.connect(cid(id), secrets = secrets)
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- pipe.receiveFrame
      yield pipe

    /** Answer the next client call that `pipe` gets with `result`. */
    def answer(pipe: FramePipe, result: HubValue): Unit < Async =
      nextMsg(pipe).map {
        case HubMessage.Invocation(Some(call), _, _, _, _) =>
          pipe.sendChunk(HubMessage.Completion(call, Outcome.Result(result)).toFrame.text)
        case other => fail(s"The hub did not ask the client: $other")
      }

    /** Ask for the time through the handler of `pipe` and answer its client call with `result`. */
    def answered(pipe: FramePipe, id: String, result: HubValue): String < Async =
      for
        _ <- pipe.sendChunk(
          HubMessage.Invocation(Some(inv(id)), method("askTime"), Vector.empty).toFrame.text
        )
        _ <- answer(pipe, result)
        reply <- nextMsg(pipe)
      yield reply match
        case HubMessage.Completion(_, Outcome.Result(HubValue.Str(text)), _) => text
        case other => fail(s"The handler gave no text: $other")

    /** Call `call` on the connection of `pipe` from outside a handler, so the caller has no secret
      * of its own, and answer it with `result`.
      */
    def outside[R](
        rt: HubRuntime,
        pipe: FramePipe,
        call: ClientCall[Unit, R],
        result: HubValue
    ): String < (Scope & Async) =
      for
        asking <- Fiber.init(
          Abort.run[ClientCallError](rt.clients.client(pipe.connectionId).invoke(call, ()))
        )
        _ <- answer(pipe, result)
        outcome <- asking.get
      yield outcome.toString

    val token = "s3cr3t-token"
    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        secret <- opened(rt, "t1", Vector(token))
        plain <- opened(rt, "t2", Vector.empty)
        hidden <- answered(secret, "1", HubValue.Str(s"at $token"))
        shown <- answered(plain, "1", HubValue.Str("at noon"))
        text <- outside(rt, secret, clock, HubValue.Str(s"at $token"))
        cause <- outside(rt, secret, owner, HubValue.Str(s"$token " * 40))
        thrown <- outside(rt, secret, broken, HubValue.Str(s"at $token"))
      yield
        assert(hidden.contains("at [REDACTED]"))
        assert(!hidden.contains(token))
        // A connection with no secret keeps the text of the value.
        assert(shown.contains("at noon"))
        assert(text.contains("DecodeFailed") && text.contains("at [REDACTED]"))
        assert(cause.contains("DecodeFailed") && cause.contains("[REDACTED]"))
        assert(thrown.contains("ClientFailed") && thrown.contains("at [REDACTED]"))
        assert(Vector(text, cause, thrown).forall(!_.contains(token)))
    }
  }

  "R135 an upload item that does not decode reaches the handler with each secret of the connection replaced" in {
    val read = HubMethod.call(method("read"), Arguments.args0, Codec.string)
    val thrower = Codec.make[String](
      (text, _) => Result.succeed(HubValue.Str(text)),
      (value, _) => throw new IllegalArgumentException(s"cannot read $value")
    )
    def reader(name: String, item: Codec[?]): Hub =
      val contract =
        HubContract.create(hubName(name)).server(read).getOrElse(sys.error("contract"))
      Hub
        .bind(contract)
        .on(read) { (ctx, _) =>
          Abort.run[HubFailure](ctx.readUpload(ctx.uploads.head, item)).map(_.toString)
        }
        .getOrElse(sys.error("bind"))
        .build
        .getOrElse(sys.error("hub"))

    /** Upload one item to the handler of `hub` and give the text that the handler read. */
    def uploaded(hub: Hub, id: String, item: HubValue): String < (Scope & Async) =
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(cid(id), secrets = Vector("s3cr3t-token"))
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- pipe.receiveFrame
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("read"), Vector.empty, Vector(sid("up1")))
            .toFrame
            .text +
            HubMessage.StreamItem(inv("up1"), item).toFrame.text
        )
        answer <- nextMsg(pipe)
      yield answer match
        case HubMessage.Completion(_, Outcome.Result(HubValue.Str(text)), _) => text
        case other => fail(s"The handler gave no text: $other")

    Scope.run {
      for
        text <- uploaded(reader("stamps", Codec.timestamp), "u2", HubValue.Str("at s3cr3t-token"))
        thrown <- uploaded(reader("throws", thrower), "u3", HubValue.Str("at s3cr3t-token"))
      yield
        assert(text.contains("at [REDACTED]"))
        assert(thrown.contains("at [REDACTED]"))
        assert(!text.contains("s3cr3t-token") && !thrown.contains("s3cr3t-token"))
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
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- pipe.receiveFrame
        _ <- pipe.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("askClient"), Vector(HubValue.Str("proceed?")))
            .toFrame
            .text
        )
        serverCall <- nextMsg(pipe)
        callId = serverCall match
          case HubMessage.Invocation(Some(id), target, args, _, _) =>
            assert(target == method("confirm") && args == Vector(HubValue.Str("proceed?")))
            id
          case other => fail(s"expected server Invocation, got $other")
        _ <- pipe.sendChunk(
          HubMessage.Completion(callId, Outcome.Result(HubValue.Bool(true))).toFrame.text
        )
        reply <- nextMsg(pipe)
        // Drop a second peer mid-SingleClient.invoke -> handler receives ClientCallError.Disconnected.
        dropObserved <- Fiber.Promise.init[String, Any]
        pipe2 <- rt.connect(cid("rpc2"))
        _ <- pipe2.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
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
        _ <- p1.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- p1.receiveFrame
        pDup <- rt.connect(cid("dup"))
        dupCause <- pDup.awaitClosed
        countAfterDup <- rt.connectionCount

        // 2. Null-message RuntimeException in ClientMethod codec produces non-null Completion error.
        _ <- p1.sendChunk(
          HubMessage.Invocation(Some(inv("p")), method("badSend"), Vector.empty).toFrame.text
        )
        panicReply <- nextMsg(p1)

        // 3. maxUploadStreams = 2 enforced against ProtocolState.openUploadCount even across
        // already-returned ignoreUp calls that never received upload Completion.
        _ <- p1.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("ignoreUp"), Vector.empty, Vector(sid("u1")))
            .toFrame
            .text
        )
        _ <- nextMsg(p1)
        _ <- p1.sendChunk(
          HubMessage
            .Invocation(Some(inv("2")), method("ignoreUp"), Vector.empty, Vector(sid("u2")))
            .toFrame
            .text
        )
        _ <- nextMsg(p1)
        _ <- p1.sendChunk(
          HubMessage
            .Invocation(Some(inv("3")), method("ignoreUp"), Vector.empty, Vector(sid("u3")))
            .toFrame
            .text
        )
        overStreamsCause <- p1.awaitClosed

        // 4. maxUploadItems = 2 closes session on 3rd unread upload item.
        p2 <- rt.connect(cid("items"))
        _ <- p2.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- p2.receiveFrame
        _ <- p2.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("holdUp"), Vector.empty, Vector(sid("b1")))
            .toFrame
            .text +
            HubMessage.StreamItem(inv("b1"), HubValue.Int64(1L)).toFrame.text +
            HubMessage.StreamItem(inv("b1"), HubValue.Int64(2L)).toFrame.text +
            HubMessage.StreamItem(inv("b1"), HubValue.Int64(3L)).toFrame.text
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
          _ <- silentPeer.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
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
        _ <- p1.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- p1.receiveFrame
        _ <- p1.sendChunk(
          HubMessage.Invocation(Some(inv("j")), method("join"), Vector.empty).toFrame.text
        )
        _ <- nextMsg(p1)
        _ <- p1.sendChunk(HubMessage.Close(None, allowReconnect = false).toFrame.text)
        cause1 <- p1.awaitClosed
        eof1 <- p1.receiveFrame
        connsAfter <- rt.connectionCount
        groupsAfter <- rt.groupCount
        sawDuring <- sawMemberDuringDisc.get
        // Same ConnectionId must be reusable once teardown completes.
        p2 <- rt.connect(cid("reuse-id"))
        _ <- p2.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        hs2 <- p2.receiveFrame
        // The hub registers a connection after it queued the handshake response. An answered
        // invocation proves the registration is done.
        _ <- p2.sendChunk(
          HubMessage.Invocation(Some(inv("j2")), method("join"), Vector.empty).toFrame.text
        )
        _ <- nextMsg(p2)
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
        _ <- slow.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- slow.receiveFrame
        healthy <- rt.connect(cid("z-healthy"))
        _ <- healthy.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- healthy.receiveFrame
        // Healthy peer sends m1 and m2 and drains its own replies; slow never reads (fills limit=2).
        _ <- healthy.sendChunk(
          HubMessage
            .Invocation(Some(inv("1")), method("broadcast"), Vector(HubValue.Str("m1")))
            .toFrame
            .text
        )
        m1Msgs <- Kyo.fill(2)(nextMsg(healthy))
        _ <- healthy.sendChunk(
          HubMessage
            .Invocation(Some(inv("2")), method("broadcast"), Vector(HubValue.Str("m2")))
            .toFrame
            .text
        )
        m2Msgs <- Kyo.fill(2)(nextMsg(healthy))
        // Broadcast #3 overflows slow's queue and triggers slow's suspended onDisconnected.
        _ <- healthy.sendChunk(
          HubMessage
            .Invocation(Some(inv("3")), method("broadcast"), Vector(HubValue.Str("m3")))
            .toFrame
            .text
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

  "R112 R119 a handshake refusal reaches a client that reads while the session closes" in {
    val rounds = 3000
    val noopMethod = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
    val contract = HubContract.create(hubName("race")).server(noopMethod).getOrElse(sys.error("c"))
    val hub = Hub
      .bind(contract)
      .on(noopMethod)((_, _) => ())
      .getOrElse(sys.error("b"))
      .build
      .getOrElse(sys.error("h"))
    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        // The read and the close of the session run at the same time. In each round the refusal
        // must come before the end of the pipe, in whatever order the two fibers run.
        lost <- Kyo.foreach(1 to rounds) { round =>
          for
            pipe <- rt.connect(cid(s"r$round"))
            _ <- pipe.sendChunk(HandshakeRequest("messagepack", 1).toFrame.text)
            frame <- pipe.receiveFrame
            _ <- pipe.awaitClosed
          yield if frame.exists(_.text.contains("messagepack")) then 0 else 1
        }
      yield assert(lost.sum == 0)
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
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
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
          _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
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

  private val hold = HubMethod.call(method("hold"), Arguments.args0, Codec.string)
  private val noop = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
  private val log = HubMethod.call(method("log"), Arguments.args0, Codec.unit)
  private val count = HubMethod.stream(method("count"), Arguments.args0, Codec.int)
  private val fiveSeconds: TimeLimit = TimeLimit.ofSeconds(5).getOrElse(sys.error("5s"))

  /** A hub whose `hold` waits for `gate`, whose `noop` and `log` count their runs, and whose
    * `count` stream gives 1, waits for `gate`, and then gives 2 and 3.
    */
  private def drainHub(gate: Fiber.Promise[Unit, Any], runs: AtomicInt): Hub =
    val contract = (for
      c1 <- HubContract.create(hubName("drain")).server(hold)
      c2 <- c1.server(noop)
      c3 <- c2.server(log)
      c4 <- c3.server(count)
    yield c4).getOrElse(sys.error("contract"))
    (for
      b1 <- Hub.bind(contract).on(hold)((_, _) => gate.get.andThen("held"))
      b2 <- b1.on(noop)((_, _) => runs.incrementAndGet.unit)
      b3 <- b2.on(log)((_, _) => runs.incrementAndGet.unit)
      b4 <- b3.onStream(count) { (_, _, emit) =>
        emit(1).andThen(gate.get).andThen(emit(2)).andThen(emit(3))
      }
      built <- b4.build
    yield built).getOrElse(sys.error("hub"))
  end drainHub

  /** Wait until the runtime accepted `count` invocations. Each turn joins an empty fiber, which
    * lets the session fibers run on every target and needs no clock.
    */
  private def awaitOpen(rt: HubRuntime, count: Int): Unit < Async =
    rt.openInvocations.map { open =>
      if open >= count then () else Fiber.initUnscoped(()).map(_.get).andThen(awaitOpen(rt, count))
    }

  private def connected(rt: HubRuntime, id: String): FramePipe < Async =
    for
      pipe <- rt.connect(cid(id))
      _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
      _ <- pipe.receiveFrame
    yield pipe

  "R125 a drain waits for an invocation that completes one millisecond before the limit" in {
    val sleepy = HubMethod.call(method("sleepy"), Arguments.args0, Codec.string)
    val contract = HubContract.create(hubName("drain")).server(sleepy).getOrElse(sys.error("c"))
    val hub = Hub
      .bind(contract)
      .on(sleepy)((_, _) => Async.sleep(4999.millis).andThen("done"))
      .getOrElse(sys.error("b"))
      .build
      .getOrElse(sys.error("h"))
    Clock.withTimeControl { control =>
      Scope.run {
        for
          rt <- HubRuntime.start(hub)
          pipe <- connected(rt, "d1")
          _ <- pipe.sendChunk(
            HubMessage.Invocation(Some(inv("1")), method("sleepy"), Vector.empty).toFrame.text
          )
          // The keep-alive timer and the handler sleep.
          _ <- control.awaitPendingSleepers(2)
          drain <- Fiber.init(rt.drain(fiveSeconds))
          _ <- control.awaitPendingSleepers(3)
          _ <- control.advance(4998.millis, Duration.Zero)
          early <- drain.poll
          _ <- control.advance(1.millis, Duration.Zero)
          completion <- nextMsg(pipe)
          close <- nextMsg(pipe)
          report <- drain.get
          cause <- pipe.awaitClosed
          end <- pipe.receiveFrame
        yield
          assert(early.isEmpty)
          assert(
            completion == HubMessage.Completion(inv("1"), Outcome.Result(HubValue.Str("done")))
          )
          assert(close == HubMessage.Close(None, allowReconnect = true))
          assert(report == DrainReport(connections = 1, cancelled = 0))
          assert(cause == DisconnectCause.ServerStopped && end.isEmpty)
      }
    }
  }

  "R125 a drain cancels an invocation that still runs at the limit and counts it" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          gate <- Fiber.Promise.init[Unit, Any]
          runs <- AtomicInt.init(0)
          rt <- HubRuntime.start(drainHub(gate, runs))
          pipe <- connected(rt, "d2")
          idle <- connected(rt, "d3")
          _ <- pipe.sendChunk(
            HubMessage.Invocation(Some(inv("1")), method("hold"), Vector.empty).toFrame.text
          )
          // A queued call with no invocation ID is open too.
          _ <- pipe.sendChunk(HubMessage.Invocation(None, method("log"), Vector.empty).toFrame.text)
          _ <- awaitOpen(rt, 2)
          _ <- control.awaitPendingSleepers(2)
          drain <- Fiber.init(rt.drain(fiveSeconds))
          _ <- control.awaitPendingSleepers(3)
          _ <- control.advance(4999.millis, Duration.Zero)
          before <- drain.poll
          _ <- control.advance(1.millis, Duration.Zero)
          report <- drain.get
          close <- nextMsg(pipe)
          idleClose <- nextMsg(idle)
          cause <- pipe.awaitClosed
          logRuns <- runs.get
        yield
          assert(before.isEmpty)
          assert(report == DrainReport(connections = 2, cancelled = 2))
          assert(close == HubMessage.Close(None, allowReconnect = true))
          assert(idleClose == HubMessage.Close(None, allowReconnect = true))
          assert(cause == DisconnectCause.ServerStopped && logRuns == 0)
      }
    }

  "R125 a drain sends stream items, then the Completion, then the Close" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        runs <- AtomicInt.init(0)
        rt <- HubRuntime.start(drainHub(gate, runs))
        pipe <- connected(rt, "d4")
        _ <- pipe.sendChunk(
          HubMessage.StreamInvocation(inv("s"), method("count"), Vector.empty).toFrame.text
        )
        first <- nextMsg(pipe)
        drain <- Fiber.init(rt.drain(fiveSeconds))
        _ <- gate.completeUnitDiscard
        second <- nextMsg(pipe)
        third <- nextMsg(pipe)
        completion <- nextMsg(pipe)
        close <- nextMsg(pipe)
        report <- drain.get
        end <- pipe.receiveFrame
      yield
        assert(first == HubMessage.StreamItem(inv("s"), HubValue.Int64(1L)))
        assert(second == HubMessage.StreamItem(inv("s"), HubValue.Int64(2L)))
        assert(third == HubMessage.StreamItem(inv("s"), HubValue.Int64(3L)))
        assert(completion == HubMessage.Completion(inv("s"), Outcome.NoResult))
        assert(close == HubMessage.Close(None, allowReconnect = true))
        assert(report == DrainReport(connections = 1, cancelled = 0) && end.isEmpty)
    }

  "R119 two streams of one connection that both wait for a slow client both run to their end" in {
    val items = 40
    val contract = HubContract.create(hubName("streams")).server(count).getOrElse(sys.error("c"))
    val hub = (for
      bound <- Hub.bind(contract).onStream(count) { (_, _, emit) =>
        Kyo.foreachDiscard(1 to items)(emit(_))
      }
      built <- bound.build
    yield built).getOrElse(sys.error("hub"))
    def pause: Unit < Async = Fiber.initUnscoped(()).map(_.get)
    Scope.run {
      for
        rt <- HubRuntime.start(
          hub,
          HubOptions(parallelCalls = CountLimit.of(2).getOrElse(sys.error("p")))
        )
        pipe <- connected(rt, "two")
        _ <- pipe.sendChunk(
          HubMessage.StreamInvocation(inv("a"), method("count"), Vector.empty).toFrame.text +
            HubMessage.StreamInvocation(inv("b"), method("count"), Vector.empty).toFrame.text
        )
        // The client reads nothing yet, so both streams fill the queue and wait for space.
        _ <- awaitOpen(rt, 2)
        _ <- Kyo.foreachDiscard(1 to 500)(_ => pause)
        reader <- Fiber.init(Kyo.foreach(1 to (2 * items + 2))(_ => nextMsg(pipe)))
        done <- Loop(20000) { tries =>
          reader.done.map { finished =>
            if finished || tries <= 0 then Loop.done(finished)
            else pause.andThen(Loop.continue(tries - 1))
          }
        }
        read <- (if done then reader.get.map(_.toVector)
                 else Vector.empty[HubMessage]): Vector[HubMessage] < Async
      yield
        // A stream that the other one took the wake-up from would stay behind for ever.
        assert(done)
        assert(
          read.collect { case HubMessage.Completion(id, Outcome.NoResult, _) => id }.toSet ==
            Set(inv("a"), inv("b"))
        )
        assert(read.count(_.isInstanceOf[HubMessage.StreamItem]) == 2 * items)
    }
  }

  "R125 a draining runtime refuses new invocations and new pipes and still runs queued calls" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          gate <- Fiber.Promise.init[Unit, Any]
          runs <- AtomicInt.init(0)
          rt <- HubRuntime.start(drainHub(gate, runs))
          pipe <- connected(rt, "d5")
          _ <- pipe.sendChunk(
            HubMessage.Invocation(Some(inv("1")), method("hold"), Vector.empty).toFrame.text
          )
          // Accepted before the drain and queued behind `hold`: it must still run.
          _ <- pipe.sendChunk(HubMessage.Invocation(None, method("log"), Vector.empty).toFrame.text)
          _ <- awaitOpen(rt, 2)
          _ <- control.awaitPendingSleepers(1)
          drain <- Fiber.init(rt.drain(fiveSeconds))
          _ <- control.awaitPendingSleepers(2)
          _ <- pipe.sendChunk(
            HubMessage.Invocation(Some(inv("2")), method("noop"), Vector.empty).toFrame.text
          )
          refused <- nextMsg(pipe)
          _ <- pipe.sendChunk(
            HubMessage.StreamInvocation(inv("3"), method("count"), Vector.empty).toFrame.text
          )
          refusedStream <- nextMsg(pipe)
          runsWhileDraining <- runs.get
          late <- rt.connect(cid("late"))
          lateCause <- late.awaitClosed
          lateFrame <- late.receiveFrame
          waiting <- drain.poll
          _ <- gate.completeUnitDiscard
          held <- nextMsg(pipe)
          close <- nextMsg(pipe)
          report <- drain.get
          runsAfter <- runs.get
          after <- rt.connect(cid("after"))
          afterCause <- after.awaitClosed
          again <- rt.drain(fiveSeconds)
        yield
          assert(
            refused == HubMessage.Completion(inv("2"), Outcome.Error(HubRuntime.StoppingError))
          )
          assert(
            refusedStream == HubMessage.Completion(
              inv("3"),
              Outcome.Error(HubRuntime.StoppingError)
            )
          )
          assert(HubRuntime.StoppingError.contains("stopping"))
          assert(runsWhileDraining == 0 && waiting.isEmpty)
          assert(lateCause == DisconnectCause.ServerStopped && lateFrame.isEmpty)
          assert(held == HubMessage.Completion(inv("1"), Outcome.Result(HubValue.Str("held"))))
          assert(close == HubMessage.Close(None, allowReconnect = true))
          assert(report == DrainReport(connections = 1, cancelled = 0))
          assert(runsAfter == 1)
          assert(afterCause == DisconnectCause.ServerStopped)
          assert(again == DrainReport(connections = 0, cancelled = 0))
      }
    }

  /** A hub whose `hold` handler waits for `gate`, counts its start, and counts an interrupt that
    * comes before the gate opens.
    */
  private def interruptHub(
      gate: Fiber.Promise[Unit, Any],
      started: AtomicInt,
      interrupts: AtomicInt
  ): Hub =
    val contract = (for
      c1 <- HubContract.create(hubName("interrupt")).server(hold)
      c2 <- c1.server(noop)
    yield c2).getOrElse(sys.error("contract"))
    (for
      b1 <- Hub.bind(contract).on(hold) { (_, _) =>
        started.incrementAndGet.andThen {
          Sync.ensure(gate.done.map(open => if open then () else interrupts.incrementAndGet.unit)) {
            gate.get.andThen("held")
          }
        }
      }
      b2 <- b1.on(noop)((_, _) => ())
      built <- b2.build
    yield built).getOrElse(sys.error("hub"))
  end interruptHub

  /** Read `count` until it is above `floor`, without a clock. */
  private def awaitAbove(count: Int < Sync, floor: Int, tries: Int = 100000): Boolean < Async =
    count.map { now =>
      if now > floor then true
      else if tries <= 0 then false
      else Fiber.initUnscoped(()).map(_.get).andThen(awaitAbove(count, floor, tries - 1))
    }

  /** Read `counter` until it holds `count`, without a clock. */
  private def awaitCount(counter: AtomicInt, count: Int, tries: Int = 100000): Int < Async =
    counter.get.map { now =>
      if now >= count || tries <= 0 then now
      else Fiber.initUnscoped(()).map(_.get).andThen(awaitCount(counter, count, tries - 1))
    }

  "R113 a CancelInvocation interrupts the handler that runs, and the connection keeps working" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        started <- AtomicInt.init(0)
        interrupts <- AtomicInt.init(0)
        rt <- HubRuntime.start(interruptHub(gate, started, interrupts))
        pipe <- connected(rt, "i1")
        _ <- pipe.sendChunk(
          HubMessage.Invocation(Some(inv("1")), method("hold"), Vector.empty).toFrame.text
        )
        running <- awaitCount(started, 1)
        _ <- pipe.sendChunk(HubMessage.CancelInvocation(inv("1")).toFrame.text)
        seen <- awaitCount(interrupts, 1)
        cancelled <- nextMsg(pipe)
        _ <- pipe.sendChunk(
          HubMessage.Invocation(Some(inv("2")), method("noop"), Vector.empty).toFrame.text
        )
        next <- nextMsg(pipe)
      yield
        assert(running == 1)
        assert(seen == 1)
        // The cancelled invocation still gets its final Completion.
        assert(cancelled == HubMessage.Completion(inv("1"), Outcome.Error("Invocation canceled.")))
        assert(next == HubMessage.Completion(inv("2"), Outcome.NoResult))
    }

  "R119 a disconnect interrupts the handler that runs" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        started <- AtomicInt.init(0)
        interrupts <- AtomicInt.init(0)
        rt <- HubRuntime.start(interruptHub(gate, started, interrupts))
        pipe <- connected(rt, "i2")
        _ <- pipe.sendChunk(
          HubMessage.Invocation(Some(inv("1")), method("hold"), Vector.empty).toFrame.text
        )
        running <- awaitCount(started, 1)
        _ <- pipe.closeTransport
        seen <- awaitCount(interrupts, 1)
        cause <- pipe.awaitClosed
      yield
        assert(running == 1)
        assert(seen == 1)
        assert(
          cause.isInstanceOf[DisconnectCause.TransportError] || cause
            .isInstanceOf[DisconnectCause.ClientClosed]
        )
    }

  "R119 an interrupted wait for the end of a session leaves the disconnect cause for the next one" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        started <- AtomicInt.init(0)
        interrupts <- AtomicInt.init(0)
        rt <- HubRuntime.start(interruptHub(gate, started, interrupts))
        pipe <- connected(rt, "i3")
        before <- pipe.closeWaits
        waiter <- Fiber.init(pipe.awaitClosed)
        // The waiter started its wait for the end of the session when the interrupt comes.
        waiting <- awaitAbove(pipe.closeWaits, before)
        _ <- waiter.interruptAwait
        _ <- pipe.closeTransport
        cause <- Abort.run[Throwable](pipe.awaitClosed)
      yield
        assert(waiting)
        assert(cause.isSuccess)
    }
end HubRuntimeTest
