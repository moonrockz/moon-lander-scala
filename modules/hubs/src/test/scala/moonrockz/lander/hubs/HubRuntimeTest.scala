package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Contracts, Limits, Messages, Names, Protocols}
import moonrockz.lander.signalr.testkit.Names.{connection, invocation, method, stream}
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits.{ends, eventually, settle}
import moonrockz.lander.hubs.Pipes.*

/** Targeted unit tests for `HubRuntime` upload streams, server-to-client calls, detailedErrors, and
  * virtual-time session timeouts (`R114`, `R117–R119`).
  */
class HubRuntimeTest extends Test[Async]:

  "R113 R119 upload streams deliver items in order and unread uploads clean up on early return" in {
    val sum = HubMethod.call(method("sum"), Arguments.args0, Codec.int)
    val ignoreUpload = HubMethod.call(method("ignoreUpload"), Arguments.args0, Codec.string)
    val contract = Contracts.serving(Names.hub("uploads"), sum, ignoreUpload)

    val hub = must(for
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
    yield built)

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection("u1"))
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("1"), method("sum"), stream("up1")),
          Messages.uploadItem(stream("up1"), HubValue.Int64(10)),
          Messages.uploadItem(stream("up1"), HubValue.Int64(32)),
          Messages.uploadDone(stream("up1"))
        )
        m1 <- pipe.message
        // Early return without reading upload stream must clean up without crashing or hanging.
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("2"), method("ignoreUpload"), stream("up2"))
        )
        m2 <- pipe.message
      yield
        assert(m1 == Messages.result(invocation("1"), HubValue.Int64(42)))
        assert(m2 == Messages.result(invocation("2"), HubValue.Str("ignored")))
    }
  }

  "R135 the error of an upload stream reaches the handler with each secret of the connection replaced" in {
    val read = HubMethod.call(method("read"), Arguments.args0, Codec.string)
    val hub = Hubs.single(Names.hub("masked"), read) { (ctx, _) =>
      Abort.run[HubFailure](ctx.readUpload(ctx.uploads.head, Codec.int)).map(_.toString)
    }

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection("u1"), Vector("s3cr3t-token"))
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("1"), method("read"), stream("up1")),
          Messages.uploadFailed(stream("up1"), "bad s3cr3t-token")
        )
        answer <- pipe.message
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
    val contract = must(
      Contracts
        .serving(Names.hub("clocks"), askTime)
        .clientCall(clock)
        .flatMap(_.clientCall(owner))
        .flatMap(_.clientCall(broken))
    )
    val hub = must(
      Hub
        .bind(contract)
        .on(askTime) { (ctx, _) =>
          Abort.run[ClientCallError](ctx.clients.caller.invoke(clock, ())).map {
            case Result.Success(time) => s"time: $time"
            case Result.Failure(error) => s"failed: $error"
            case Result.Panic(error) => s"panic: $error"
          }
        }
        .flatMap(_.build)
    )

    /** Answer the next client call that `pipe` gets with `result`. */
    def answer(pipe: FramePipe, result: HubValue): Unit < Async =
      pipe.message.map {
        case HubMessage.Invocation(Some(call), _, _, _, _) =>
          pipe.send(Messages.result(call, result))
        case other => fail(s"The hub did not ask the client: $other")
      }

    /** Ask for the time through the handler of `pipe` and answer its client call with `result`. */
    def answered(pipe: FramePipe, id: String, result: HubValue): String < Async =
      for
        _ <- pipe.send(Messages.invoke(invocation(id), method("askTime")))
        _ <- answer(pipe, result)
        reply <- pipe.message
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
        secret <- rt.connected(connection("t1"), Vector(token))
        plain <- rt.connected(connection("t2"))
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
      Hubs.single(Names.hub(name), read) { (ctx, _) =>
        Abort.run[HubFailure](ctx.readUpload(ctx.uploads.head, item)).map(_.toString)
      }

    /** Upload one item to the handler of `hub` and give the text that the handler read. */
    def uploaded(hub: Hub, id: String, item: HubValue): String < (Scope & Async) =
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection(id), Vector("s3cr3t-token"))
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("1"), method("read"), stream("up1")),
          Messages.uploadItem(stream("up1"), item)
        )
        answer <- pipe.message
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
    val contract = must(Contracts.serving(Names.hub("rpc"), askClient).clientCall(confirm))

    val hub = must(
      Hub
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
        .flatMap(_.build)
    )

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection("rpc1"))
        _ <- pipe.send(
          Messages.invoke(invocation("1"), method("askClient"), HubValue.Str("proceed?"))
        )
        serverCall <- pipe.message
        callId = serverCall match
          case HubMessage.Invocation(Some(id), target, args, _, _) =>
            assert(target == method("confirm") && args == Vector(HubValue.Str("proceed?")))
            id
          case other => fail(s"expected server Invocation, got $other")
        _ <- pipe.send(Messages.result(callId, HubValue.Bool(true)))
        reply <- pipe.message
        // Drop a second peer mid-SingleClient.invoke -> handler receives ClientCallError.Disconnected.
        dropObserved <- Fiber.Promise.init[String, Any]
        pipe2 <- rt.connected(connection("rpc2"))
        dropResFiber <- Fiber.init(
          Abort
            .run[ClientCallError](rt.clients.client(connection("rpc2")).invoke(confirm, "drop?"))
            .map {
              case Result.Failure(ClientCallError.Disconnected(id)) if id == connection("rpc2") =>
                dropObserved.completeDiscard(Result.succeed("disconnected"))
              case other =>
                dropObserved.completeDiscard(Result.succeed(s"unexpected:$other"))
            }
        )
        _ <- pipe2.message // server confirm invocation arrives
        _ <- pipe2.closeTransport
        _ <- pipe2.awaitClosed
        _ <- dropResFiber.get
        dropOutcome <- dropObserved.get
      yield
        assert(reply == Messages.result(invocation("1"), HubValue.Str("confirmed")))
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

    val contract = must(
      Contracts.serving(Names.hub("bounds"), ignoreUp, holdUp, badSend).client(panicClientMethod)
    )

    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        hub = must(for
          b1 <- Hub.bind(contract).on(ignoreUp)((_, _) => "ok")
          b2 <- b1.on(holdUp)((_, _) => gate.get)
          b3 <- b2.on(badSend)((ctx, _) => ctx.clients.caller.send(panicClientMethod, "boom"))
          built <- b3.build
        yield built)
        opts = HubOptions(
          maxUploadStreams = Limits.count(2),
          maxUploadItems = Limits.count(2),
          parallelCalls = Limits.count(2),
          detailedErrors = true
        )
        rt <- HubRuntime.start(hub, opts)

        // 1. Duplicate ConnectionId closes duplicate pipe without disturbing the live connection.
        p1 <- rt.connected(connection("dup"))
        pDup <- rt.connect(connection("dup"))
        dupCause <- pDup.awaitClosed
        countAfterDup <- rt.connectionCount

        // 2. Null-message RuntimeException in ClientMethod codec produces non-null Completion error.
        _ <- p1.send(Messages.invoke(invocation("p"), method("badSend")))
        panicReply <- p1.message

        // 3. maxUploadStreams = 2 enforced against ProtocolState.openUploadCount even across
        // already-returned ignoreUp calls that never received upload Completion.
        _ <- p1.send(Messages.invokeWithUploads(invocation("1"), method("ignoreUp"), stream("u1")))
        _ <- p1.message
        _ <- p1.send(Messages.invokeWithUploads(invocation("2"), method("ignoreUp"), stream("u2")))
        _ <- p1.message
        _ <- p1.send(Messages.invokeWithUploads(invocation("3"), method("ignoreUp"), stream("u3")))
        overStreamsCause <- p1.awaitClosed

        // 4. maxUploadItems = 2 closes session on 3rd unread upload item.
        p2 <- rt.connected(connection("items"))
        _ <- p2.send(
          Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("b1")),
          Messages.uploadItem(stream("b1"), HubValue.Int64(1)),
          Messages.uploadItem(stream("b1"), HubValue.Int64(2)),
          Messages.uploadItem(stream("b1"), HubValue.Int64(3))
        )
        overItemsCause <- p2.awaitClosed
        _ <- gate.completeUnitDiscard
      yield
        assert(dupCause.isInstanceOf[DisconnectCause.ProtocolViolation] && countAfterDup == 1)
        assert(panicReply == Messages.failed(invocation("p"), "encode panic"))
        assert(overStreamsCause.isInstanceOf[DisconnectCause.ProtocolViolation])
        assert(overItemsCause.isInstanceOf[DisconnectCause.ProtocolViolation])
    }
  }

  "R114 R119 virtual-time HubRuntime enforces handshake timeout without onDisconnected and peer timeout with onDisconnected" in {
    val pingMethod = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
    val contract = Contracts.serving(Names.hub("timed"), pingMethod)

    Clock.withTimeControl { control =>
      Scope.run {
        for
          disconnected <- AtomicRef.init(Vector.empty[(ConnectionId, DisconnectCause)])
          hub = must(
            Hub
              .bind(contract)
              .on(pingMethod)((_, _) => ())
              .map(
                _.onDisconnected((ctx, cause) =>
                  disconnected.updateAndGet(_ :+ (ctx.connectionId -> cause)).unit
                )
              )
              .flatMap(_.build)
          )
          opts = HubOptions(
            handshakeTimeout = Limits.millis(100),
            keepAliveInterval = Limits.millis(150),
            clientTimeout = Limits.millis(300)
          )
          rt <- HubRuntime.start(hub, opts)
          // 1. Silent pre-handshake client times out at 100 ms with zero onDisconnected calls.
          silentHs <- rt.connect(connection("nohs"))
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(100.millis, Duration.Zero)
          hsCause <- silentHs.awaitClosed
          // 2. Handshaked client receives Ping at +150 ms and times out at +300 ms with onDisconnected.
          silentPeer <- rt.connect(connection("silent"))
          hsReply <- silentPeer.handshake
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(150.millis, Duration.Zero)
          pingMsg <- silentPeer.message
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(150.millis, Duration.Zero)
          peerCause <- silentPeer.awaitClosed
          discLog <- disconnected.get
        yield
          assert(hsCause == DisconnectCause.HandshakeTimedOut)
          assert(hsReply.contains(HandshakeResponse.Accepted.toFrame))
          assert(pingMsg == HubMessage.Ping)
          assert(peerCause == DisconnectCause.TimedOut)
          assert(discLog == Vector(connection("silent") -> DisconnectCause.TimedOut))
      }
    }
  }

  "R119 panicking onDisconnected still completes teardown, removes membership, and frees ConnectionId for reuse" in {
    val joinMethod = HubMethod.call(method("join"), Arguments.args0, Codec.unit)
    val contract = Contracts.serving(Names.hub("panic"), joinMethod)
    val room = Names.group("room-1")

    Scope.run {
      for
        rtRef <- AtomicRef.init(Option.empty[HubRuntime])
        sawMemberDuringDisc <- AtomicBoolean.init(false)
        hub = must(
          Hub
            .bind(contract)
            .on(joinMethod)((ctx, _) => ctx.groups.add(ctx.connectionId, room))
            .map(_.onDisconnected { (_, _) =>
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
            })
            .flatMap(_.build)
        )
        rt <- HubRuntime.start(hub)
        _ <- rtRef.set(Some(rt))
        p1 <- rt.connected(connection("reuse-id"))
        _ <- p1.send(Messages.invoke(invocation("j"), method("join")))
        _ <- p1.message
        _ <- p1.send(Messages.close)
        cause1 <- p1.awaitClosed
        eof1 <- p1.receiveFrame
        connsAfter <- rt.connectionCount
        groupsAfter <- rt.groupCount
        sawDuring <- sawMemberDuringDisc.get
        // Same ConnectionId must be reusable once teardown completes.
        p2 <- rt.connect(connection("reuse-id"))
        hs2 <- p2.handshake
        // The hub registers a connection after it queued the handshake response. An answered
        // invocation proves the registration is done.
        _ <- p2.send(Messages.invoke(invocation("j2"), method("join")))
        _ <- p2.message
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
    val contract = must(
      Contracts
        .serving(Names.hub("iso"), broadcastMethod)
        .client(notifyClient)
    )

    Scope.run {
      for
        discStarted <- Fiber.Promise.init[Unit, Any]
        releaseDisc <- Fiber.Promise.init[Unit, Any]
        hub = must(
          Hub
            .bind(contract)
            .on(broadcastMethod)((ctx, msg) => ctx.clients.all.send(notifyClient, msg))
            .map(_.onDisconnected { (ctx, _) =>
              if ctx.connectionId == connection("a-slow") then
                discStarted.completeUnitDiscard.andThen(releaseDisc.get)
              else ()
            })
            .flatMap(_.build)
        )
        opts = HubOptions(outgoingQueueLimit = Limits.count(2))
        rt <- HubRuntime.start(hub, opts)
        // Connect slow peer first so Target.All visits it before healthy peer.
        slow <- rt.connected(connection("a-slow"))
        healthy <- rt.connected(connection("z-healthy"))
        // Healthy peer sends m1 and m2 and drains its own replies; slow never reads (fills limit=2).
        _ <- healthy.send(Messages.invoke(invocation("1"), method("broadcast"), HubValue.Str("m1")))
        m1Msgs <- Kyo.fill(2)(healthy.message)
        _ <- healthy.send(Messages.invoke(invocation("2"), method("broadcast"), HubValue.Str("m2")))
        m2Msgs <- Kyo.fill(2)(healthy.message)
        // Broadcast #3 overflows slow's queue and triggers slow's suspended onDisconnected.
        _ <- healthy.send(Messages.invoke(invocation("3"), method("broadcast"), HubValue.Str("m3")))
        // Healthy must receive m3 + completion immediately WHILE slow's onDisconnected is still blocked!
        m3Msgs <- Kyo.fill(2)(healthy.message)
        healthyMsgs = m1Msgs ++ m2Msgs ++ m3Msgs
        _ <- discStarted.get
        slowClosedProbe <- Fiber.init(slow.awaitClosed)
        slowClosedWhileBlocked <- slowClosedProbe.poll.map(_.isDefined)
        _ <- releaseDisc.completeUnitDiscard
        slowCause <- slowClosedProbe.get
        slowCloseFrame <- slow.message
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
    val hub = Hubs.single(Names.hub("race"), noopMethod)((_, _) => ())
    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        // The read and the close of the session run at the same time. In each round the refusal
        // must come before the end of the pipe, in whatever order the two fibers run.
        lost <- Kyo.foreach(1 to rounds) { round =>
          for
            pipe <- rt.connect(connection(s"r$round"))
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
    val hub = Hubs.single(Names.hub("viol"), noopMethod)((_, _) => ())

    Scope.run {
      for
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(connection("bad-msg"))
        hs <- pipe.handshake
        // Send invalid SignalR message type 8 after handshake.
        _ <- pipe.sendChunk("{\"type\":8}\u001e")
        closeMsg <- pipe.message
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
    val hub = Hubs.single(Names.hub("wake"), noopMethod)((_, _) => ())

    Clock.withTimeControl { control =>
      Scope.run {
        for
          // 1. Direct KeepAliveLoop + KeepAliveSignal wakeup test (60s handshake -> 15s keep-alive).
          t0 <- Clock.now
          hs60 = Limits.seconds(60)
          ka15 = Limits.seconds(15)
          to30 = Limits.seconds(30)
          times = ConnectionTimes.opened(t0, ka15, to30, hs60)
          kaRef <- AtomicRef.init(times.keepAlive(Protocols.awaitingHandshake))
          sig <- KeepAliveSignal.init
          reads <- AtomicInt.init(0)
          reentered <- Fiber.Promise.init[Unit, Any]
          readWithHook: (KeepAlive < Sync) = reads.incrementAndGet.map { n =>
            ((if n >= 2 then reentered.completeUnitDiscard else ()): Unit < Sync)
              .andThen(kaRef.get)
          }
          loopFiber <- Fiber.init(KeepAliveLoop.awaitNext(readWithHook, sig))
          _ <- control.awaitPendingSleepers(1)
          _ <- kaRef.set(times.keepAlive(Protocols.open))
          _ <- sig.notifyChanged
          _ <- reentered.get
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(14999.millis, Duration.Zero)
          beforeDirectPing <- loopFiber.poll
          _ <- control.advance(1.millis, Duration.Zero)
          directEv <- loopFiber.get

          // 2. Full HubRuntime with 60s handshakeTimeout, 15s keepAliveInterval, 30s clientTimeout.
          opts = HubOptions(
            handshakeTimeout = hs60,
            keepAliveInterval = ka15,
            clientTimeout = to30
          )
          rt <- HubRuntime.start(hub, opts)
          pipe <- rt.connect(connection("fast-hs"))
          // Ensure pre-handshake timer is genuinely parked on the 60s sleep before handshake arrives.
          _ <- control.awaitPendingSleepers(1)
          hsReply <- pipe.handshake
          _ <- control.awaitPendingSleepers(1)
          // At +14,999ms: no ping yet; at +15,000ms (well before 60s): Ping arrives.
          _ <- control.advance(14999.millis, Duration.Zero)
          pingFiber <- Fiber.init(pipe.message)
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
  private val fiveSeconds = Limits.seconds(5)

  /** A hub whose `hold` waits for `gate`, whose `noop` and `log` count their runs, and whose
    * `count` stream gives 1, waits for `gate`, and then gives 2 and 3.
    */
  private def drainHub(gate: Fiber.Promise[Unit, Any], runs: AtomicInt): Hub =
    val contract = Contracts.serving(Names.hub("drain"), hold, noop, log, count)
    must(for
      b1 <- Hub.bind(contract).on(hold)((_, _) => gate.get.andThen("held"))
      b2 <- b1.on(noop)((_, _) => runs.incrementAndGet.unit)
      b3 <- b2.on(log)((_, _) => runs.incrementAndGet.unit)
      b4 <- b3.onStream(count) { (_, _, emit) =>
        emit(1).andThen(gate.get).andThen(emit(2)).andThen(emit(3))
      }
      built <- b4.build
    yield built)

  /** Wait until the runtime accepted `count` invocations. */
  private def awaitOpen(rt: HubRuntime, count: Int): Unit < Async =
    eventually(rt.openInvocations, tries = Int.MaxValue)(_ >= count).unit

  "R125 a drain waits for an invocation that completes one millisecond before the limit" in {
    val sleepy = HubMethod.call(method("sleepy"), Arguments.args0, Codec.string)
    val hub =
      Hubs.single(Names.hub("drain"), sleepy)((_, _) => Async.sleep(4999.millis).andThen("done"))
    Clock.withTimeControl { control =>
      Scope.run {
        for
          rt <- HubRuntime.start(hub)
          pipe <- rt.connected(connection("d1"))
          _ <- pipe.send(Messages.invoke(invocation("1"), method("sleepy")))
          // The keep-alive timer and the handler sleep.
          _ <- control.awaitPendingSleepers(2)
          drain <- Fiber.init(rt.drain(fiveSeconds))
          _ <- control.awaitPendingSleepers(3)
          _ <- control.advance(4998.millis, Duration.Zero)
          early <- drain.poll
          _ <- control.advance(1.millis, Duration.Zero)
          completion <- pipe.message
          close <- pipe.message
          report <- drain.get
          cause <- pipe.awaitClosed
          end <- pipe.receiveFrame
        yield
          assert(early.isEmpty)
          assert(
            completion == Messages.result(invocation("1"), HubValue.Str("done"))
          )
          assert(close == Messages.closeForNow)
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
          pipe <- rt.connected(connection("d2"))
          idle <- rt.connected(connection("d3"))
          _ <- pipe.send(Messages.invoke(invocation("1"), method("hold")))
          // A queued call with no invocation ID is open too.
          _ <- pipe.send(Messages.post(method("log")))
          _ <- awaitOpen(rt, 2)
          _ <- control.awaitPendingSleepers(2)
          drain <- Fiber.init(rt.drain(fiveSeconds))
          _ <- control.awaitPendingSleepers(3)
          _ <- control.advance(4999.millis, Duration.Zero)
          before <- drain.poll
          _ <- control.advance(1.millis, Duration.Zero)
          report <- drain.get
          close <- pipe.message
          idleClose <- idle.message
          cause <- pipe.awaitClosed
          logRuns <- runs.get
        yield
          assert(before.isEmpty)
          assert(report == DrainReport(connections = 2, cancelled = 2))
          assert(close == Messages.closeForNow)
          assert(idleClose == Messages.closeForNow)
          assert(cause == DisconnectCause.ServerStopped && logRuns == 0)
      }
    }

  "R125 a drain sends stream items, then the Completion, then the Close" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        runs <- AtomicInt.init(0)
        rt <- HubRuntime.start(drainHub(gate, runs))
        pipe <- rt.connected(connection("d4"))
        _ <- pipe.send(Messages.openStream(invocation("s"), method("count")))
        first <- pipe.message
        drain <- Fiber.init(rt.drain(fiveSeconds))
        _ <- gate.completeUnitDiscard
        second <- pipe.message
        third <- pipe.message
        completion <- pipe.message
        close <- pipe.message
        report <- drain.get
        end <- pipe.receiveFrame
      yield
        assert(first == Messages.item(invocation("s"), HubValue.Int64(1)))
        assert(second == Messages.item(invocation("s"), HubValue.Int64(2)))
        assert(third == Messages.item(invocation("s"), HubValue.Int64(3)))
        assert(completion == Messages.done(invocation("s")))
        assert(close == Messages.closeForNow)
        assert(report == DrainReport(connections = 1, cancelled = 0) && end.isEmpty)
    }

  "R119 two streams of one connection that both wait for a slow client both run to their end" in {
    val items = 40
    val contract = Contracts.serving(Names.hub("streams"), count)
    val hub = must(for
      bound <- Hub.bind(contract).onStream(count) { (_, _, emit) =>
        Kyo.foreachDiscard(1 to items)(emit(_))
      }
      built <- bound.build
    yield built)
    Scope.run {
      for
        rt <- HubRuntime.start(
          hub,
          HubOptions(parallelCalls = Limits.count(2))
        )
        pipe <- rt.connected(connection("two"))
        _ <- pipe.send(
          Messages.openStream(invocation("a"), method("count")),
          Messages.openStream(invocation("b"), method("count"))
        )
        // The client reads nothing yet, so both streams fill the queue and wait for space.
        _ <- awaitOpen(rt, 2)
        _ <- settle(500)
        reader <- Fiber.init(Kyo.foreach(1 to (2 * items + 2))(_ => pipe.message))
        done <- ends(reader)
        read <- (if done then reader.get.map(_.toVector)
                 else Vector.empty[HubMessage]): Vector[HubMessage] < Async
      yield
        // A stream that the other one took the wake-up from would stay behind for ever.
        assert(done)
        assert(
          read.collect { case HubMessage.Completion(id, Outcome.NoResult, _) => id }.toSet ==
            Set(invocation("a"), invocation("b"))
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
          pipe <- rt.connected(connection("d5"))
          _ <- pipe.send(Messages.invoke(invocation("1"), method("hold")))
          // Accepted before the drain and queued behind `hold`: it must still run.
          _ <- pipe.send(Messages.post(method("log")))
          _ <- awaitOpen(rt, 2)
          _ <- control.awaitPendingSleepers(1)
          drain <- Fiber.init(rt.drain(fiveSeconds))
          _ <- control.awaitPendingSleepers(2)
          _ <- pipe.send(Messages.invoke(invocation("2"), method("noop")))
          refused <- pipe.message
          _ <- pipe.send(Messages.openStream(invocation("3"), method("count")))
          refusedStream <- pipe.message
          runsWhileDraining <- runs.get
          late <- rt.connect(connection("late"))
          lateCause <- late.awaitClosed
          lateFrame <- late.receiveFrame
          waiting <- drain.poll
          _ <- gate.completeUnitDiscard
          held <- pipe.message
          close <- pipe.message
          report <- drain.get
          runsAfter <- runs.get
          after <- rt.connect(connection("after"))
          afterCause <- after.awaitClosed
          again <- rt.drain(fiveSeconds)
        yield
          assert(
            refused == Messages.failed(invocation("2"), HubRuntime.StoppingError)
          )
          assert(
            refusedStream == Messages.failed(invocation("3"), HubRuntime.StoppingError)
          )
          assert(HubRuntime.StoppingError.contains("stopping"))
          assert(runsWhileDraining == 0 && waiting.isEmpty)
          assert(lateCause == DisconnectCause.ServerStopped && lateFrame.isEmpty)
          assert(held == Messages.result(invocation("1"), HubValue.Str("held")))
          assert(close == Messages.closeForNow)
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
    val contract = Contracts.serving(Names.hub("interrupt"), hold, noop)
    must(for
      b1 <- Hub.bind(contract).on(hold) { (_, _) =>
        started.incrementAndGet.andThen {
          Sync.ensure(gate.done.map(open => if open then () else interrupts.incrementAndGet.unit)) {
            gate.get.andThen("held")
          }
        }
      }
      b2 <- b1.on(noop)((_, _) => ())
      built <- b2.build
    yield built)
  end interruptHub

  "R113 a CancelInvocation interrupts the handler that runs, and the connection keeps working" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        started <- AtomicInt.init(0)
        interrupts <- AtomicInt.init(0)
        rt <- HubRuntime.start(interruptHub(gate, started, interrupts))
        pipe <- rt.connected(connection("i1"))
        _ <- pipe.send(Messages.invoke(invocation("1"), method("hold")))
        running <- eventually(started.get)(_ >= 1)
        _ <- pipe.send(Messages.cancel(invocation("1")))
        seen <- eventually(interrupts.get)(_ >= 1)
        cancelled <- pipe.message
        _ <- pipe.send(Messages.invoke(invocation("2"), method("noop")))
        next <- pipe.message
      yield
        assert(running == 1)
        assert(seen == 1)
        // The cancelled invocation still gets its final Completion.
        assert(cancelled == Messages.failed(invocation("1"), "Invocation canceled."))
        assert(next == Messages.done(invocation("2")))
    }

  "R119 a disconnect interrupts the handler that runs" in
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        started <- AtomicInt.init(0)
        interrupts <- AtomicInt.init(0)
        rt <- HubRuntime.start(interruptHub(gate, started, interrupts))
        pipe <- rt.connected(connection("i2"))
        _ <- pipe.send(Messages.invoke(invocation("1"), method("hold")))
        running <- eventually(started.get)(_ >= 1)
        _ <- pipe.closeTransport
        seen <- eventually(interrupts.get)(_ >= 1)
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
        pipe <- rt.connected(connection("i3"))
        before <- pipe.closeWaits
        waiter <- Fiber.init(pipe.awaitClosed)
        // The waiter started its wait for the end of the session when the interrupt comes.
        waiting <- eventually(pipe.closeWaits)(_ > before).map(_ > before)
        _ <- waiter.interruptAwait
        _ <- pipe.closeTransport
        cause <- Abort.run[Throwable](pipe.awaitClosed)
      yield
        assert(waiting)
        assert(cause.isSuccess)
    }
end HubRuntimeTest
