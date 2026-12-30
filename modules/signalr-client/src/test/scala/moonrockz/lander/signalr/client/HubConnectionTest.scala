package moonrockz.lander.signalr.client

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec
import moonrockz.lander.signalr.testkit.{Limits, Messages, Names}
import moonrockz.lander.signalr.testkit.Names.{invocation, method}
import moonrockz.lander.testkit.Assertions
import moonrockz.lander.testkit.Waits.{ends, eventually, settle}

/** Unit tests for what a connection does at its edges, over a socket that the test holds both ends
  * of (`R138`, `R139`, `R141`). The black-box client contract in `signalr-tck` covers the rest.
  */
class HubConnectionTest extends Test[Async] with Assertions:

  private val url: HubUrl = Names.url("http://hub.test/chat")
  private val echo: HubMethod[String, String] =
    HubMethod.call(method("echo"), Arguments.args1(Codec.string), Codec.string)
  private val measure: HubMethod[Double, Double] =
    HubMethod.call(method("measure"), Arguments.args1(Codec.double), Codec.double)
  private val count: HubMethod[Int, Int] =
    HubMethod.stream(method("count"), Arguments.args1(Codec.int), Codec.int)
  private val note: ClientMethod[String] =
    ClientMethod(method("note"), Arguments.args1(Codec.string))
  private val confirm: ClientCall[String, Boolean] =
    ClientCall(method("confirm"), Arguments.args1(Codec.string), Codec.bool)

  private def connect(
      socket: FakeSocket,
      handlers: ClientHandlers = ClientHandlers.empty,
      options: ClientOptions = ClientOptions()
  )(using AssertScope): HubConnection < (Scope & Async) =
    Abort
      .run[ClientError](
        HubConnection.connect(url, handlers, options)(using FakeSocket.transport(socket))
      )
      .map(succeeded[ClientError, HubConnection])

  /** Ask for the client result of `confirm` and give the Completion that the client wrote. */
  private def asked(handlers: ClientHandlers, arguments: HubValue*)(using
      AssertScope
  ): HubMessage < Async =
    Scope.run {
      for
        socket <- FakeSocket.accepted
        _ <- connect(socket, handlers)
        _ <- socket.push(
          Messages.invoke(invocation("s1"), method("confirm"), arguments*)
        )
        written <- socket.awaitMessages(1)
      yield written.headOption.getOrElse(fail("The client wrote no answer."))
    }

  private def errorOf(text: String): HubMessage =
    Messages.failed(invocation("s1"), text)

  "R139 a client call handler that fails sends its text as the error of the result" in
    asked(ClientHandlers.empty.onCall(confirm)(_ => Abort.fail("not now")), HubValue.Str("sure?"))
      .map { answer =>
        assert(answer == errorOf("not now"))
      }

  "R139 a client call handler that throws sends an error with no exception text" in {
    val handlers =
      ClientHandlers.empty.onCall(confirm)(_ => throw new IllegalStateException("secret detail"))
    asked(handlers, HubValue.Str("sure?")).map { answer =>
      assert(answer == errorOf("The client handler of 'confirm' failed."))
    }
  }

  "R139 a handler with no result sends an error when the server waits for a result" in {
    val handlers =
      ClientHandlers.empty.on(ClientMethod(method("confirm"), Arguments.args1(Codec.string)))(_ =>
        ()
      )
    asked(handlers, HubValue.Str("sure?")).map { answer =>
      assert(answer == errorOf("The client handler gave no result."))
    }
  }

  "R139 arguments that do not decode send an error that names the method" in
    asked(ClientHandlers.empty.onCall(confirm)(_ => true), HubValue.Int64(1)).map {
      case HubMessage.Completion(_, Outcome.Error(text), _) =>
        assert(text.startsWith("Failed to invoke 'confirm': "))
      case other => fail(s"The client wrote another message: $other")
    }

  "R139 a handler that fails for a message with no invocation ID writes nothing, and the next handler runs" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        seen <- AtomicRef.init(Vector.empty[String])
        handlers = ClientHandlers.empty.on(note) { text =>
          if text == "bad" then throw new IllegalStateException("bad note")
          else seen.updateAndGet(_ :+ text).unit
        }
        _ <- connect(socket, handlers)
        _ <- socket.push(Messages.post(method("note"), HubValue.Str("bad")))
        _ <- socket.push(Messages.post(method("note"), HubValue.Str("good")))
        _ <- socket.push(
          Messages.invoke(invocation("s1"), method("confirm"), HubValue.Str("x"))
        )
        written <- socket.awaitMessages(1)
        got <- seen.get
      yield
        assert(got == Vector("good"))
        assert(written == Vector(errorOf("The client has no handler for 'confirm'.")))
    }

  "R138 arguments that do not encode fail the call and write no message" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        outcome <- Abort.run[ClientError](connection.invoke(measure, Double.NaN))
        written <- socket.messages
      yield outcome match
        case Result.Failure(ClientError.EncodeFailed(_)) => assert(written.isEmpty)
        case other => fail(s"The call did not fail with an encode failure: $other")
    }

  private val total: UploadMethod[Int, Int, Int] =
    UploadMethod.call(method("total"), Arguments.args1(Codec.int), Codec.int, Codec.int)

  /** The numbers 1 to `last`, one for each step. `taken` counts the steps, and the first one waits
    * for `go`.
    */
  private def counted(
      last: Int,
      taken: AtomicInt,
      go: Fiber.Promise[Unit, Any]
  ): Stream[Int, Async] =
    Stream[Int, Async] {
      go.get.andThen(Loop(1) { next =>
        if next > last then Loop.done(())
        else taken.incrementAndGet.andThen(Emit.value(Chunk(next))).andThen(Loop.continue(next + 1))
      })
    }

  /** The first item, and then `after` in place of a second one. */
  private def oneThen(after: Unit < Async): Stream[Int, Async] =
    Stream[Int, Async](Emit.value(Chunk(1)).andThen(after))

  private def endOf(stream: StreamId, error: String): HubMessage =
    Messages.uploadFailed(stream, error)

  "R153 a socket that takes no item holds the producer back, and then the items follow the invocation in order" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        taken <- AtomicInt.init(0)
        go <- Fiber.Promise.init[Unit, Any]
        calling <- Fiber.init(
          Abort.run[ClientError](connection.invoke(total, 5, counted(3, taken, go)))
        )
        // The invocation is written. The socket stops before the first item.
        _ <- socket.awaitMessages(1)
        _ <- socket.stall
        _ <- go.completeUnitDiscard
        stalled <- socket.awaitStalled(1)
        _ <- settle()
        held <- taken.get
        _ <- socket.resume
        written <- socket.awaitMessages(5)
        _ <- calling.interrupt
      yield
        assert(stalled)
        // The first item waits in the socket, and the producer took no second one.
        assert(held == 1)
        written match
          case Vector(
                HubMessage.Invocation(Some(_), name, arguments, Vector(stream), _),
                HubMessage.StreamItem(one, HubValue.Int64(1L), _),
                HubMessage.StreamItem(two, HubValue.Int64(2L), _),
                HubMessage.StreamItem(three, HubValue.Int64(3L), _),
                HubMessage.Completion(ended, Outcome.NoResult, _)
              ) =>
            assert(name == total.name && arguments == Vector(HubValue.Int64(5L)))
            assert(Vector(one, two, three, ended).forall(_.value == stream.value))
          case other => fail(s"The client wrote $other")
    }

  "R153 an invocation that the hub answers first ends its upload stream with an error and sends no further item" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        never <- Fiber.Promise.init[Unit, Any]
        calling <- Fiber.init(
          Abort.run[ClientError](connection.invoke(total, 5, oneThen(never.get)))
        )
        started <- socket.awaitMessages(2)
        id = started.collectFirst { case HubMessage.Invocation(Some(id), _, _, _, _) => id }
        _ <- socket.push(Messages.result(id.getOrElse(fail("no ID")), HubValue.Int64(7L)))
        answer <- calling.get
        written <- socket.awaitMessages(3)
        _ <- settle()
        later <- socket.messages
      yield
        assert(answer == Result.succeed(7))
        written match
          case Vector(
                HubMessage.Invocation(Some(_), _, _, Vector(stream), _),
                HubMessage.StreamItem(_, HubValue.Int64(1L), _),
                end
              ) =>
            assert(end == endOf(stream, HubConnection.UploadAbandonedText))
          case other => fail(s"The client wrote $other")
        assert(later == written)
    }

  "R153 an interrupt of the caller stops the producer and ends its upload stream with an error" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        released <- Fiber.Promise.init[Unit, Any]
        never <- Fiber.Promise.init[Unit, Any]
        source = oneThen(Sync.ensure(released.completeUnitDiscard)(never.get))
        calling <- Fiber.init(Abort.run[ClientError](connection.invoke(total, 5, source)))
        started <- socket.awaitMessages(2)
        _ <- calling.interrupt
        written <- eventually(socket.messages)(_.exists {
          case HubMessage.Completion(_, Outcome.Error(_), _) => true
          case _ => false
        })
        sourceReleased <- released.done
        open <- connection.openCalls
      yield
        val stream = started
          .collectFirst { case HubMessage.Invocation(_, _, _, Vector(stream), _) => stream }
          .getOrElse(fail("The invocation has no upload stream."))
        assert(written.contains(endOf(stream, HubConnection.UploadAbandonedText)))
        // The source is released before the end of its stream goes out.
        assert(sourceReleased)
        assert(written.count(_.isInstanceOf[HubMessage.StreamItem]) == 1)
        assert(open == 0)
    }

  "R153 a source that fails ends its upload stream with an error that holds nothing of the failure" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        source = oneThen(Sync.defer(throw new IllegalStateException("token-9f2")))
        calling <- Fiber.init(Abort.run[ClientError](connection.invoke(total, 5, source)))
        written <- socket.awaitMessages(3)
        _ <- calling.interrupt
      yield written match
        case Vector(
              HubMessage.Invocation(Some(_), _, _, Vector(stream), _),
              HubMessage.StreamItem(_, HubValue.Int64(1L), _),
              end
            ) =>
          // A clean end would let the hub answer with the sum of a part of the stream.
          assert(end == endOf(stream, HubConnection.UploadSourceFailedText))
        case other => fail(s"The client wrote $other")
    }

  "R140 a call that is interrupted at any moment leaves nothing in the connection" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        // The interrupt comes from another fiber after a number of steps that differs, so it hits
        // the calls at each point between their start and their wait.
        _ <- Async.foreachDiscard(1 to 20000, 32) { round =>
          for
            call <- Fiber.initUnscoped(
              Abort.run[ClientError](
                if round % 2 == 0 then connection.invoke(echo, "open").unit
                else connection.stream(count, 1).run.unit
              )
            )
            _ <- Kyo.foreachDiscard(1 to round % 7)(_ => Sync.defer(()))
            _ <- call.interruptAwait
          yield ()
        }
        left <- connection.openCalls
      yield assert(left == 0)
    }

  "R141 leaving the scope of a connection sends a Close message and ends the WebSocket" in {
    for
      socket <- FakeSocket.accepted
      connection <- Scope.run(connect(socket))
      info <- connection.closed
      written <- socket.messages
      ended <- socket.isEnded
      later <- Abort.run[ClientError](connection.invoke(echo, "late"))
    yield
      assert(info == CloseInfo(CloseCause.Stopped, None, allowReconnect = false))
      assert(written == Vector(Messages.close))
      assert(ended)
      assert(later == Result.fail(ClientError.Disconnected(info)))
  }

  "R141 an interrupted wait for the end of a connection leaves the close information for the next one" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        connection <- connect(socket)
        before <- connection.closeWaits
        waiter <- Fiber.init(connection.closed)
        // The waiter started its wait for the end of the connection when the interrupt comes.
        waiting <- eventually(connection.closeWaits)(_ > before).map(_ > before)
        _ <- waiter.interruptAwait
        _ <- connection.stop
        info <- Abort.run[Throwable](connection.closed)
        later <- Abort.run[ClientError](connection.invoke(echo, "late"))
      yield
        val stopped = CloseInfo(CloseCause.Stopped, None, allowReconnect = false)
        assert(waiting)
        assert(info == Result.succeed(stopped))
        assert(later == Result.fail(ClientError.Disconnected(stopped)))
    }

  "R141 a stop whose Close message is not read ends the WebSocket at the handshake timeout, not before" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          socket <- FakeSocket.accepted
          connection <- connect(socket)
          _ <- socket.stall
          // The keep-alive wait is the first sleeper; the bound on the Close write is the second.
          _ <- control.awaitPendingSleepers(1)
          stop <- Fiber.init(connection.stop)
          _ <- control.awaitPendingSleepers(2)
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- stop.poll
          endedEarly <- socket.isEnded
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- stop.get
          info <- connection.closed
          ended <- socket.isEnded
        yield
          assert(early.isEmpty && !endedEarly)
          assert(info.cause == CloseCause.Stopped)
          assert(ended)
      }
    }

  "R141 a keep-alive time and a server timeout that pass while the Close message waits do not end the WebSocket before it" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          socket <- FakeSocket.accepted
          connection <- connect(
            socket,
            options = ClientOptions(
              keepAliveInterval = Limits.seconds(5),
              serverTimeout = Limits.seconds(10)
            )
          )
          _ <- socket.stall
          _ <- control.awaitPendingSleepers(1)
          stop <- Fiber.init(connection.stop)
          _ <- control.awaitPendingSleepers(2)
          _ <- control.advance(5.seconds, Duration.Zero)
          _ <- settle()
          endedAtPing <- socket.isEnded
          _ <- control.advance(5.seconds, Duration.Zero)
          _ <- settle()
          endedAtTimeout <- socket.isEnded
          _ <- socket.resume
          _ <- stop.get
          info <- connection.closed
          written <- socket.messages
          ended <- socket.isEnded
        yield
          assert(!endedAtPing)
          assert(!endedAtTimeout)
          assert(written == Vector(Messages.close))
          assert(info == CloseInfo(CloseCause.Stopped, None, allowReconnect = false))
          assert(ended)
      }
    }

  "R141 an open call fails when the stop begins, also while the Close message waits" in
    Clock.withTimeControl { _ =>
      Scope.run {
        for
          socket <- FakeSocket.accepted
          connection <- connect(socket)
          call <- Fiber.init(Abort.run[ClientError](connection.invoke(echo, "open")))
          _ <- socket.awaitMessages(1)
          _ <- socket.stall
          stop <- Fiber.init(connection.stop)
          waits <- socket.awaitStalled(1)
          failed <- ends(call)
          outcome <- (if failed then call.get.map(Some(_)) else None): Option[
            Result[ClientError, String]
          ] < Async
          ended <- socket.isEnded
          _ <- socket.resume
          _ <- stop.get
        yield
          val stopped = CloseInfo(CloseCause.Stopped, None, allowReconnect = false)
          assert(waits && !ended)
          assert(outcome == Some(Result.fail(ClientError.Disconnected(stopped))))
      }
    }

  "R141 a client method handler can stop its own connection" in
    Scope.run {
      for
        socket <- FakeSocket.accepted
        self <- Fiber.Promise.init[HubConnection, Any]
        returned <- Fiber.Promise.init[Unit, Any]
        handlers = ClientHandlers.empty.on(note)(_ =>
          self.get.map(_.stop).andThen(returned.completeUnitDiscard)
        )
        connection <- connect(socket, handlers)
        _ <- self.completeDiscard(Result.succeed(connection))
        _ <- socket.push(Messages.post(method("note"), HubValue.Str("stop")))
        _ <- returned.get
        info <- connection.closed
        written <- socket.messages
      yield
        assert(info.cause == CloseCause.Stopped)
        assert(written == Vector(Messages.close))
    }

  "R141 a stop that is interrupted while its Close message waits still ends the connection, at the handshake timeout" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          socket <- FakeSocket.accepted
          connection <- connect(socket)
          _ <- socket.stall
          // The keep-alive wait is the first sleeper; the bound on the Close write is the second.
          _ <- control.awaitPendingSleepers(1)
          stop <- Fiber.init(connection.stop)
          _ <- control.awaitPendingSleepers(2)
          _ <- stop.interruptAwait
          waiter <- Fiber.init(connection.closed)
          _ <- control.advance(14999.millis, Duration.Zero)
          _ <- settle()
          early <- waiter.done
          _ <- control.advance(1.millis, Duration.Zero)
          ended <- ends(waiter)
          info <- (if ended then waiter.get.map(Some(_)) else None): Option[CloseInfo] < Async
          closed <- socket.isEnded
        yield
          assert(!early)
          assert(info == Some(CloseInfo(CloseCause.Stopped, None, allowReconnect = false)))
          assert(closed)
      }
    }

  "R143 a message beyond the size limit ends the connection with that cause, also when the server takes no Close message" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          socket <- FakeSocket.accepted
          connection <- connect(
            socket,
            options = ClientOptions(maxMessageSize = Some(Limits.bytes(128)))
          )
          _ <- socket.stall
          _ <- control.awaitPendingSleepers(1)
          waiter <- Fiber.init(connection.closed)
          _ <- socket.push("x" * 200)
          // The clock moves only once the Close message waits, so its time limit is set.
          waits <- socket.awaitStalled(1)
          _ <- settle()
          early <- waiter.done
          // The Close message of the client waits for a server that does not read. The connection
          // ends at the handshake timeout.
          _ <- control.advance(15.seconds, Duration.Zero)
          ended <- ends(waiter)
          info <- (if ended then waiter.get.map(Some(_)) else None): Option[CloseInfo] < Async
          closed <- socket.isEnded
        yield
          assert(waits)
          assert(!early)
          assert(info.exists(_.cause match
            case CloseCause.ProtocolViolation(text) => text.contains("128")
            case _ => false))
          assert(closed)
      }
    }
end HubConnectionTest
