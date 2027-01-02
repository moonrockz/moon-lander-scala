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

  /** A method with no argument that takes one upload stream of numbers. */
  private def taking[R](name: String, result: Codec[R]): HubMethod[Unit, R] =
    UploadMethod.call(method(name), Arguments.args0, Codec.int, result).method

  "R113 R119 upload streams deliver items in order and unread uploads clean up on early return" in {
    val sum = taking("sum", Codec.int)
    val ignoreUpload = taking("ignoreUpload", Codec.string)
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
    val read = taking("read", Codec.string)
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
    val read = taking("read", Codec.string)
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
        // The hub adds a connection after the answer to its handshake, so wait for that.
        _ <- eventually(rt.connectionCount)(_ == 2)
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
    val ignoreUp = taking("ignoreUp", Codec.string)
    val holdUp = taking("holdUp", Codec.unit)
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
        // The answer to the handshake goes out before the session joins, so the count can be late.
        _ <- eventually(rt.connectionCount)(_ >= 1)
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

        // 4. maxUploadItems = 2 makes the 3rd unread upload item wait, and closes nothing.
        p2 <- rt.connected(connection("items"))
        _ <- p2.send(
          Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("b1")),
          Messages.uploadItem(stream("b1"), HubValue.Int64(1)),
          Messages.uploadItem(stream("b1"), HubValue.Int64(2)),
          Messages.uploadItem(stream("b1"), HubValue.Int64(3))
        )
        _ <- awaitWaiting(rt)
        countWhileHeld <- rt.connectionCount
        _ <- gate.completeUnitDiscard
        // The handler ends with items unread. Its end frees the item that waited.
        heldReply <- p2.message
      yield
        assert(dupCause.isInstanceOf[DisconnectCause.ProtocolViolation] && countAfterDup == 1)
        assert(panicReply == Messages.failed(invocation("p"), "encode panic"))
        assert(overStreamsCause.isInstanceOf[DisconnectCause.ProtocolViolation])
        // The first connection closed in step 3, so this one is the only one, and it is open.
        assert(countWhileHeld == 1)
        assert(heldReply == Messages.done(invocation("1")))
    }
  }

  /** A hub whose one method gives the items of its upload stream in the order that it read them. */
  private val listed = taking("listed", Codec.string)

  private def listing(context: HubContext): String < (Async & Abort[HubFailure]) =
    def read(seen: Vector[Int]): String < (Async & Abort[HubFailure]) =
      context.readUpload(context.uploads.head, Codec.int).map {
        case Some(number) => read(seen :+ number)
        case None => seen.mkString(",")
      }
    read(Vector.empty)

  private def numbers(of: StreamId, items: Range): Seq[HubMessage] =
    items.map(n => Messages.uploadItem(of, HubValue.Int64(n.toLong)))

  "R155 a burst of upload items beyond the item bound waits for the handler and loses no item" in {
    val hub = Hubs.single(Names.hub("uploads"), listed)((context, _) => listing(context))
    Scope.run {
      for
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(2)))
        pipe <- rt.connected(connection("burst"))
        // The whole stream in one chunk, as the official clients send it.
        _ <- pipe.send(
          (Messages.invokeWithUploads(invocation("1"), method("listed"), stream("s")) +:
            numbers(stream("s"), 1 to 50) :+ Messages.uploadDone(stream("s")))*
        )
        reply <- pipe.message
        count <- rt.connectionCount
      yield
        assert(reply == Messages.result(invocation("1"), HubValue.Str((1 to 50).mkString(","))))
        assert(count == 1)
    }
  }

  "R155 two uploads of one connection whose items interleave both end, with one call at a time" in {
    val hub = Hubs.single(Names.hub("two"), listed)((context, _) => listing(context))
    Scope.run {
      for
        // `parallelCalls` is one. A second call that waited for its turn would never read its
        // items, and the first call would wait for its own items behind them.
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(1)))
        pipe <- rt.connected(connection("two"))
        _ <- pipe.send(
          (Vector(
            Messages.invokeWithUploads(invocation("1"), method("listed"), stream("a")),
            Messages.invokeWithUploads(invocation("2"), method("listed"), stream("b"))
          ) ++ numbers(stream("b"), 1 to 3) ++ numbers(stream("a"), 4 to 5) ++ Vector(
            Messages.uploadDone(stream("b")),
            Messages.uploadDone(stream("a"))
          ))*
        )
        replies <- Abort.run[Timeout](
          Async.timeout(10.seconds)(
            pipe.message.map(first => pipe.message.map(second => Set(first, second)))
          )
        )
      yield assert(
        replies == Result.succeed(
          Set(
            Messages.result(invocation("1"), HubValue.Str("4,5")),
            Messages.result(invocation("2"), HubValue.Str("1,2,3"))
          )
        )
      )
    }
  }

  "R155 a call with an upload stream starts while another call of its connection holds the only lane" in {
    val hold = HubMethod.call(method("hold"), Arguments.args0, Codec.unit)
    val contract = Contracts.serving(Names.hub("lanes"), hold, listed)
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        hub = must(for
          b1 <- Hub.bind(contract).on(hold)((_, _) => gate.get)
          b2 <- b1.on(listed)((context, _) => listing(context))
          built <- b2.build
        yield built)
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(1)))
        pipe <- rt.connected(connection("lanes"))
        _ <- pipe.send(
          (Vector(
            Messages.invoke(invocation("h"), method("hold")),
            Messages.invokeWithUploads(invocation("1"), method("listed"), stream("s"))
          ) ++ numbers(stream("s"), 1 to 5) :+ Messages.uploadDone(stream("s")))*
        )
        uploaded <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.message))
        // The answer goes out before the call is counted as ended.
        openWhileHeld <- eventually(rt.openInvocations)(_ == 1)
        _ <- gate.completeUnitDiscard
        held <- pipe.message
      yield
        val expected = Messages.result(invocation("1"), HubValue.Str("1,2,3,4,5"))
        assert(uploaded == Result.succeed(expected))
        assert(openWhileHeld == 1)
        assert(held == Messages.done(invocation("h")))
    }
  }

  /** The error of a call with `sent` upload streams of a method that takes `takes`. ASP.NET Core
    * gave this text for one stream too many or too few.
    */
  private def wrongStreams(target: String, sent: Int, takes: Int): String =
    s"An unexpected error occurred invoking '$target' on the server. " +
      s"HubException: Client sent $sent stream(s), Hub method expects $takes."

  "R156 a call with another number of upload streams than its method takes waits for its turn, is refused, and its items stop nothing" in {
    val hold = HubMethod.call(method("hold"), Arguments.args0, Codec.unit)
    val contract = Contracts.serving(Names.hub("counted"), hold, listed)
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        hub = must(for
          b1 <- Hub.bind(contract).on(hold)((_, _) => gate.get)
          b2 <- b1.on(listed)((context, _) => listing(context))
          built <- b2.build
        yield built)
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(1)))
        pipe <- rt.connected(connection("counted"))
        // `hold` holds the only lane. The call of `hold` with a stream waits behind it, as a call
        // with no stream does. Nothing keeps its items, so the reader goes on to the upload after
        // them.
        _ <- pipe.send(
          (Vector(
            Messages.invoke(invocation("h"), method("hold")),
            Messages.invokeWithUploads(invocation("x"), method("hold"), stream("sx"))
          ) ++ numbers(stream("sx"), 1 to 5) ++ Vector(
            Messages.invokeWithUploads(invocation("1"), method("listed"), stream("s")),
            Messages.uploadItem(stream("s"), HubValue.Int64(7)),
            Messages.uploadDone(stream("s"))
          ))*
        )
        uploaded <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.message))
        // The answer goes out before the call is counted as ended.
        openWhileHeld <- eventually(rt.openInvocations)(_ == 2)
        _ <- gate.completeUnitDiscard
        held <- pipe.message
        refused <- pipe.message
        _ <- pipe.send(Messages.invoke(invocation("2"), method("listed")))
        none <- pipe.message
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("3"), method("listed"), stream("a"), stream("b"))
        )
        two <- pipe.message
      yield
        assert(uploaded == Result.succeed(Messages.result(invocation("1"), HubValue.Str("7"))))
        assert(openWhileHeld == 2)
        assert(held == Messages.done(invocation("h")))
        assert(refused == Messages.failed(invocation("x"), wrongStreams("hold", 1, 0)))
        assert(none == Messages.failed(invocation("2"), wrongStreams("listed", 0, 1)))
        assert(two == Messages.failed(invocation("3"), wrongStreams("listed", 2, 1)))
    }
  }

  "R156 calls that have not answered hold no more upload streams than the limit, and a call over it is refused on an open session" in {
    val holdUp = taking("holdUp", Codec.unit)
    // The stream ends at once, so it is not open on the wire. Its call still holds it.
    def whole(id: String): Vector[HubMessage] =
      Vector(
        Messages.invokeWithUploads(invocation(id), method("holdUp"), stream(s"s$id")),
        Messages.uploadDone(stream(s"s$id"))
      )
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        hub = Hubs.single(Names.hub("held"), holdUp)((_, _) => gate.get)
        limit = Limits.count(2)
        rt <- HubRuntime.start(hub, HubOptions(maxUploadStreams = limit))
        pipe <- rt.connected(connection("held"))
        _ <- pipe.send((whole("1") ++ whole("2") ++ whole("3"))*)
        over <- pipe.message
        // The ID of a stream is free on the wire after its end. The call that reads it has it.
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("4"), method("holdUp"), stream("s1")),
          Messages.uploadDone(stream("s1"))
        )
        again <- pipe.message
        open <- rt.openInvocations
        count <- rt.connectionCount
        _ <- gate.completeUnitDiscard
        ended <- pipe.message.map(first => pipe.message.map(second => Set(first, second)))
        _ <- pipe.send(whole("5")*)
        later <- pipe.message
      yield
        assert(over == Messages.failed(invocation("3"), HubRuntime.uploadStreamsInUse(limit)))
        assert(
          again == Messages.failed(invocation("4"), HubRuntime.uploadStreamStillRead(stream("s1")))
        )
        assert(open == 2 && count == 1)
        assert(ended == Set(Messages.done(invocation("1")), Messages.done(invocation("2"))))
        assert(later == Messages.done(invocation("5")))
    }
  }

  "R156 a stream that takes the ID of a stream which a call still reads gives that call no item and stops nothing" in {
    val noop = HubMethod.call(method("noop"), Arguments.args0, Codec.unit)
    val contract = Contracts.serving(Names.hub("reused"), listed, noop)
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        whole <- Fiber.Promise.init[String, Any]
        hub = must(for
          b1 <- Hub.bind(contract).on(listed) { (context, _) =>
            listing(context).map { seen =>
              whole.completeDiscard(Result.succeed(seen)).andThen(gate.get).andThen(seen)
            }
          }
          b2 <- b1.on(noop)((_, _) => ())
          built <- b2.build
        yield built)
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(1)))
        pipe <- rt.connected(connection("reused"))
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("1"), method("listed"), stream("s")),
          Messages.uploadItem(stream("s"), HubValue.Int64(7)),
          Messages.uploadDone(stream("s"))
        )
        read <- whole.get
        // The stream ended, so its ID is free on the wire, and its call has not answered. Two
        // more streams take the ID: one of a call that is refused for it, and one of a method
        // that takes no stream. Each has more items than the buffer of the first call holds.
        again = Messages.invokeWithUploads(invocation("2"), method("listed"), stream("s")) +:
          numbers(stream("s"), 1 to 5) :+ Messages.uploadDone(stream("s"))
        wrong = Messages.invokeWithUploads(invocation("3"), method("noop"), stream("s")) +:
          numbers(stream("s"), 1 to 5) :+ Messages.uploadDone(stream("s"))
        _ <- pipe.send((again ++ wrong :+ Messages.invoke(invocation("4"), method("noop")))*)
        refused <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.message))
        counted <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.message))
        after <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.message))
        waiting <- rt.waitingReaders
        _ <- gate.completeUnitDiscard
        first <- pipe.message
      yield
        assert(read == "7")
        assert(
          refused == Result.succeed(
            Messages.failed(invocation("2"), HubRuntime.uploadStreamStillRead(stream("s")))
          )
        )
        assert(
          counted == Result.succeed(Messages.failed(invocation("3"), wrongStreams("noop", 1, 0)))
        )
        assert(after == Result.succeed(Messages.done(invocation("4"))))
        assert(waiting == 0)
        // The call read its own stream and nothing of the two that followed.
        assert(first == Messages.result(invocation("1"), HubValue.Str("7")))
    }
  }

  "R156 a call that is cancelled gives back its upload stream" in {
    val holdUp = taking("holdUp", Codec.unit)
    Scope.run {
      for
        entered <- Fiber.Promise.init[Unit, Any]
        // The first call waits until it is cancelled, and the second one answers at once.
        hub = Hubs.single(Names.hub("cancelled"), holdUp) { (_, _) =>
          entered.done.map {
            case false => entered.completeUnitDiscard.andThen(Async.never)
            case true => ()
          }
        }
        rt <- HubRuntime.start(hub, HubOptions(maxUploadStreams = Limits.count(1)))
        pipe <- rt.connected(connection("cancelled"))
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("s1")),
          Messages.uploadDone(stream("s1"))
        )
        _ <- entered.get
        _ <- pipe.send(Messages.cancel(invocation("1")))
        cancelled <- pipe.message
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("2"), method("holdUp"), stream("s2")),
          Messages.uploadDone(stream("s2"))
        )
        next <- pipe.message
      yield
        assert(cancelled == Messages.failed(invocation("1"), "Invocation canceled."))
        assert(next == Messages.done(invocation("2")))
    }
  }

  "R156 a handler is bound only to a method that takes the upload streams that the contract declares" in {
    val plain = HubMethod.call(method("sum"), Arguments.args0, Codec.int)
    val uploading = taking("sum", Codec.int)
    val overPlain =
      Hub.bind(Contracts.serving(Names.hub("bound"), plain)).on(uploading)((_, _) => 0)
    val overUploading =
      Hub.bind(Contracts.serving(Names.hub("bound"), uploading)).on(plain)((_, _) => 0)
    val same =
      Hub.bind(Contracts.serving(Names.hub("bound"), uploading)).on(uploading)((_, _) => 0)
    assert(
      overPlain.failure == Present(
        BindError.OtherUploads(method("sum"), UploadStreams.NoStream, UploadStreams.OneStream)
      )
    )
    assert(
      overUploading.failure == Present(
        BindError.OtherUploads(method("sum"), UploadStreams.OneStream, UploadStreams.NoStream)
      )
    )
    assert(same.isSuccess)
    assert(
      overPlain.failure.map(_.message) == Present(
        "The hub method 'sum' takes 0 upload stream(s) in the contract and 1 where it is bound."
      )
    )
  }

  "R156 the recorder fails the read of a stream that it was not given, as the runtime does" in {
    for
      recorder <- Recorder.init(uploads = Map(stream("s") -> (Vector(HubValue.Int64(7)), None)))
      context = recorder.context(connection("recorded"), uploads = Vector(stream("s")))
      item <- Abort.run[HubFailure](context.readUpload(stream("s"), Codec.int))
      done <- Abort.run[HubFailure](context.readUpload(stream("s"), Codec.int))
      again <- Abort.run[HubFailure](context.readUpload(stream("s"), Codec.int))
      other <- Abort.run[HubFailure](context.readUpload(stream("t"), Codec.int))
    yield
      assert(item == Result.succeed(Some(7)))
      assert(done == Result.succeed(None) && again == Result.succeed(None))
      assert(other == Result.fail(HubFailure.HubError(HubRuntime.noUploadStream(stream("t")))))
  }

  "R155 a transport that ends while the reader is in the middle of a chunk ends the session, also with a later upload in that chunk" in {
    val holdUp = taking("holdUp", Codec.unit)
    Scope.run {
      for
        never <- Fiber.Promise.init[Unit, Any]
        hub = Hubs.single(Names.hub("mid"), holdUp)((_, _) => never.get)
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(1)))
        pipe <- rt.connected(connection("mid"))
        // The reader waits at the second item of `a`. The call that reads `b` is behind it in the
        // same chunk, so the buffer of `b` does not exist yet when the transport ends.
        _ <- pipe.send(
          ((Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("a")) +:
            numbers(stream("a"), 1 to 2)) ++
            (Messages.invokeWithUploads(invocation("2"), method("holdUp"), stream("b")) +:
              numbers(stream("b"), 1 to 3)))*
        )
        _ <- awaitWaiting(rt)
        _ <- pipe.closeTransport
        cause <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.awaitClosed))
        count <- rt.connectionCount
      yield
        assert(cause == Result.succeed(DisconnectCause.ClientClosed(None)))
        assert(count == 0)
    }
  }

  /** What `heldUpload` saw after the handler ended: the answer, the Close message that follows,
    * whether the client had its whole timeout again, and the cause of the end.
    */
  final private case class AfterHold(
      reply: HubMessage,
      close: HubMessage,
      wholeTimeoutAgain: Boolean,
      cause: DisconnectCause
  ) derives CanEqual

  /** What `heldUpload` saw: the connections while the handler held the stream, and the rest. */
  final private case class Held(countWhileHeld: Int, after: Result[Timeout, AfterHold])
      derives CanEqual

  private val TimedOutClose: HubMessage =
    HubMessage.Close(
      Some("Client timeout elapsed without receiving a message."),
      allowReconnect = true
    )

  "R155 a client is not timed out while its upload item or the end of its upload waits for a handler, and is timed out again after" in {
    def item(n: Long): HubMessage = Messages.uploadItem(stream("u"), HubValue.Int64(n))
    for
      // The buffer holds one item, so the second one waits and the third one is not read.
      items <- heldUpload(item(1), item(2), item(3))
      // The end of the stream waits behind the one item that the buffer holds.
      end <- heldUpload(item(1), Messages.uploadDone(stream("u")))
    yield
      val expected = Held(
        1,
        Result.succeed(
          AfterHold(
            Messages.done(invocation("1")),
            TimedOutClose,
            wholeTimeoutAgain = true,
            DisconnectCause.TimedOut
          )
        )
      )
      assert(items == expected)
      assert(end == expected)
    end for
  }

  /** A client invokes a handler that reads nothing of its upload stream, sends `afterInvocation`,
    * and is silent. Three client timeouts after the reader began to wait, the handler ends.
    *
    * It runs on the real clock, with a client timeout of one second. The time control of Kyo is for
    * one fiber, and its tick stops at a sleeper that was cancelled, so a count of sleepers does not
    * say on Scala.js that the timer of the session ran.
    */
  private def heldUpload(afterInvocation: HubMessage*)(using Frame): Held < Async =
    val holdUp = taking("holdUp", Codec.unit)
    def nextOther(pipe: FramePipe): HubMessage < Async =
      pipe.message.map {
        case HubMessage.Ping => nextOther(pipe)
        case other => other
      }
    Scope.run {
      for
        gate <- Fiber.Promise.init[Unit, Any]
        hub = Hubs.single(Names.hub("busy"), holdUp)((_, _) => gate.get)
        rt <- HubRuntime.start(
          hub,
          HubOptions(
            keepAliveInterval = Limits.millis(200),
            clientTimeout = Limits.seconds(1),
            maxUploadItems = Limits.count(1)
          )
        )
        pipe <- rt.connected(connection("busy"))
        _ <- pipe.send(
          (Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("u")) +:
            afterInvocation)*
        )
        _ <- awaitWaiting(rt)
        // Three client timeouts pass while the handler holds the stream.
        _ <- Async.sleep(3.seconds)
        countWhileHeld <- rt.connectionCount
        released <- Clock.now.map(_.toJava.toEpochMilli)
        _ <- gate.completeUnitDiscard
        after <- Abort.run[Timeout](Async.timeout(10.seconds) {
          for
            reply <- nextOther(pipe)
            // The reader reads again, and the client is silent: the timeout counts again, from now.
            close <- nextOther(pipe)
            closedAt <- Clock.now.map(_.toJava.toEpochMilli)
            cause <- pipe.awaitClosed
          yield AfterHold(reply, close, closedAt - released >= 900L, cause)
        })
      yield Held(countWhileHeld, after)
    }
  end heldUpload

  /** What `endedWhileHeld` saw: the cause of the end, whether the handler was cancelled, and the
    * count of connections after.
    */
  private type EndWhileHeld = (Result[Timeout, DisconnectCause], Boolean, Int)

  /** A client invokes a handler that reads nothing of its upload stream and sends
    * `afterInvocation`, so the reader of its session waits for the handler. Then `end` runs.
    */
  private def endedWhileHeld(end: (HubRuntime, FramePipe) => Unit < Async)(
      afterInvocation: HubMessage*
  )(using Frame): EndWhileHeld < Async =
    val holdUp = taking("holdUp", Codec.unit)
    Scope.run {
      for
        never <- Fiber.Promise.init[Unit, Any]
        entered <- Fiber.Promise.init[Unit, Any]
        cancelled <- Fiber.Promise.init[Unit, Any]
        hub = Hubs.single(Names.hub("gone"), holdUp)((_, _) =>
          Sync.ensure(cancelled.completeUnitDiscard)(
            entered.completeUnitDiscard.andThen(never.get)
          )
        )
        rt <- HubRuntime.start(hub, HubOptions(maxUploadItems = Limits.count(1)))
        pipe <- rt.connected(connection("gone"))
        _ <- pipe.send(
          (Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("u")) +:
            afterInvocation)*
        )
        // A call that is cancelled before its handler starts never runs it, so the handler has
        // to be there before the end.
        _ <- entered.get
        _ <- awaitWaiting(rt)
        ending <- Fiber.init(end(rt, pipe))
        cause <- Abort.run[Timeout](Async.timeout(10.seconds)(pipe.awaitClosed))
        _ <- ending.getResult
        handlerEnded <- cancelled.done
        count <- rt.connectionCount
      yield (cause, handlerEnded, count)
    }
  end endedWhileHeld

  "R155 a client that goes away while its upload waits for a handler ends the session and cancels the handler" in {
    def item(n: Long): HubMessage = Messages.uploadItem(stream("u"), HubValue.Int64(n))
    def goneAway(afterInvocation: HubMessage*): EndWhileHeld < Async =
      endedWhileHeld((_, pipe) => pipe.closeTransport)(afterInvocation*)
    for
      // The buffer holds one item, so the second item waits for the handler.
      items <- goneAway(item(1), item(2), item(3))
      // The end of the stream waits behind the one item that the buffer holds.
      end <- goneAway(item(1), Messages.uploadDone(stream("u")))
      // A Close message in the same chunk is behind the item that waits. It still names the cause.
      said <- goneAway(item(1), item(2), HubMessage.Close(Some("bye"), allowReconnect = false))
    yield
      assert(items == (Result.succeed(DisconnectCause.ClientClosed(None)), true, 0))
      assert(end == (Result.succeed(DisconnectCause.ClientClosed(None)), true, 0))
      assert(said == (Result.succeed(DisconnectCause.ClientClosed(Some("bye"))), true, 0))
  }

  "R155 a stop of the runtime ends a session whose upload waits for a handler" in {
    def item(n: Long): HubMessage = Messages.uploadItem(stream("u"), HubValue.Int64(n))
    endedWhileHeld((rt, _) => rt.stop)(item(1), item(2), item(3)).map { stopped =>
      assert(stopped == (Result.succeed(DisconnectCause.ServerStopped), true, 0))
    }
  }

  "R155 a drain that reaches its limit ends a session whose upload waits for a handler, and cancels the handler" in {
    def item(n: Long): HubMessage = Messages.uploadItem(stream("u"), HubValue.Int64(n))
    endedWhileHeld((rt, _) => rt.drain(Limits.millis(300)).unit)(item(1), item(2), item(3)).map {
      drained => assert(drained == (Result.succeed(DisconnectCause.ServerStopped), true, 0))
    }
  }

  "R155 onDisconnected runs after the handler of an upload call ended" in {
    val holdUp = taking("holdUp", Codec.unit)
    Scope.run {
      for
        order <- AtomicRef.init(Vector.empty[String])
        entered <- Fiber.Promise.init[Unit, Any]
        never <- Fiber.Promise.init[Unit, Any]
        hub = must(
          Hub
            .bind(Contracts.serving(Names.hub("order"), holdUp))
            .on(holdUp)((_, _) =>
              Sync.ensure(order.updateAndGet(_ :+ "handler").unit)(
                entered.completeUnitDiscard.andThen(never.get)
              )
            )
            .map(_.onDisconnected((_, _) => order.updateAndGet(_ :+ "disconnected").unit))
            .flatMap(_.build)
        )
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection("order"))
        _ <- pipe.send(Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("u")))
        _ <- entered.get
        _ <- pipe.closeTransport
        cause <- pipe.awaitClosed
        seen <- order.get
      yield
        assert(cause == DisconnectCause.ClientClosed(None))
        assert(seen == Vector("handler", "disconnected"))
    }
  }

  "R155 a handler that still reads an upload when its connection ends gets a failure and no clean end" in {
    val holdUp = taking("holdUp", Codec.unit)
    Scope.run {
      for
        seen <- AtomicRef.init(Vector.empty[Result[HubFailure, Option[Int]]])
        never <- Fiber.Promise.init[Unit, Any]
        // The read goes on in a fiber that the cancel of the handler does not reach.
        hub = Hubs.single(Names.hub("cut"), holdUp) { (context, _) =>
          def read: Unit < Async =
            Abort.run[HubFailure](context.readUpload(context.uploads.head, Codec.int)).map {
              result =>
                seen.updateAndGet(_ :+ result).andThen {
                  result match
                    case Result.Success(Some(_)) => read
                    case _ => ()
                }
            }
          Fiber.initUnscoped(read).andThen(never.get)
        }
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection("cut"))
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("1"), method("holdUp"), stream("u")),
          Messages.uploadItem(stream("u"), HubValue.Int64(7))
        )
        _ <- eventually(seen.get)(_.nonEmpty)
        _ <- pipe.closeTransport
        results <- eventually(seen.get)(_.size >= 2)
      yield assert(
        results == Vector(
          Result.succeed(Some(7)),
          Result.fail(HubFailure.HubError(HubRuntime.UploadCutShort))
        )
      )
    }
  }

  "R156 a handler reads only the upload stream of its own call, and no more of it after its call answered" in {
    val twice = taking("twice", Codec.string)
    Scope.run {
      for
        go <- Fiber.Promise.init[Unit, Any]
        theirs <- Fiber.Promise.init[Unit, Any]
        late <- AtomicRef.init(Vector.empty[Result[HubFailure, Option[Int]]])
        hub = Hubs.single(Names.hub("own"), twice) { (context, _) =>
          val own = context.uploads.head
          // The read goes on in a fiber that outlives the handler.
          val after = go.get
            .andThen(Abort.run[HubFailure](context.readUpload(own, Codec.int)))
            .map(result => late.updateAndGet(_ :+ result).unit)
          // The other call holds its stream, with an item in its buffer, and reads it later.
          if own == stream("theirs") then theirs.get.andThen(listing(context))
          else
            Fiber
              .initUnscoped(after)
              .andThen(Abort.run[HubFailure](context.readUpload(stream("theirs"), Codec.int)))
              .map(other => s"${context.uploads.size} $other")
        }
        rt <- HubRuntime.start(hub)
        pipe <- rt.connected(connection("own"))
        // The stream of the other call is open, and holds an item, while this handler asks for it.
        _ <- pipe.send(
          Messages.invokeWithUploads(invocation("2"), method("twice"), stream("theirs")),
          Messages.uploadItem(stream("theirs"), HubValue.Int64(9)),
          Messages.invokeWithUploads(invocation("1"), method("twice"), stream("mine")),
          Messages.uploadItem(stream("mine"), HubValue.Int64(7)),
          Messages.uploadDone(stream("mine"))
        )
        answer <- pipe.message
        _ <- pipe.send(Messages.uploadDone(stream("theirs")))
        _ <- theirs.completeUnitDiscard
        other <- pipe.message
        _ <- go.completeUnitDiscard
        afterAnswer <- eventually(late.get)(_.nonEmpty)
      yield
        val refused: Result[HubFailure, Option[Int]] =
          Result.fail(HubFailure.HubError(HubRuntime.noUploadStream(stream("theirs"))))
        assert(answer == Messages.result(invocation("1"), HubValue.Str(s"1 $refused")))
        // The other call lost no item to that read.
        assert(other == Messages.result(invocation("2"), HubValue.Str("9")))
        // The whole stream was there. A read after the answer still gives no item and no clean end.
        assert(afterAnswer == Vector(Result.fail(HubFailure.HubError(HubRuntime.UploadCutShort))))
    }
  }

  "R114 R119 R155 virtual-time HubRuntime enforces handshake timeout without onDisconnected and peer timeout with a Close that allows a reconnect" in {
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
          closeMsg <- silentPeer.message
          peerCause <- silentPeer.awaitClosed
          discLog <- disconnected.get
        yield
          // A client that was only late can connect again, as with ASP.NET Core.
          assert(closeMsg == TimedOutClose)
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
        // The hub adds a connection after the answer to its handshake, so wait for that.
        _ <- eventually(rt.connectionCount)(_ == 2)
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

  /** Wait until the reader of one session waits for room in an upload buffer. */
  private def awaitWaiting(rt: HubRuntime): Unit < Async =
    eventually(rt.waitingReaders, tries = Int.MaxValue)(_ == 1).unit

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
