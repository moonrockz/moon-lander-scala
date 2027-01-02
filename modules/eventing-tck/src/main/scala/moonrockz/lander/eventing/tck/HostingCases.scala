package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.eventing.*
import moonrockz.lander.testkit.must

private[tck] trait HostingCases:
  self: EventingContract =>
  private val app = must(AppName.parse("shop"))
  private val service = must(ServiceName.parse("orders"))
  private def plan(entry: Service[Unit]) =
    ServicePlan.empty[Unit].add(entry).getOrElse(sys.error("duplicate"))

  "J2.4.drain R109 startup reports distinct factory and catch-up faults before readiness" in check {
    for
      pair <- seeded(1)
      error = EventStoreError.StorageError("offline")
      trace <- AtomicRef.init(Vector.empty[StartupFailure])
      runs <- AtomicInt.init(0)
      exits <- Kyo.foreach(Vector(true, false)) { build =>
        val entry = EventServices.projection[Unit, Int](
          service,
          _ => if build then Abort.fail(error) else catchUp(pair)(_ => Abort.fail(error)),
          startup = StartupMode.CatchUpBeforeReady,
          onStartupFailure = e => trace.updateAndGet(_ :+ e).unit
        )
        plan(entry).run(app, ())(_ => ())(_ => runs.incrementAndGet.unit)
      }
      failures <- trace.get
      invoked <- runs.get
    yield
      assert(
        invoked == 0 && exits.forall(
          _.reason == StopReason.StartFailed(Fault.Hook(service, Phase.Start))
        )
      )
      assert(
        failures == Vector(
          StartupFailure.BuildFailed(service, error),
          StartupFailure.CatchUpFailed(service, error)
        )
      )
  }

  "J2.4.drain R109 stop during batch one prevents batch two even before the drain hook runs" in check {
    for
      pair <- seeded(2)
      entered <- gate
      release <- gate
      saved <- gate
      calls <- AtomicRef.init(0)
      run = catchUp(pair)(_ =>
        calls.updateAndGet(_ + 1).andThen(entered.completeUnitDiscard).andThen(release.get)
      )
      entry = EventServices.projection[Unit, Int](
        service,
        _ => run,
        observer = EventingObserver {
          case Telemetry.BatchProcessed(_, n, _) if n.value == 1 => saved.completeUnitDiscard
          case _ => ()
        }
      )
      outcome <- plan(entry).run(app, ()) {
        case HostEvent.Stopping(_) => release.completeUnitDiscard.andThen(saved.get)
        case _ => ()
      }(ctx => entered.get.andThen(ctx.requestStop))
      count <- calls.get
      cp <- pair._2.load(projection)
      first <- position(pair._1, 1)
    yield
      assert(outcome.status == 0 && count == 1)
      assert(cp.isDefined && cp == first)
  }

  "J2.4.drain R109 terminal policy isolates or fails even with prior success selected" in check {
    for
      pair <- seeded(1)
      results <- Kyo.foreach(
        Vector(TerminalFailureMode.StopServiceOnly, TerminalFailureMode.StopHost)
      ) { mode =>
        for
          entered <- gate
          release <- gate
          stopped <- gate
          run = catchUp(pair)(_ =>
            entered.completeUnitDiscard
              .andThen(release.get)
              .andThen(Abort.fail(EventStoreError.CodecError(CodecError.UnknownEventType(kind))))
          )
          entry = EventServices.projection[Unit, Int](
            service,
            _ => run,
            terminal = mode,
            observer = EventingObserver {
              case Telemetry.ProjectionStopped(_, _) => stopped.completeUnitDiscard
              case _ => ()
            }
          )
          result <- plan(entry).run(app, ())(_ => ()) { ctx =>
            ctx
              .exit(must(moonrockz.lander.hosting.ExitCode.from(0)))
              .andThen(entered.get)
              .andThen(release.completeUnitDiscard)
              .andThen(stopped.get)
              .andThen {
                if mode == TerminalFailureMode.StopHost then Async.never else ()
              }
          }
        yield result
      }
    yield
      assert(results.head.status == 0)
      assert(results.last.status == 1 && results.last.faults.contains(Fault.Worker(service)))
  }

  "J2.4.drain R109 stop during initial catch-up applies the host timeout" in check {
    Clock.withTimeControl { time =>
      for
        pair <- seeded(1)
        started <- gate
        stopping <- gate
        control <- Fiber.Promise.init[RunControl, Any]
        released <- gate
        run = catchUp(pair)(_ =>
          Sync.ensure(released.completeUnitDiscard)(
            started.completeUnitDiscard.andThen(Async.never)
          )
        )
        entry = EventServices.projection[Unit, Int](
          service,
          ctx => control.completeDiscard(Result.succeed(ctx.control)).andThen(run),
          startup = StartupMode.CatchUpBeforeReady
        )
        execution <- plan(entry)
          .enclosing(timeout = ms(10))
          .start(app, ()) {
            case HostEvent.Stopping(_) => stopping.completeUnitDiscard
            case _ => ()
          }(_ => Abort.fail(HostedCommandError.Failed()))
        _ <- started.get
        token <- control.get
        _ <- token.stopFromEmbedder()
        _ <- stopping.get
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(10.millis, Duration.Zero)
        outcome <- execution.await
        _ <- released.get
      yield assert(outcome.outcome.faults == Vector(Fault.Timeout(ms(10))))
    }
  }

  "J2.4.drain R106 R109 hosted reactor catches up all pages before ready and drains idle" in check {
    for
      pair <- seeded(2)
      trace <- AtomicRef.init(Vector.empty[String])
      ready <- Fiber.Promise.init[RunningProjection, Any]
      log <- moonrockz.lander.logging.Logger.memory
      entry = EventServices.reactor[Unit, Int, Int](
        service,
        projection,
        pair._1,
        pair._2,
        BatchSize.first,
        Reactor(n => Chunk(n)),
        options = ProjectionOptions(ms(60000), mode = CatchUpMode.SingleBatch),
        startup = StartupMode.CatchUpBeforeReady,
        logger = log,
        started = handle =>
          trace.updateAndGet(_ :+ "ready").andThen(ready.completeDiscard(Result.succeed(handle)))
      ) { (_, _, metadata) =>
        trace.updateAndGet(_ :+ metadata.causationId.fold("missing")(_.value)).unit
      }
      outcome <- plan(entry).run(app, ())(_ => ())(_ => trace.updateAndGet(_ :+ "command").unit)
      seen <- trace.get
      end <- ready.get.map(_.status)
      cp <- pair._2.load(projection)
      last <- position(pair._1, 2)
      events <- log.events
    yield
      assert(outcome.status == 0 && seen == Vector("event-1", "event-2", "ready", "command"))
      assert(end.phase == ProjectionPhase.Stopped(ProjectionEnd.Graceful) && end.processed == 2)
      assert(cp.isDefined && cp == last)
      assert(events.count(_.message == "orders stopped projection shipping") == 1)
      assert(events.forall(_.context.map(_.name).toSet.contains("eventing.service")))
  }

  "J2.4.drain R109 terminal failure during shutdown is recorded before the worker exits" in check {
    for
      pair <- seeded(1)
      results <- Kyo.foreach(
        Vector(TerminalFailureMode.StopServiceOnly, TerminalFailureMode.StopHost)
      ) { mode =>
        for
          entered <- gate
          release <- gate
          run = catchUp(pair)(_ =>
            entered.completeUnitDiscard
              .andThen(release.get)
              .andThen(Abort.fail(EventStoreError.CodecError(CodecError.UnknownEventType(kind))))
          )
          entry = EventServices.projection[Unit, Int](service, _ => run, terminal = mode)
          result <- plan(entry).run(app, ()) {
            case HostEvent.Stopping(_) => release.completeUnitDiscard
            case _ => ()
          }(ctx => entered.get.andThen(ctx.requestStop))
        yield result
      }
    yield
      assert(results.head.status == 0 && results.head.faults.isEmpty)
      assert(results.last.reason == StopReason.Requested)
      assert(results.last.status == 1 && results.last.faults == Vector(Fault.Worker(service)))
  }
end HostingCases
