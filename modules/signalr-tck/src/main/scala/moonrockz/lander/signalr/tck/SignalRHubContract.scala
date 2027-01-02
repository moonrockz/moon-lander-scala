package moonrockz.lander.signalr.tck

import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.hubs.*
import moonrockz.lander.signalr.*
// `kyo-http` brings `kyo.Codec` on the JVM, so the hub codec is imported by name.
import moonrockz.lander.signalr.Codec
import moonrockz.lander.signalr.testkit.{Contracts, FrameBatch, Frames, Limits, Messages, Names}
import moonrockz.lander.signalr.testkit.Names.{connection, group, invocation, method, user}
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits.{eventually, settle}

/** Public black-box driver facade for `SignalRHubContract`. */
trait SignalRHubDriver:
  def startRuntime(
      hub: Hub,
      options: HubOptions = HubOptions.Default
  ): HubRuntime < (Scope & Sync) =
    HubRuntime.start(hub, options)

  def initRecorder(
      invokeResults: Vector[Either[ClientCallError, Outcome]] = Vector.empty,
      uploads: Map[StreamId, (Vector[HubValue], Option[String])] = Map.empty
  ): Recorder < Sync =
    Recorder.init(invokeResults, uploads)

/** Reusable cross-platform black-box Technology Compatibility Kit for typed SignalR hubs,
  * addressing, `Recorder`, lifecycle guards, ordering, streaming backpressure, and slow-client
  * isolation (`R117–R119`, `R533`).
  */
