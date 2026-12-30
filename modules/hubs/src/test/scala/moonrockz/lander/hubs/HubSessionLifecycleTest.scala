package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Contracts, FrameBatch, Limits, Messages, Names}
import moonrockz.lander.testkit.must
import moonrockz.lander.testkit.Waits.{ends, eventually, settle}
import moonrockz.lander.hubs.Pipes.*

/** A connected client is a resource: `onConnected` acquires it and `onDisconnected` releases it
  * (`R119`, `R533`). These tests check the pairing, the order of the release, and who waits for it.
  */
class HubSessionLifecycleTest extends Test[Async]:

  private val workName = Names.method("work")
  private val work = HubMethod.call(workName, Arguments.args0, Codec.unit)
  private val contract = Contracts.serving(Names.hub("lifecycle"), work)
  private val firstCall = Some(Names.invocation("1"))

  private type Signal = Fiber.Promise[Unit, Any]
  private def signal: Signal < Sync = Fiber.Promise.init[Unit, Any]

  /** Wait on a promise that other fibers share. An interrupt of the wait leaves the promise. */
  private def await(shared: Signal): Unit < Async = shared.uninterruptible.map(_.get)

  /** Let the other fibers run for a while, on every target and without a clock. */
  private def yieldOften(turns: Int = 2000): Unit < Async = settle(turns)

  /** Wait until `count` reaches `target`, and return what it is then or after many turns. */
  private def reaches(count: AtomicInt, target: Int): Int < Async =
    eventually(count.get)(_ >= target)

  private def hubOf(
      onWork: HubContext => Unit < Async = _ => (),
      onConnected: HubContext => Unit < Async = _ => (),
      onDisconnected: (HubContext, DisconnectCause) => Unit < Async
  ): Hub =
    must(
      must(Hub.bind(contract).on(work)((ctx, _) => onWork(ctx)))
        .onConnected(onConnected)
        .onDisconnected(onDisconnected)
        .build
    )

  private def call(id: Option[InvocationId]): String =
    HubMessage.Invocation(id, workName, Vector.empty).toFrame.text

  /** Connect, and return after `onConnected` succeeded: an answered call proves it. */
  private def ready(rt: HubRuntime, id: String): FramePipe < Async =
    for
      pipe <- rt.connected(Names.connection(id))
      _ <- pipe.sendChunk(call(Some(Names.invocation("ready"))))
      _ <- pipe.receiveFrame
    yield pipe

  "R119 R533 a close that comes while onConnected runs never loses the onDisconnected of a success" in {
    // The handler asks for the close itself, so the close is always there before the success. The
    // count is the last step of the handler, so a counted handler is one that succeeded.
    val round: (Int, Int) < Async =
      Scope.run {
        for
          pipeRef <- Fiber.Promise.init[FramePipe, Any]
          ups <- AtomicInt.init(0)
          downs <- AtomicInt.init(0)
          hub = hubOf(
            onConnected =
              _ => pipeRef.get.map(_.protocolViolation("stop")).andThen(ups.incrementAndGet.unit),
            onDisconnected = (_, _) => downs.incrementAndGet.unit
          )
          rt <- HubRuntime.start(hub)
          pipe <- rt.connect(Names.connection("c"))
          _ <- pipeRef.completeDiscard(Result.succeed(pipe))
          _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
          _ <- pipe.awaitClosed
          _ <- yieldOften(20)
          up <- ups.get
          down <- downs.get
        yield (up, down)
      }
    Kyo.fill(200)(round).map { rounds =>
      assert(rounds.filter((up, down) => up != down).isEmpty)
      // Some handler reached its last step after its own request, so the case was tried.
      assert(rounds.exists((up, _) => up == 1))
    }
  }

  "R533 a close lets a connect handler that runs finish, and then runs onDisconnected" in
    Scope.run {
      for
        started <- signal
        log <- AtomicRef.init(Vector.empty[String])
        note = (text: String) => log.updateAndGet(_ :+ text).unit
        hub = hubOf(
          // The handler still has many steps to go when the close comes.
          onConnected =
            _ => started.completeUnitDiscard.andThen(yieldOften(500)).andThen(note("connected")),
          onDisconnected = (_, _) => note("disconnected")
        )
        rt <- HubRuntime.start(hub)
        pipe <- rt.connect(Names.connection("c"))
        _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
        _ <- await(started)
        _ <- rt.stop
        seen <- log.get
      yield assert(seen == Vector("connected", "disconnected"))
    }

  "R114 a hub sends no ping for a connection whose client already closed while onConnected runs" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          started <- signal
          finish <- signal
          hub = hubOf(
            onConnected = _ => started.completeUnitDiscard.andThen(await(finish)),
            onDisconnected = (_, _) => ()
          )
          rt <- HubRuntime.start(
            hub,
            HubOptions(keepAliveInterval = Limits.seconds(15), clientTimeout = Limits.seconds(30))
          )
          pipe <- rt.connect(Names.connection("c"))
          // The handshake and the Close message come in one text, so the protocol has ended before
          // the connect handler starts.
          _ <- pipe.sendChunk(
            HandshakeRequest.JsonV1.toFrame.text + FrameBatch.of(Messages.close).text
          )
          _ <- await(started)
          _ <- control.awaitPendingSleepers(1)
          _ <- control.advance(15.seconds, Duration.Zero)
          // The time of a ping has passed. The timer sleeps again, and does not ask for the ping
          // over and over.
          asleep <- Fiber.init(control.awaitPendingSleepers(1)).map(ends(_))
          _ <- finish.completeUnitDiscard
          cause <- pipe.awaitClosed
        yield
          assert(asleep)
          assert(cause == DisconnectCause.ClientClosed(None))
      }
    }

  /** Different times for the two handlers, so a test sees which one a handler got. */
  private val ownTimes = HubOptions(
    onConnectedGrace = Limits.seconds(2),
    onDisconnectedTimeout = Limits.seconds(7)
  )

  /** Stop a runtime while a connect handler waits for something that never comes. The stop has to
    * wait for `limitMillis`, and the handler is then cancelled.
    */
  private def connectHeldFor(limitMillis: Int, options: HubOptions)(using AssertScope) =
    Clock.withTimeControl { control =>
      Scope.run {
        for
          started <- signal
          never <- signal
          released <- AtomicInt.init(0)
          downs <- AtomicInt.init(0)
          hub = hubOf(
            onConnected = _ =>
              Sync.ensure(released.incrementAndGet.unit)(
                started.completeUnitDiscard.andThen(never.get)
              ),
            onDisconnected = (_, _) => downs.incrementAndGet.unit
          )
          rt <- HubRuntime.start(hub, options)
          pipe <- rt.connect(Names.connection("c"))
          _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
          _ <- await(started)
          stop <- Fiber.init(rt.stop)
          _ <- yieldOften()
          _ <- control.advance((limitMillis - 1).millis, Duration.Zero)
          _ <- yieldOften()
          before <- stop.poll
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- stop.get
          ended <- released.get
          down <- downs.get
        yield
          assert(before.isEmpty)
          assert(ended == 1 && down == 0)
      }
    }

  "R533 a connect handler that does not end holds a stop for 5 seconds, and is then cancelled" in
    connectHeldFor(5000, HubOptions.Default)

  "R533 a program sets the time that a running connect handler gets at a close" in
    connectHeldFor(2000, ownTimes)

  "R533 a slow connect handler takes no time from the disconnect handler" in
    Clock.withTimeControl { control =>
      Scope.run {
        for
          started <- signal
          connected <- signal
          leaving <- signal
          gone <- signal
          log <- AtomicRef.init(Vector.empty[String])
          note = (text: String) => log.updateAndGet(_ :+ text).unit
          hub = hubOf(
            onConnected =
              _ => started.completeUnitDiscard.andThen(await(connected)).andThen(note("connected")),
            onDisconnected = (_, _) =>
              leaving.completeUnitDiscard.andThen(await(gone)).andThen(note("disconnected"))
          )
          rt <- HubRuntime.start(hub)
          pipe <- rt.connect(Names.connection("c"))
          _ <- pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text)
          _ <- await(started)
          stop <- Fiber.init(rt.stop)
          _ <- yieldOften()
          _ <- control.advance(4.seconds, Duration.Zero)
          _ <- connected.completeUnitDiscard
          _ <- await(leaving)
          _ <- control.advance(4.seconds, Duration.Zero)
          _ <- yieldOften()
          before <- stop.poll
          _ <- gone.completeUnitDiscard
          _ <- stop.get
          seen <- log.get
        yield
          assert(before.isEmpty)
          assert(seen == Vector("connected", "disconnected"))
      }
    }

  private def endOrder(id: Option[InvocationId]): Vector[String] < Async =
    Scope.run {
      for
        log <- AtomicRef.init(Vector.empty[String])
        note = (text: String) => log.updateAndGet(_ :+ text).unit
        started <- signal
        never <- signal
        busy <- AtomicBoolean.init(false)
        hub = hubOf(
          onWork = _ =>
            busy.getAndSet(true).map {
              case false => ()
              case true =>
                // The handler holds a resource whose release suspends.
                Scope.run {
                  Scope
                    .acquireRelease(note("acquired"))(_ => yieldOften(50).andThen(note("released")))
                    .andThen(started.completeUnitDiscard)
                    .andThen(never.get)
                }
            },
          onDisconnected = (_, _) => note("onDisconnected")
        )
        rt <- HubRuntime.start(hub)
        pipe <- ready(rt, "c")
        _ <- pipe.sendChunk(call(id))
        _ <- await(started)
        _ <- pipe.closeTransport
        _ <- pipe.awaitClosed
        _ <- yieldOften(200)
        seen <- log.get
      yield seen
    }

  "R533 onDisconnected starts after each running handler released what it holds" in {
    for
      invocations <- Kyo.fill(50)(endOrder(firstCall))
      sends <- Kyo.fill(50)(endOrder(None))
    yield
      val expected = Vector("acquired", "released", "onDisconnected")
      assert(invocations.toSet == Set(expected))
      assert(sends.toSet == Set(expected))
  }

  /** A hub whose `onDisconnected` signals its start, waits for a gate, and counts its end. */
  private def gatedHub(entered: Signal, gate: Signal, ended: AtomicInt): Hub =
    hubOf(onDisconnected =
      (_, _) => entered.completeUnitDiscard.andThen(await(gate)).andThen(ended.incrementAndGet.unit)
    )

  "R533 a stop waits for an onDisconnected that another path started" in Scope.run {
    for
      entered <- signal
      gate <- signal
      ended <- AtomicInt.init(0)
      rt <- HubRuntime.start(gatedHub(entered, gate, ended))
      pipe <- ready(rt, "c")
      _ <- pipe.closeTransport
      _ <- await(entered)
      stop <- Fiber.init(rt.stop)
      _ <- yieldOften()
      early <- stop.poll
      _ <- gate.completeUnitDiscard
      _ <- stop.get
      ends <- ended.get
    yield
      assert(early.isEmpty)
      assert(ends == 1)
  }

  "R533 an interrupted stop leaves a session that still ends in full" in Scope.run {
    for
      entered <- signal
      gate <- signal
      ended <- AtomicInt.init(0)
      rt <- HubRuntime.start(gatedHub(entered, gate, ended))
      pipe <- ready(rt, "c")
      stop <- Fiber.init(rt.stop)
      _ <- await(entered)
      _ <- stop.interruptAwait
      _ <- gate.completeUnitDiscard
      _ <- rt.stop
      cause <- Abort.run[Timeout](Async.timeout(5.seconds)(pipe.awaitClosed))
      count <- rt.connectionCount
      ends <- ended.get
    yield
      assert(cause == Result.succeed(DisconnectCause.ServerStopped))
      assert(count == 0)
      assert(ends == 1)
  }

  /** Stop a runtime whose disconnect handler waits for something that never comes. The stop has to
    * return after `limitMillis`, and not before.
    */
  private def disconnectHeldFor(limitMillis: Int, options: HubOptions)(using AssertScope) =
    Clock.withTimeControl { control =>
      Scope.run {
        for
          entered <- signal
          never <- signal
          ended <- AtomicInt.init(0)
          rt <- HubRuntime.start(gatedHub(entered, never, ended), options)
          pipe <- ready(rt, "c")
          stop <- Fiber.init(rt.stop)
          _ <- await(entered)
          _ <- control.advance((limitMillis - 1).millis, Duration.Zero)
          _ <- yieldOften()
          before <- stop.poll
          _ <- control.advance(1.millis, Duration.Zero)
          _ <- stop.get
          cause <- pipe.awaitClosed
          count <- rt.connectionCount
          ends <- ended.get
        yield
          assert(before.isEmpty)
          assert(cause == DisconnectCause.ServerStopped)
          assert(count == 0 && ends == 0)
      }
    }

  "R533 an onDisconnected that does not end holds a stop for five seconds and no longer" in
    disconnectHeldFor(5000, HubOptions.Default)

  "R533 a program sets the time that a disconnect handler has" in
    disconnectHeldFor(7000, ownTimes)

  "R533 a stop runs the onDisconnected of its sessions at the same time" in Scope.run {
    for
      entered <- AtomicInt.init(0)
      all <- signal
      hub = hubOf(onDisconnected =
        (_, _) =>
          entered.incrementAndGet
            .map(n => if n == 3 then all.completeUnitDiscard else ())
            .andThen(await(all))
      )
      rt <- HubRuntime.start(hub)
      _ <- Kyo.foreachDiscard(Vector("a", "b", "c"))(id => ready(rt, id).unit)
      stopped <- Abort.run[Timeout](Async.timeout(4.seconds)(rt.stop))
      count <- rt.connectionCount
      _ <- all.completeUnitDiscard
    yield
      assert(stopped.isSuccess)
      assert(count == 0)
  }

  "R533 a hub method can stop the runtime that runs it" in Scope.run {
    for
      runtime <- Fiber.Promise.init[HubRuntime, Any]
      calls <- AtomicInt.init(0)
      downs <- AtomicInt.init(0)
      hub = hubOf(
        onWork = _ =>
          calls.incrementAndGet.map(n =>
            if n == 1 then () else runtime.uninterruptible.map(_.get).map(_.stop)
          ),
        onDisconnected = (_, _) => downs.incrementAndGet.unit
      )
      rt <- HubRuntime.start(hub)
      _ <- runtime.completeDiscard(Result.succeed(rt))
      pipe <- ready(rt, "c")
      _ <- pipe.sendChunk(call(firstCall))
      cause <- Abort.run[Timeout](Async.timeout(4.seconds)(pipe.awaitClosed))
      down <- downs.get
    yield
      assert(cause == Result.succeed(DisconnectCause.ServerStopped))
      assert(down == 1)
  }

  "R533 the end of the runtime scope ends each session and refuses a later pipe" in {
    for
      downs <- AtomicInt.init(0)
      rt <- Scope.run {
        HubRuntime
          .start(hubOf(onDisconnected = (_, _) => downs.incrementAndGet.unit))
          .map(rt => ready(rt, "c").andThen(rt))
      }
      down <- downs.get
      late <- rt.connect(Names.connection("late"))
      cause <- Abort.run[Timeout](Async.timeout(2.seconds)(late.awaitClosed))
    yield
      assert(down == 1)
      assert(cause == Result.succeed(DisconnectCause.ServerStopped))
  }
  "R533 parallel calls run up to their limit, and a close ends each of them" in Scope.run {
    val limit = 3
    for
      running <- AtomicInt.init(0)
      most <- AtomicInt.init(0)
      full <- signal
      gate <- signal
      down <- Fiber.Promise.init[Int, Any]
      hub = hubOf(
        onWork = _ =>
          Sync.ensure(running.decrementAndGet.unit) {
            for
              now <- running.incrementAndGet
              _ <- most.updateAndGet(_ max now)
              _ <- if now == limit then full.completeUnitDiscard else Kyo.unit
              _ <- await(gate)
            yield ()
          },
        onDisconnected = (_, _) => running.get.map(n => down.completeDiscard(Result.succeed(n)))
      )
      rt <- HubRuntime.start(hub, HubOptions(parallelCalls = Limits.count(limit)))
      pipe <- rt.connected(Names.connection("c"))
      _ <- pipe.sendChunk((1 to 10).map(_ => call(None)).mkString)
      _ <- await(full)
      _ <- yieldOften()
      peak <- most.get
      _ <- pipe.closeTransport
      left <- down.get
    yield
      assert(peak == limit)
      assert(left == 0)
    end for
  }

  "R119 calls that wait for a lane never keep the answers of the client from the calls that run" in
    Scope.run {
      val confirm = ClientCall(Names.method("confirm"), Arguments.args0, Codec.bool)
      val ask = HubMethod.call(Names.method("ask"), Arguments.args0, Codec.bool)
      val asking = must(Contracts.serving(Names.hub("asking"), work, ask).clientCall(confirm))
      val waiting = 1000
      for
        ran <- AtomicInt.init(0)
        hub = must(for
          b1 <- Hub.bind(asking).on(work)((_, _) => ran.incrementAndGet.unit)
          b2 <- b1.on(ask)((ctx, _) =>
            Abort.run[ClientCallError](ctx.clients.caller.invoke(confirm, ())).map(_.isSuccess)
          )
          built <- b2.build
        yield built)
        rt <- HubRuntime.start(hub, HubOptions(parallelCalls = Limits.count(2)))
        pipe <- rt.connected(Names.connection("c"))
        _ <- pipe.send(
          Messages.invoke(Names.invocation("1"), ask.name),
          Messages.invoke(Names.invocation("2"), ask.name)
        )
        asked <- Kyo.fill(2)(pipe.message)
        // Both lanes wait for the client now, and many more calls arrive before its answers.
        _ <- pipe.sendChunk(call(None) * waiting)
        _ <- pipe.send(asked.collect { case HubMessage.Invocation(Some(id), _, _, _, _) =>
          Messages.result(id, HubValue.Bool(true))
        }*)
        answers <- Abort.run[Timeout](
          Async.timeout(5.seconds)(Kyo.fill(2)(pipe.message))
        )
        runs <- reaches(ran, waiting)
      yield
        assert(asked.size == 2)
        assert(answers.map(_.size) == Result.succeed(2))
        assert(runs == waiting)
      end for
    }

  "R119 a burst of more calls than can wait loses none" in
    Scope.run {
      val burst = 3000
      for
        ran <- AtomicInt.init(0)
        gate <- signal
        all <- signal
        rt <- HubRuntime.start(
          hubOf(
            onWork = _ =>
              await(gate).andThen(ran.incrementAndGet).map { count =>
                if count == burst then all.completeUnitDiscard else ()
              },
            onDisconnected = (_, _) => ()
          )
        )
        pipe <- rt.connected(Names.connection("c"))
        _ <- pipe.sendChunk(call(None) * burst)
        // The first call holds the only lane while the others fill the queue.
        _ <- yieldOften(5000)
        before <- ran.get
        _ <- gate.completeUnitDiscard
        // The last call gives the signal, so a slow machine only makes the wait longer. The time
        // limit ends the test when a call is lost.
        finished <- Abort.run[Timeout](Async.timeout(30.seconds)(await(all)))
        after <- ran.get
      yield
        assert(before == 0)
        assert(finished.isSuccess)
        assert(after == burst)
      end for
    }

  "R533 a session outlives the scope and the fiber that connected it, and ends with the runtime" in
    Scope.run {
      for
        causes <- AtomicRef.init(Vector.empty[DisconnectCause])
        rt <- HubRuntime.start(
          hubOf(onDisconnected = (_, cause) => causes.updateAndGet(_ :+ cause).unit)
        )
        pipe <- Scope.run(Fiber.init(ready(rt, "c")).map(_.get))
        _ <- yieldOften()
        early <- causes.get
        _ <- pipe.sendChunk(call(firstCall))
        answer <- Abort.run[Timeout](Async.timeout(4.seconds)(pipe.receiveFrame))
        stopped <- Abort.run[Timeout](Async.timeout(4.seconds)(rt.stop))
        late <- causes.get
      yield
        assert(early.isEmpty)
        assert(answer.exists(_.isDefined))
        assert(stopped.isSuccess)
        assert(late == Vector(DisconnectCause.ServerStopped))
    }

  "R533 an interrupted connect leaves no reserved connection ID after a stop" in Scope.run {
    val id = Names.connection("c")
    for
      rt <- HubRuntime.start(hubOf(onDisconnected = (_, _) => ()))
      _ <- Kyo.foreachDiscard(1 to 200)(_ =>
        Fiber.init(rt.connect(id)).map(_.interruptAwait).andThen(rt.stop)
      )
      pipe <- ready(rt, "c")
      count <- rt.connectionCount
      _ <- pipe.closeTransport
      cause <- pipe.awaitClosed
    yield
      assert(count == 1)
      assert(cause == DisconnectCause.ClientClosed(None))
  }
end HubSessionLifecycleTest
