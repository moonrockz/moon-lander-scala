package moonrockz.lander.hosting.tck

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.{must, Waits}
import scala.util.control.NonFatal

/** Each scenario of the pinned `enclosing-host-controls` specification that needs no process and no
  * log session, with its source name and the values of its source fixture.
  */
abstract class EnclosingParityContract extends Test[Async]:
  def runner(plan: ServicePlan[Unit], timeout: TimeLimit): Enclosing[Unit]

  /** Run `turn` later, in a thread or a JavaScript turn that has no Kyo task. */
  def foreign(turn: () => Unit): Unit

  private val app = must(AppName.parse("embedded"))
  private def code(n: Int) = must(ExitCode.from(n))
  private def never: Unit < Async = Fiber.never.map(_.get)
  private type Trace = AtomicRef[Vector[String]]
  private def note(t: Trace, s: String): Unit < Sync = t.updateAndGet(_ :+ s).unit
  private def plan(entries: Service[Unit]*): Enclosing[Unit] =
    runner(
      entries.foldLeft(ServicePlan.empty[Unit])((p, s) =>
        p.add(s).getOrElse(sys.error("duplicate"))
      ),
      Shutdown.default
    )
  private def service(id: String, hooks: (Phase, Hook[Unit])*) =
    Service[Unit](must(ServiceName.parse(id)), hooks.toMap)
  private def reader(flag: AtomicRef[Option[SignalKind]]): SignalProbe = new SignalProbe:
    def read = flag.get

  /** Each signal comes from one read only. The next read finds none. */
  private def consumer(flag: AtomicRef[Option[SignalKind]]): SignalProbe = new SignalProbe:
    def read = flag.getAndSet(None)

  /** The service of the pinned embedder test: each hook but `stopping` writes its name. */
  private def recorded(id: String, t: Trace, reasons: AtomicRef[Vector[Option[StopReason]]]) =
    service(
      id,
      Phase.Start -> (_ => note(t, s"$id.start")),
      Phase.Stopping -> (ctx =>
        note(t, s"$id.stopping").andThen(ctx.reason).map(r => reasons.updateAndGet(_ :+ r).unit)
      ),
      Phase.Stop -> (_ => note(t, s"$id.stop")),
      Phase.Stopped -> (_ => note(t, s"$id.stopped"))
    )

  private val cleanup =
    Vector("b.stopping", "a.stopping", "b.stop", "a.stop", "b.stopped", "a.stopped")

  /** An owner closes a waiting command, and then asks two more times. */
  private def embedded(first: Option[ExitCode], release: Trace => Unit < Async) =
    Scope.run {
      for
        t <- AtomicRef.init(Vector.empty[String])
        reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
        captured <- Fiber.Promise.init[RunControl, Any]
        waiting <- Fiber.Promise.init[Unit, Any]
        owner = service(
          "owner",
          Phase.Start -> (ctx => captured.completeDiscard(Result.succeed(ctx.control)))
        )
        child <- plan(recorded("a", t, reasons), recorded("b", t, reasons), owner)
          .start(app, ())(_ => ()) { _ =>
            Scope.ensure(release(t)).andThen(waiting.completeUnitDiscard).andThen(never)
          }
        control <- captured.get
        _ <- waiting.get
        _ <- control.stopFromEmbedder(first)
        _ <- control.requestStop(Some(code(9)))
        _ <- control.stopFromEmbedder()
        result <- child.await
        trace <- t.get
        seen <- reasons.get
      yield (result, trace, seen)
    }

  "R360 Public embedder stop" - {
    "Embedder stops an active command" in
      embedded(None, note(_, "command.defer")).map { (result, trace, reasons) =>
        assert(result.outcome.reason == StopReason.Embedder && result.selected.value == 0)
        assert(result.outcome.faults.isEmpty)
        assert(reasons == Vector.fill(2)(Some(StopReason.Embedder)))
        assert(trace == Vector("a.start", "b.start", "command.defer") ++ cleanup)
      }

    "Explicit embedder exit code" in
      embedded(Some(code(7)), note(_, "command.defer")).map { (result, trace, reasons) =>
        assert(result.outcome.reason == StopReason.Embedder && result.selected.value == 7)
        assert(result.outcome.faults.isEmpty)
        assert(reasons == Vector.fill(2)(Some(StopReason.Embedder)))
        assert(trace == Vector("a.start", "b.start", "command.defer") ++ cleanup)
      }

    "First reason remains authoritative" in {
      for
        t <- AtomicRef.init(Vector.empty[String])
        reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
        requested <- plan().run(app, ())(_ => ())(ctx =>
          ctx.control.requestStop().andThen(ctx.control.stopFromEmbedder())
        )
        owner = service("owner", Phase.Stopping -> (_.control.stopFromEmbedder()))
        failed <- plan(recorded("a", t, reasons), recorded("b", t, reasons), owner)
          .run(app, ())(_ => ())(_ => Abort.fail(HostedCommandError.Failed()))
        trace <- t.get
        seen <- reasons.get
      yield
        assert(requested.outcome.reason == StopReason.Requested && requested.selected.value == 0)
        val failure = StopReason.Failed(Fault.Command())
        assert(failed.outcome.reason == failure && failed.selected.value == 1)
        assert(failed.outcome.faults == Vector(Fault.Command()))
        assert(seen == Vector.fill(2)(Some(failure)))
        assert(trace == Vector("a.start", "b.start") ++ cleanup)
    }
  }

  "R361 Embedder shutdown cleanup" - {
    "Reverse-order cleanup" in
      embedded(
        None,
        t => note(t, "defer begins").andThen(Waits.settle()).andThen(note(t, "defer ends"))
      ).map { (result, trace, _) =>
        assert(result.outcome.signal.isEmpty)
        assert(trace == Vector("a.start", "b.start", "defer begins", "defer ends") ++ cleanup)
      }
  }

  "R362 Public typed signal read" - {
    "Read an enclosing flag" in {
      for
        flag <- AtomicRef.init(Option.empty[SignalKind])
        probe = reader(flag)
        idle <- probe.read
        _ <- flag.set(Some(SignalKind.Terminate))
        first <- probe.read
        _ <- flag.set(Some(SignalKind.Interrupt))
        second <- probe.read
      yield assert(
        (idle, first, second) ==
          (None, Some(SignalKind.Terminate), Some(SignalKind.Interrupt))
      )
    }
  }

  /** A command that only polls, with no point where another fiber can run. The stop interrupts it
    * between two steps, so one step publishes the signal, polls and says that the loop ended.
    */
  private def polling(kind: SignalKind) =
    for
      t <- AtomicRef.init(Vector.empty[String])
      reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
      flag <- AtomicRef.init(Option.empty[SignalKind])
      polled <- Fiber.Promise.init[Unit, Any]
      result <- plan(recorded("a", t, reasons), recorded("b", t, reasons))
        .run(app, (), SignalSource.External(reader(flag)))(_ => ()) { ctx =>
          note(t, "ready")
            .andThen(Sync.defer {
              val token = ctx.control.token
              Callbacks.evaluate(flag.set(Some(kind)))
              while !token.stopRequestedNow() do ()
              import kyo.AllowUnsafe.embrace.danger
              polled.unsafe.completeUnitDiscard()
            })
        }
      _ <- polled.get
      trace <- t.get
      seen <- reasons.get
    yield (result, trace, seen)

  "R363 External console reader" -
    List(
      "Synchronous worker cancellation" -> SignalKind.Interrupt,
      "Parent termination signal" -> SignalKind.Terminate,
      "A parent that publishes Quit (pinned test)" -> SignalKind.Quit
    ).foreach { (scenario, kind) =>
      scenario in polling(kind).map { (result, trace, reasons) =>
        assert(result.outcome.reason == StopReason.Signal(kind))
        assert(result.selected.value == 0 && result.outcome.faults.isEmpty)
        assert(result.outcome.signal.contains(kind))
        assert(reasons == Vector.fill(2)(Some(StopReason.Signal(kind))))
        assert(trace == Vector("a.start", "b.start", "ready") ++ cleanup)
      }
    }

  "R650 Checks that synchronous code can poll" - {
    "Embedder probe" in {
      for
        t <- AtomicRef.init(Vector.empty[String])
        reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
        flag <- AtomicRef.init(Option.empty[SignalKind])
        seen <- AtomicRef.init(Vector.empty[Boolean])
        look = (ctx: RunContext[Unit]) =>
          Callbacks.evaluate(ctx.cancelled.map(now => seen.updateAndGet(_ :+ now)).unit)
        result <- plan(recorded("a", t, reasons))
          .run(app, (), SignalSource.External(reader(flag)))(_ => ())(ctx =>
            // One step, because the host can interrupt the command after the signal.
            Sync.defer {
              look(ctx)
              Callbacks.evaluate(flag.set(Some(SignalKind.Terminate)))
              look(ctx)
            }
          )
        trace <- t.get
        polled <- seen.get
      yield
        assert(polled == Vector(false, true))
        assert(trace == Vector("a.start", "a.stopping", "a.stop", "a.stopped"))
        assert(result.outcome.reason == StopReason.Signal(SignalKind.Terminate))
    }

    "Command stops the host" in {
      for
        t <- AtomicRef.init(Vector.empty[String])
        reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
        result <- plan(recorded("a", t, reasons)).run(app, ())(_ => ())(_.requestStop)
        trace <- t.get
      yield
        assert(trace == Vector("a.start", "a.stopping", "a.stop", "a.stopped"))
        assert(result.outcome.reason == StopReason.Requested && result.selected.value == 0)
    }
  }

  "R364 Explicit signal ownership" - {
    "Repeated external reads" in {
      val many: Hook[Unit] = ctx => Kyo.foreachDiscard(1 to 100)(_ => ctx.stopRequested.unit)
      for
        t <- AtomicRef.init(Vector.empty[String])
        reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
        flag <- AtomicRef.init(Option.empty[SignalKind])
        poll = service("poll", Phase.Stopping -> many, Phase.Stop -> many, Phase.Stopped -> many)
        result <- plan(recorded("a", t, reasons), recorded("b", t, reasons), poll)
          .run(app, (), SignalSource.External(reader(flag)))(_ => ())(ctx =>
            flag.set(Some(SignalKind.Interrupt)).andThen(many(ctx))
          )
        trace <- t.get
      yield
        assert(result.outcome.reason == StopReason.Signal(SignalKind.Interrupt))
        assert(result.selected.value == 0 && result.outcome.faults.isEmpty)
        assert(trace == Vector("a.start", "b.start") ++ cleanup)
    }
  }

  "R365 Per-run signal retention" - {
    "Consumed signal stays authoritative" in {
      for
        flag <- AtomicRef.init(Option(SignalKind.Interrupt))
        probe = consumer(flag)
        entries <- AtomicRef.init(Vector.empty[(Option[SignalKind], Int)])
        reporting = Reporting(finalizeRun =
          c => probe.read.map(now => entries.updateAndGet(_ :+ (now, c.value))).map(_ => c)
        )
        result <- plan().run(app, (), SignalSource.External(probe), reporting)(_ => ())(_ => never)
        seen <- entries.get
      yield
        assert(result.outcome.reason == StopReason.Signal(SignalKind.Interrupt))
        assert(result.outcome.signal.contains(SignalKind.Interrupt))
        assert(seen == Vector((None, 0)) && result.selected.value == 0)
    }

    "Each run keeps its own first signal (pinned test)" in Scope.run {
      for
        flag <- AtomicRef.init(Option.empty[SignalKind])
        start = Fiber.Promise
          .init[RunControl, Any]
          .map(captured =>
            plan()
              .start(app, (), SignalSource.External(reader(flag)))(_ => ())(ctx =>
                captured.completeDiscard(Result.succeed(ctx.control)).andThen(never)
              )
              .map(child => captured.get.map(control => (child, control)))
          )
        (one, first) <- start
        idle <- first.reason
        _ <- flag.set(Some(SignalKind.Interrupt))
        a <- one.await
        _ <- flag.set(None)
        empty <- first.reason
        (two, second) <- start
        fresh <- second.reason
        _ <- flag.set(Some(SignalKind.Terminate))
        b <- two.await
        changed <- first.reason
      yield
        val interrupt = Some(StopReason.Signal(SignalKind.Interrupt))
        assert((idle, empty, changed) == (None, interrupt, interrupt) && a.selected.value == 0)
        assert(a.outcome.reason == StopReason.Signal(SignalKind.Interrupt))
        assert(fresh.isEmpty && b.selected.value == 0)
        assert(b.outcome.reason == StopReason.Signal(SignalKind.Terminate))
    }
  }

  "R366 Console finalization with external signals" - {
    "Finalizer after worker stop" in
      Kyo.foreachDiscard(List(SignalKind.Interrupt, SignalKind.Terminate)) { kind =>
        for
          t <- AtomicRef.init(Vector.empty[String])
          reasons <- AtomicRef.init(Vector.empty[Option[StopReason]])
          flag <- AtomicRef.init(Option.empty[SignalKind])
          reporting = Reporting(finalizeRun =
            selected =>
              for
                _ <- note(t, s"finalizer begins ${selected.value}")
                _ <- Waits.settle()
                _ <- note(t, "drained")
              yield code(7)
          )
          result <- plan(recorded("a", t, reasons), recorded("b", t, reasons))
            .run(app, (), SignalSource.External(consumer(flag)), reporting)(_ => ())(_ =>
              flag.set(Some(kind)).andThen(never)
            )
          trace <- t.get
        yield
          assert(result.outcome.reason == StopReason.Signal(kind))
          assert(result.selected.value == 7)
          assert(
            trace == Vector("a.start", "b.start") ++ cleanup ++
              Vector("finalizer begins 0", "drained")
          )
      }

    "A finalizer gets the selected code and gives the final one (pinned test)" in
      Kyo
        .foreach(
          List[(Int, Finalize, Int)](
            (2, _ => code(7), 7),
            (4, c => c, 4),
            (0, _ => Abort.fail(ReportingError.Failed), 1),
            (2, _ => sys.error("drain failed"), 2)
          )
        ) { (status, finalizer, expected) =>
          for
            seen <- AtomicRef.init(Vector.empty[Int])
            reporting = Reporting(finalizeRun =
              c => seen.updateAndGet(_ :+ c.value).andThen(finalizer(c))
            )
            result <- plan().run(app, (), reporting = reporting)(_ => ())(_.exit(code(status)))
            entries <- seen.get
          yield (entries, result.selected.value) == (Vector(status), expected)
        }
        .map(rows => assert(rows == Chunk.fill(4)(true)))
  }

  /** What the three public views say, read in one step. */
  private def views(ctx: RunContext[Unit]): List[Boolean] =
    List(
      ctx.stopRequestedNow(),
      ctx.control.stopRequestedNow(),
      ctx.control.token.stopRequestedNow()
    )

  /** Run a command that waits while a foreign turn does `body`. The stop hook waits for that turn,
    * so the run cannot end in the middle of it. A stop interrupts the command, and a plain wait
    * would pass the interrupt on to `done` before the turn completes it.
    */
  private def called[A](source: SignalSource = SignalSource.Quiet)(
      body: RunContext[Unit] => A
  ): (RunResult, A) < Async =
    for
      done <- Fiber.Promise.init[A, Any]
      hold = service("hold", Phase.Stopping -> (_ => done.get.unit))
      result <- plan(hold).run(app, (), source)(_ => ()) { ctx =>
        Sync
          .defer(foreign { () =>
            import kyo.AllowUnsafe.embrace.danger
            val answer =
              try Result.succeed(body(ctx))
              catch case NonFatal(error) => Result.panic(error)
            Sync.Unsafe.evalOrThrow(done.completeDiscard(answer.map(a => a: A < Any)))
          })
          .andThen(done.uninterruptible.map(_.get))
          .unit
      }
      answer <- done.get
    yield (result, answer)

  "R368 Foreign callbacks poll the shared stop request" - {
    "A real JS callback reads an idle lifetime" in
      called()(views).map { (result, seen) =>
        assert(seen == List(false, false, false))
        assert(result.outcome.reason == StopReason.Completed && result.selected.value == 0)
      }

    "A foreign callback reads a retained request" in
      called() { ctx =>
        ctx.control.callbacks.requestStop(Some(code(7)))
        views(ctx)
      }.map { (result, seen) =>
        assert(seen == List(true, true, true))
        assert(result.outcome.reason == StopReason.Requested && result.selected.value == 7)
        assert(result.outcome.faults.isEmpty)
      }

    "A callback polls a parent signal without yielding" in {
      val signal = new java.util.concurrent.atomic.AtomicReference(Option.empty[SignalKind])
      val probe = new SignalProbe:
        def read = Sync.defer(signal.get)
      called(SignalSource.External(probe)) { ctx =>
        signal.set(Some(SignalKind.Terminate))
        views(ctx)
      }.map { (result, seen) =>
        assert(seen == List(true, true, true))
        assert(result.outcome.reason == StopReason.Signal(SignalKind.Terminate))
        assert(result.selected.value == 0 && result.outcome.faults.isEmpty)
      }
    }

    "A later signal preserves the first reason" in {
      val signal = new java.util.concurrent.atomic.AtomicReference(Option.empty[SignalKind])
      val probe = new SignalProbe:
        def read = Sync.defer(signal.get)
      called(SignalSource.External(probe)) { ctx =>
        ctx.control.callbacks.requestStop(Some(code(7)))
        val before = ctx.stopRequestedNow()
        signal.set(Some(SignalKind.Interrupt))
        before :: views(ctx)
      }.map { (result, seen) =>
        assert(seen == List(true, true, true, true))
        assert(result.outcome.reason == StopReason.Requested && result.selected.value == 7)
        assert(result.outcome.signal.contains(SignalKind.Interrupt))
        assert(result.outcome.application.map(_.value).contains(7))
        assert(result.outcome.faults.isEmpty)
      }
    }

    "An embedded caller uses the same check" in {
      val seen = new java.util.concurrent.atomic.AtomicReference(List.empty[List[Boolean]])
      plan()
        .run(app, ())(_ => ())(ctx =>
          Sync.defer {
            val idle = views(ctx)
            ctx.control.callbacks.requestStop(Some(code(7)))
            seen.set(List(idle, views(ctx)))
          }
        )
        .map { result =>
          assert(seen.get == List(List(false, false, false), List(true, true, true)))
          assert(result.outcome.reason == StopReason.Requested && result.selected.value == 7)
        }
    }

    "Task cancellation remains distinct" in {
      val seen = new java.util.concurrent.atomic.AtomicReference(List.empty[Boolean])
      plan()
        .run(app, ())(_ => ()) { ctx =>
          Scope.run {
            for
              ready <- Fiber.Promise.init[Unit, Any]
              // The finalizer gets the reason that ended its own task.
              task <- Fiber.init(
                Sync.ensure[Unit, Any, Async](cause =>
                  Sync.defer(seen.set(cause.isDefined :: views(ctx)))
                )(ready.completeUnitDiscard.andThen(never))
              )
              _ <- ready.get
              _ <- task.interruptAwait
              _ <- task.getResult
            yield ()
          }.unit
        }
        .map { result =>
          // The task was cancelled, and no view of the run says so.
          assert(seen.get == List(true, false, false, false))
          assert(result.outcome.reason == StopReason.Completed)
        }
    }
  }
end EnclosingParityContract