abstract class SignalRHubContract extends Test[Async]:
  def driver: SignalRHubDriver

  extension (pipe: FramePipe)
    /** Send `messages` in one chunk. */
    private def send(messages: HubMessage*): Unit < Async =
      pipe.sendChunk(FrameBatch.of(messages*).text)

  private def handshake(pipe: FramePipe)(using AssertScope): Unit < Async =
    for
      _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
      reply <- pipe.receiveFrame
    yield assert(reply.contains(HandshakeResponse.Accepted.toFrame))

  /** Wait until the hub can address `pipes`, which are all its connections. As in ASP.NET Core, a
    * client can read the answer to its handshake a moment before the hub adds its connection, so
    * the answer alone does not say that a message to all or to a user reaches the client.
    */
  private def addressable(runtime: HubRuntime, pipes: FramePipe*)(using
      AssertScope
  ): Unit < Async =
    eventually(runtime.connectionCount)(_ == pipes.length)
      .map(known => assert(known == pipes.length))

  private def nextMessage(pipe: FramePipe)(using AssertScope): HubMessage < Async =
    pipe.receiveFrame.map {
      case None => fail("unexpected closed pipe")
      case Some(frame) => Frames.message(frame)
    }

  "R117 HubContract uniqueness, case sensitivity, complete binding, invalid args, policy refusal, and error redaction" in {
    val sendLower = HubMethod.call(method("send"), Arguments.args1(Codec.string), Codec.unit)
    val sendUpper = HubMethod.call(method("Send"), Arguments.args1(Codec.string), Codec.unit)
    val boom = HubMethod.call(method("boom"), Arguments.args0, Codec.unit)
    val refused = HubMethod.call(method("refused"), Arguments.args0, Codec.unit)
    val adminOnly = HubMethod.call(method("adminOnly"), Arguments.args0, Codec.string)

    val c0 = Contracts.serving(Names.hub("chat"), sendLower)
    // Duplicate name rejected; distinct case accepted.
    assert(c0.server(sendLower).failure.contains(ContractError.DuplicateHubMethod(method("send"))))
    val contract = must(for
      c1 <- c0.server(sendUpper)
      c2 <- c1.server(boom)
      c3 <- c2.server(refused)
      c4 <- c3.server(adminOnly)
    yield c4)

    // Incomplete binding fails with MissingHandlers naming every missing method.
    val incomplete = must(Hub.bind(contract).on(sendLower)((_, _) => ())).build
    incomplete match
      case Result.Failure(BindError.MissingHandlers(missing)) =>
        assert(
          missing == Vector(method("Send"), method("boom"), method("refused"), method("adminOnly"))
        )
      case other => fail(s"expected MissingHandlers, got $other")

    // Complete binding runs through HubRuntime.
    val hub = must(for
      b1 <- Hub.bind(contract).on(sendLower)((_, _) => ())
      b2 <- b1.on(sendUpper)((_, _) => ())
      b3 <- b2.on(boom)((_, _) => Abort.fail(HubFailure.Unexpected("secret-db-password")))
      b4 <- b3.on(refused)((_, _) => Abort.fail(HubFailure.HubError("room is full")))
      b5 <- b4.on(adminOnly, policy = _.userId.isDefined)((_, _) => "ok")
      built <- b5.build
    yield built)

    Scope.run {
      for
        rt <- driver.startRuntime(hub, HubOptions(detailedErrors = false))
        pipe <- rt.connect(connection("c1"), Identity.Anonymous)
        _ <- handshake(pipe)
        // Wrong argument type keeps connection open and names method + argument 0.
        _ <- pipe.send(Messages.invoke(invocation("1"), method("send"), HubValue.Int64(42)))
        m1 <- nextMessage(pipe)
        // Unknown method keeps connection open.
        _ <- pipe.send(Messages.invoke(invocation("2"), method("doesNotExist")))
        m2 <- nextMessage(pipe)
        // Policy refusal returns unauthorized error and keeps connection open.
        _ <- pipe.send(Messages.invoke(invocation("3"), method("adminOnly")))
        m3 <- nextMessage(pipe)
        // Explicit HubError text passes through even with detailedErrors = false.
        _ <- pipe.send(Messages.invoke(invocation("4"), method("refused")))
        m4 <- nextMessage(pipe)
        // Unexpected failure is redacted when detailedErrors = false.
        _ <- pipe.send(Messages.invoke(invocation("5"), method("boom")))
        m5 <- nextMessage(pipe)
        count <- rt.connectionCount
      yield
        m1 match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            assert(id == invocation("1") && msg.contains("send") && msg.contains("arguments[0]"))
          case other => fail(s"unexpected $other")
        m2 match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            assert(id == invocation("2") && msg.contains("doesNotExist"))
          case other => fail(s"unexpected $other")
        m3 match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            assert(id == invocation("3") && msg.contains("not authorized"))
          case other => fail(s"unexpected $other")
        m4 match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            assert(id == invocation("4") && msg == "room is full")
          case other => fail(s"unexpected $other")
        m5 match
          case HubMessage.Completion(id, Outcome.Error(msg), _) =>
            assert(
              id == invocation("5") && !msg.contains("secret-db-password") && msg.contains("boom")
            )
          case other => fail(s"unexpected $other")
        assert(count == 1)
    }
  }

  "R118 Target addressing, group cleanup, SingleClient.invoke, and Recorder work end to end" in {
    val recv = ClientMethod(method("recv"), Arguments.args1(Codec.string))
    val confirm = ClientCall(method("confirm"), Arguments.args1(Codec.string), Codec.bool)
    val joinAndPost =
      HubMethod.call(method("post"), Arguments.args2(Codec.string, Codec.string), Codec.string)
    val joinOnly = HubMethod.call(method("join"), Arguments.args1(Codec.string), Codec.unit)

    val contract = must(
      Contracts
        .serving(Names.hub("chat"), joinAndPost, joinOnly)
        .client(recv)
        .flatMap(_.clientCall(confirm))
    )

    val hub = must(for
      b1 <- Hub.bind(contract).on(joinAndPost) { (ctx, args) =>
        val (roomRaw, text) = args
        val room = group(roomRaw)
        for
          _ <- ctx.groups.add(ctx.connectionId, room)
          _ <- ctx.clients.othersInGroup(room).send(recv, text)
          outcome <- Abort.run[ClientCallError](ctx.clients.caller.invoke(confirm, text)).map {
            case Result.Success(true) => "ok"
            case Result.Success(false) => "no"
            case Result.Failure(ClientCallError.ClientFailed(m)) => s"client-err:$m"
            case Result.Failure(ClientCallError.Disconnected(_)) => "disconnected"
            case _ => "other"
          }
        yield outcome
      }
      b2 <- b1.on(joinOnly)((ctx, roomRaw) => ctx.groups.add(ctx.connectionId, group(roomRaw)))
      built <- b2.build
    yield built)

    // Chain Recorder, live HubRuntime (multi-connection user addressing, ClientFailed,
    // Disconnected on drop, post-disconnect group exclusion), and pure Membership checks
    // inside one returned Kyo effect so every assertion executes.
    Scope.run {
      for
        rec <- driver.initRecorder(invokeResults =
          Vector(Right(Outcome.Result(HubValue.Bool(true))))
        )
        ctx = rec.context(connection("alice"), Identity.user(user("ana")))
        call = Call(
          Some(invocation("1")),
          CallKind.Single,
          method("post"),
          Vector(HubValue.Str("room1"), HubValue.Str("hi")),
          Vector.empty,
          Headers.Empty
        )
        recRes <- Abort.run[HubFailure](hub.invoke(ctx, call))
        recSent <- rec.sent
        recChanges <- rec.groupChanges

        rt <- driver.startRuntime(hub)
        ana1 <- rt.connect(connection("ana1"), Identity.user(user("ana")))
        ana2 <- rt.connect(connection("ana2"), Identity.user(user("ana")))
        bob <- rt.connect(connection("bob"), Identity.user(user("bob")))
        _ <- handshake(ana1)
        _ <- handshake(ana2)
        _ <- handshake(bob)
        _ <- addressable(rt, ana1, ana2, bob)
        _ <- Abort.run[HubFailure](rt.clients.user(user("ana")).send(recv, "for-ana")).unit
        ana1Msg <- nextMessage(ana1)
        ana2Msg <- nextMessage(ana2)

        // Bob joins room1 then disconnects; later sends to room1 exclude Bob.
        _ <- bob.send(Messages.invoke(invocation("1"), method("join"), HubValue.Str("room1")))
        _ <- nextMessage(bob)
        _ <- bob.send(HubMessage.Close())
        _ <- bob.awaitClosed

        // Ana1 calls post -> receives ClientCall `confirm`, replies with Error -> ClientFailed.
        _ <- ana1.send(
          Messages.invoke(
            invocation("2"),
            method("post"),
            HubValue.Str("room1"),
            HubValue.Str("hello")
          )
        )
        confirmReq <- nextMessage(ana1)
        confirmId = confirmReq match
          case HubMessage.Invocation(Some(id), target, _, _, _) =>
            assert(target == method("confirm"))
            id
          case other => fail(s"expected confirm call, got $other")
        _ <- ana1.send(Messages.failed(confirmId, "user cancelled"))
        postRes <- nextMessage(ana1)

        // Ana2 invokes post and drops transport before replying -> SingleClient.invoke gets Disconnected.
        _ <- ana2.send(
          Messages.invoke(
            invocation("3"),
            method("post"),
            HubValue.Str("room1"),
            HubValue.Str("drop")
          )
        )
        _ <- nextMessage(ana2)
        _ <- ana2.closeTransport
        ana2Cause <- ana2.awaitClosed
        ana1RoomMsg <- nextMessage(ana1)
      yield
        assert(recRes == Result.succeed(Some(HubValue.Str("ok"))))
        assert(recChanges == Vector(GroupChange.Added(connection("alice"), group("room1"))))
        assert(
          recSent.head == Sent(
            Target.OthersInGroup(group("room1"), connection("alice")),
            method("recv"),
            Vector(HubValue.Str("hi"))
          )
        )
        assert(
          ana1Msg == Messages.post(method("recv"), HubValue.Str("for-ana"))
        )
        assert(
          ana2Msg == Messages.post(method("recv"), HubValue.Str("for-ana"))
        )
        assert(
          postRes == Messages.result(invocation("2"), HubValue.Str("client-err:user cancelled"))
        )
        assert(ana2Cause == DisconnectCause.ClientClosed(None))
        assert(
          ana1RoomMsg == Messages.post(method("recv"), HubValue.Str("drop"))
        )

        val m = Membership.Empty
          .connect(connection("a"), Some(user("ana")))
          .connect(connection("b"), Some(user("ana")))
          .connect(connection("c"), Some(user("bob")))
          .join(connection("a"), group("r1"))
          .join(connection("b"), group("r1"))
          .join(connection("c"), group("r2"))
        assert(
          m.resolve(Target.All).toSet == Set(connection("a"), connection("b"), connection("c"))
        )
        assert(m.resolve(Target.Caller(connection("a"))) == Vector(connection("a")))
        assert(
          m.resolve(Target.Others(connection("a"))).toSet == Set(connection("b"), connection("c"))
        )
        assert(
          m.resolve(Target.Connections(Vector(connection("b"), connection("missing")))) == Vector(
            connection("b")
          )
        )
        assert(
          m.resolve(Target.AllExcept(Vector(connection("a"), connection("b")))) == Vector(
            connection("c")
          )
        )
        assert(
          m.resolve(Target.Groups(Vector(group("r1"), group("r2")))).toSet == Set(
            connection("a"),
            connection("b"),
            connection("c")
          )
        )
        assert(
          m.resolve(Target.GroupExcept(group("r1"), Vector(connection("a")))) == Vector(
            connection("b")
          )
        )
        assert(
          m.resolve(Target.OthersInGroup(group("r1"), connection("a"))) == Vector(connection("b"))
        )
        assert(
          m.resolve(Target.Users(Vector(user("ana")))).toSet == Set(
            connection("a"),
            connection("b")
          )
        )
    }
  }

  "R119 lifecycle order, onConnected failure cleanup, sequential invocations, streaming backpressure, and slow-client eviction" in {
    val first = HubMethod.call(method("first"), Arguments.args0, Codec.unit)
    val second = HubMethod.call(method("second"), Arguments.args0, Codec.unit)
    val ticks = HubMethod.stream(method("ticks"), Arguments.args1(Codec.int), Codec.int)
    val notify = ClientMethod(method("notify"), Arguments.args1(Codec.int))

    val contract = must(Contracts.serving(Names.hub("live"), first, second, ticks).client(notify))

    Scope.run {
      for
        events <- AtomicRef.init(Vector.empty[String])
        gate1Entered <- Fiber.Promise.init[Unit, Any]
        gate1Release <- Fiber.Promise.init[Unit, Any]
        hub = must(for
          b1 <- Hub.bind(contract).on(first) { (_, _) =>
            events
              .updateAndGet(_ :+ "first-start")
              .andThen(gate1Entered.completeUnitDiscard)
              .andThen(gate1Release.get)
              .andThen(events.updateAndGet(_ :+ "first-end").unit)
          }
          b2 <- b1.on(second)((_, _) => events.updateAndGet(_ :+ "second").unit)
          b3 <- b2.onStream(ticks) { (_, count, emit) =>
            Kyo.foreachDiscard((1 to count).toList)(emit)
          }
          built <- b3
            .onConnected(ctx =>
              if ctx.connectionId == connection("reject") then
                Abort.fail(HubFailure.HubError("denied on connect"))
              else events.updateAndGet(_ :+ s"connected:${ctx.connectionId.value}").unit
            )
            .onDisconnected((ctx, cause) =>
              events.updateAndGet(_ :+ s"disconnected:${ctx.connectionId.value}:$cause").unit
            )
            .build
        yield built)

        // Configure small outgoingQueueLimit = 2 to verify SlowClient eviction cleanly AND verify
        // onStream emitting 20 items (> 2) backpressures without SlowClient eviction!
        opts = HubOptions(outgoingQueueLimit = Limits.count(2))
        rt <- driver.startRuntime(hub, opts)

        // 1. Handshake refusal & onConnected failure must deliver wire refusal/Close frames cleanly
        // without calling onDisconnected and leave connectionCount == 0.
        badProto <- rt.connect(connection("badProto"))
        _ <- badProto.sendChunk(HandshakeRequest("messagepack", 1).toFrame.text)
        badProtoFrame <- badProto.receiveFrame
        _ <- badProto.awaitClosed

        rejected <- rt.connect(connection("reject"))
        _ <- rejected.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        rejectHs <- rejected.receiveFrame
        rejectClose <- nextMessage(rejected)
        _ <- rejected.awaitClosed
        afterRejectCount <- rt.connectionCount

        // 2. Sequential invocation ordering + queued CancelInvocation skipping handler 2.
        pipeA <- rt.connect(connection("a"))
        _ <- handshake(pipeA)
        _ <- pipeA.send(
          Messages.invoke(invocation("1"), method("first")),
          Messages.invoke(invocation("2"), method("second")),
          Messages.cancel(invocation("2")),
          Messages.invoke(invocation("2b"), method("second"))
        )
        _ <- gate1Entered.get
        beforeRelease <- events.get
        _ <- gate1Release.completeUnitDiscard
        c1 <- nextMessage(pipeA)
        c2Cancelled <- nextMessage(pipeA)
        c2b <- nextMessage(pipeA)

        // 3. Streaming 20 items (> outgoingQueueLimit = 2) succeeds via backpressure without SlowClient.
        _ <- pipeA.send(Messages.openStream(invocation("3"), method("ticks"), HubValue.Int64(20)))
        streamed <- Kyo.foreach((1 to 20).toList)(_ => nextMessage(pipeA))
        streamDone <- nextMessage(pipeA)

        // 4. Exact outgoingQueueLimit = 2: 2 undrained broadcasts leave B open; 3rd evicts B with
        // SlowClient and delivers Close frame while healthy A receives all broadcasts in FIFO order!
        pipeB <- rt.connect(connection("b"))
        _ <- handshake(pipeB)
        _ <- addressable(rt, pipeA, pipeB)
        b1 <- Abort.run[HubFailure](rt.clients.all.send(notify, 1)).andThen(nextMessage(pipeA))
        b2 <- Abort.run[HubFailure](rt.clients.all.send(notify, 2)).andThen(nextMessage(pipeA))
        countAfter2 <- rt.connectionCount
        b3 <- Abort.run[HubFailure](rt.clients.all.send(notify, 3)).andThen(nextMessage(pipeA))
        causeB <- pipeB.awaitClosed
        bCloseMsg <- nextMessage(pipeB)

        // 5. Server stop delivers Close(allowReconnect = true) and runs onDisconnected once.
        _ <- rt.stop
        causeA <- pipeA.awaitClosed
        aStopClose <- nextMessage(pipeA)
        finalEvents <- events.get
      yield
        assert(badProtoFrame.exists(_.text.contains("messagepack")))
        assert(rejectHs.contains(HandshakeResponse.Accepted.toFrame))
        assert(rejectClose == HubMessage.Close(Some("denied on connect"), allowReconnect = false))
        assert(afterRejectCount == 0)
        assert(!finalEvents.exists(_.startsWith("disconnected:reject")))
        assert(beforeRelease == Vector("connected:a", "first-start"))
        assert(c1 == Messages.done(invocation("1")))
        assert(c2Cancelled match
          case HubMessage.Completion(id, Outcome.Error(_), _) => id == invocation("2")
          case _ => false)
        assert(c2b == Messages.done(invocation("2b")))
        assert(finalEvents.count(_ == "second") == 1)
        assert(
          streamed.length == 20 && streamDone == Messages.done(invocation("3"))
        )
        assert(countAfter2 == 2)
        assert(causeB == DisconnectCause.SlowClient)
        assert(bCloseMsg match
          case HubMessage.Close(Some(_), false, _) => true
          case _ => false)
        assert(
          Vector(b1, b2, b3) == (1 to 3).toVector.map(n =>
            Messages.post(method("notify"), HubValue.Int64(n.toLong))
          )
        )
        assert(causeA == DisconnectCause.ServerStopped)
        assert(aStopClose == Messages.closeForNow)
        assert(finalEvents.count(_.startsWith("disconnected:a")) == 1)
    }
  }
  "R533 a stop ends each session in order and waits for a disconnect that already runs" in {
    val hold = HubMethod.call(method("hold"), Arguments.args0, Codec.unit)
    val contract =
      Contracts.serving(Names.hub("order"), hold)

    Scope.run {
      for
        events <- AtomicRef.init(Vector.empty[String])
        note = (text: String) => events.updateAndGet(_ :+ text).unit
        running <- Fiber.Promise.init[Unit, Any]
        never <- Fiber.Promise.init[Unit, Any]
        leaving <- Fiber.Promise.init[Unit, Any]
        gate <- Fiber.Promise.init[Unit, Any]
        hub = must(for
          bound <- Hub.bind(contract).on(hold) { (_, _) =>
            Scope.run {
              Scope
                .acquireRelease(note("acquired"))(_ => settle(20).andThen(note("released")))
                .andThen(running.completeUnitDiscard)
                .andThen(never.get)
            }
          }
          built <- bound
            .onConnected(_ => note("connected"))
            .onDisconnected((_, _) =>
              note("leaving")
                .andThen(leaving.completeUnitDiscard)
                .andThen(gate.uninterruptible.map(_.get))
                .andThen(note("left"))
            )
            .build
        yield built)
        rt <- driver.startRuntime(hub)
        pipe <- rt.connect(connection("a"))
        _ <- handshake(pipe)
        _ <- pipe.send(Messages.invoke(invocation("1"), method("hold")))
        _ <- running.get
        // The client leaves first, so the stop finds a close that another path began.
        _ <- pipe.closeTransport
        _ <- leaving.get
        stop <- Fiber.init(rt.stop)
        _ <- settle(500)
        early <- stop.poll
        during <- rt.connectionCount
        _ <- gate.completeUnitDiscard
        _ <- stop.get
        after <- rt.connectionCount
        cause <- pipe.awaitClosed
        seen <- events.get
      yield
        assert(early.isEmpty)
        assert(during == 1 && after == 0)
        assert(cause == DisconnectCause.ClientClosed(None))
        assert(seen == Vector("connected", "acquired", "released", "leaving", "left"))
    }
  }
end SignalRHubContract
