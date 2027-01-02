package moonrockz.lander.eventing.tck

import kyo.*
import kyo.test.*
import moonrockz.eventing.*
import moonrockz.lander.core.AppName
import moonrockz.lander.eventing.*
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Level, LogEvent, Logger}
import moonrockz.lander.testkit.LongFor.*
import moonrockz.lander.testkit.Waits.{eventually, settle}
import moonrockz.lander.testkit.must

/** The hosted services: R671 and R673 to R676. */
private[tck] trait HostCases:
  self: EventingContract =>
  private val shop = must(AppName.parse("shop"))
  private val worker = must(ServiceName.parse("orders"))
  private val offline = EventStoreError.StorageError("s3cret")
  private val graceful = ProjectionPhase.Stopped(ProjectionEnd.Graceful)
  private val storage = ProjectionEnd.Failed(StoreErrorKind.StorageError)
  private def host(entry: Service[Unit]) = must(ServicePlan.empty[Unit].add(entry))
  private def handles = Fiber.Promise.init[RunningProjection, Any]
  private def give(to: Fiber.Promise[RunningProjection, Any])(handle: RunningProjection) =
    to.completeDiscard(Result.succeed(handle))
  private def slow(failure: FailurePolicy = retry(60_000)) =
    ProjectionOptions(ms(60_000), CatchUpMode.SingleBatch, failure)
  private def retry(millis: Int) = FailurePolicy.RetryForever(BackoffPolicy.fixed(ms(millis)))
  private def limited(n: Int) =
    FailurePolicy.StopAfter(must(FailureLimit.of(n)), BackoffPolicy.fixed(ms(10)))
  private def place(store: EventStore, id: String, on: StreamId = stream) =
    store.append(
      on,
      ExpectedVersion.Any,
      Chunk(must(codec.encode(1)).toProposedEvent(must(EventId.parse(id))))
    )

  "@j217.host R671 Scope outlives start hook and releases workers on exit" in check {
    for
      pair <- seeded(1)
      handle <- handles
      seen <- Channel.init[String](4)
      entry = EventServices.projection[Unit, Int](
        worker,
        _ =>
          catchUp(pair)(rows =>
            Abort.run[Closed](Kyo.foreachDiscard(rows)(r => seen.put(r.eventId.value))).unit
          ),
        options = slow(),
        started = give(handle)
      )
      outcome <- host(entry).run(shop, ())(_ => ()) { _ =>
        Abort
          .run[Any](
            for
              _ <- seen.take
              _ <- place(pair._1, "late")
              running <- handle.get
              _ <- running.wake
              _ <- seen.take.map(id => assert(id == "late"))
            yield ()
          )
          .map(_.foldError(identity, e => fail(e.toString)))
      }
      status <- handle.get.map(_.status)
    yield assert(outcome.status == 0 && status.phase == graceful && status.processed == 2)
  }

  "@j217.host R673 Background startup and coalesced wake signals" in check {
    Clock.withTimeControl { _ =>
      for
        pair <- seeded(3)
        handle <- handles
        entered <- gate
        release <- gate
        passes <- AtomicInt.init(0)
        entry = EventServices.projection[Unit, Int](
          worker,
          _ =>
            catchUp(pair)(_ =>
              passes.incrementAndGet.map(n =>
                if n == 1 then entered.completeUnitDiscard.andThen(release.get) else ()
              )
            ),
          options = slow(),
          started = give(handle)
        )
        start <- Clock.now
        counts <- AtomicRef.init(Vector.empty[Int])
        // Wait for pass `n`, then let an extra one show itself. An extra pass that is very late is
        // not seen, so this case can miss a fault and cannot report one that is not there.
        note = (n: Int) =>
          eventually(passes.get)(_ >= n)
            .andThen(settle())
            .andThen(passes.get)
            .map(seen => counts.updateAndGet(_ :+ seen).unit)
        // The command runs although the first batch did not end, so the start hook returned.
        outcome <- host(entry).run(shop, ())(_ => ()) { _ =>
          for
            _ <- entered.get
            running <- handle.get
            _ <- Kyo.foreachDiscard(1 to 5)(_ => running.wake)
            _ <- note(1)
            _ <- release.completeUnitDiscard
            _ <- note(2)
            _ <- running.wake
            _ <- note(3)
          yield ()
        }
        end <- Clock.now
        seen <- counts.get
      yield
        assert(seen == Vector(1, 2, 3), s"passes: $seen")
        assert(outcome.status == 0 && start == end)
    }
  }

  /** Run a service whose start must fail, and give what the caller was told. */
  private def refused(make: (StartupFailure => Unit < Sync) => Service[Unit])(using
      AssertScope
  ) =
    for
      told <- AtomicRef.init(Vector.empty[StartupFailure])
      runs <- AtomicInt.init(0)
      outcome <- host(make(e => told.updateAndGet(_ :+ e).unit)).run(shop, ())(_ => ())(_ =>
        runs.incrementAndGet.unit
      )
      failures <- told.get
      invoked <- runs.get
    yield
      assert(invoked == 0 && outcome.status == 1)
      assert(outcome.reason == StopReason.StartFailed(Fault.Hook(worker, Phase.Start)))
      failures

  "@j217.host R673 Startup catch-up before host ready" in check {
    for
      pair <- seeded(3)
      first <- AtomicRef.init(Absent: Maybe[ProjectionStatus])
      entry = EventServices.projection[Unit, Int](
        worker,
        _ => catchUp(pair)(_ => ()),
        options = slow(),
        startup = StartupMode.CatchUpBeforeReady,
        started = _.status.map(s => first.set(Present(s)))
      )
      outcome <- host(entry).run(shop, ())(_ => ())(_ => ())
      status <- first.get
      last <- position(pair._1, 3)
      failures <- refused(tell =>
        EventServices.projection[Unit, Int](
          worker,
          _ => catchUp((pair._1, NoCheckpoints))(_ => ()),
          startup = StartupMode.CatchUpBeforeReady,
          onStartupFailure = tell
        )
      )
    yield
      assert(outcome.status == 0)
      assert(last.isDefined && status.exists(s => s.processed == 3 && s.lastPosition == last))
      assert(failures == Vector(StartupFailure.CatchUpFailed(worker, offline)))
  }

  private object NoCheckpoints extends CheckpointStore:
    def load(name: ProjectionName) = Abort.fail(offline)
    def save(name: ProjectionName, position: GlobalPosition) = Abort.fail(offline)

  "@j217.host R673 Runner factory failure aborts service start" in check {
    refused(tell =>
      EventServices.projection[Unit, Int](
        worker,
        _ => Abort.fail(offline),
        onStartupFailure = tell
      )
    ).map(failures => assert(failures == Vector(StartupFailure.BuildFailed(worker, offline))))
  }

  "@j217.host R674 Idle worker exits immediately on stop" in check {
    Clock.withTimeControl { time =>
      def run(handler: Unit < (Async & Abort[EventStoreError])) =
        for
          pair <- seeded(1)
          handle <- handles
          entry = EventServices.projection[Unit, Int](
            worker,
            _ => catchUp(pair)(_ => handler),
            options = slow(),
            started = give(handle)
          )
          start <- Clock.now
          outcome <- host(entry).run(shop, ())(_ => ())(_ => time.awaitPendingSleepers(1))
          end <- Clock.now
          status <- handle.get.map(_.status)
        yield assert(outcome.status == 0 && status.phase == graceful && start == end)
      run(()).andThen(run(Abort.fail(offline)))
    }
  }

  "@j217.host R674 In-flight batch drains and saves checkpoint" in check {
    for
      pair <- seeded(3)
      entered <- gate
      release <- gate
      calls <- AtomicInt.init(0)
      entry = EventServices.projection[Unit, Int](
        worker,
        _ =>
          catchUp(pair)(_ =>
            calls.incrementAndGet.andThen(entered.completeUnitDiscard).andThen(release.get)
          )
      )
      outcome <- host(entry).run(shop, ()) {
        case HostEvent.Stopping(_) => release.completeUnitDiscard
        case _ => ()
      }(ctx => entered.get.andThen(ctx.requestStop))
      count <- calls.get
      cp <- pair._2.load(projection)
      first <- position(pair._1, 1)
    yield
      assert(outcome.faults.isEmpty && outcome.status == 0)
      assert(count == 1 && cp.isDefined && cp == first)
  }

  /** Run a worker that reaches its limit of two failures on a virtual clock. */
  private def terminal(mode: TerminalFailureMode) =
    Clock.withTimeControl { time =>
      for
        pair <- seeded(1)
        trace <- trace
        log <- Logger.memory
        handle <- handles
        stopped <- gate
        entry = EventServices.projection[Unit, Int](
          worker,
          _ => catchUp(pair)(_ => Abort.fail(offline)),
          options = slow(limited(2)),
          terminal = mode,
          observer = trace.observer {
            case Telemetry.ProjectionStopped(_, _) => stopped.completeUnitDiscard
            case _ => ()
          },
          logger = log,
          started = give(handle)
        )
        phase <- AtomicRef.init(Absent: Maybe[ProjectionPhase])
        outcome <- host(entry).run(shop, ())(_ => ()) { _ =>
          for
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(10.millis, Duration.Zero)
            _ <- stopped.get
            status <- handle.get.map(_.status)
            _ <- phase.set(Present(status.phase))
            _ <- if mode == TerminalFailureMode.StopHost then Async.never else Kyo.unit
          yield ()
        }
        seen <- phase.get
        ends <- trace.ends
        events <- log.events
      yield (outcome, seen, ends, Chunk.from(events))
    }

  "@j217.host R675 Terminal failure stops host under StopHost" in check {
    terminal(TerminalFailureMode.StopHost).map { (outcome, _, ends, events) =>
      assert(outcome.status == 1 && outcome.faults == Vector(Fault.Worker(worker)))
      assert(ends == Vector(storage))
      assert(events.count(_.level == Level.Error) == 1)
    }
  }

  "@j217.host R675 Terminal failure isolates worker under StopServiceOnly" in check {
    terminal(TerminalFailureMode.StopServiceOnly).map { (outcome, phase, ends, _) =>
      assert(outcome.status == 0 && outcome.faults.isEmpty)
      assert(phase == Present(ProjectionPhase.Stopped(storage)) && ends == Vector(storage))
    }
  }

  "@j217.host R675 A first catch-up that fails after the host began to stop" in check {
    def run(mode: TerminalFailureMode) =
      for
        pair <- seeded(1)
        trace <- trace
        told <- AtomicRef.init(Vector.empty[StartupFailure])
        log <- Logger.memory
        stopping <- gate
        entry = EventServices.projection[Unit, Int](
          worker,
          ctx =>
            catchUp(pair)(_ =>
              Abort
                .run[Any](ctx.control.stopFromEmbedder())
                .andThen(stopping.get)
                .andThen(Abort.fail(EventStoreError.CodecError(CodecError.UnknownEventType(kind))))
            ),
          startup = StartupMode.CatchUpBeforeReady,
          terminal = mode,
          observer = trace.observer(),
          logger = log,
          onStartupFailure = e => told.updateAndGet(_ :+ e).unit
        )
        outcome <- host(entry).run(shop, ()) {
          // The host comes here only after the start hook ended.
          case HostEvent.Stopping(_) => stopping.completeUnitDiscard
          case _ => ()
        }(_ => ())
        ends <- trace.ends
        failures <- told.get
        records <- log.events
      yield (outcome, ends, failures, records.map(_.template).toVector)
    for
      (host, hostEnds, hostTold, records) <- run(TerminalFailureMode.StopHost)
      (only, onlyEnds, onlyTold, _) <- run(TerminalFailureMode.StopServiceOnly)
    yield
      val failed = Vector(ProjectionEnd.Failed(StoreErrorKind.CodecError))
      assert(hostEnds == failed && onlyEnds == failed && hostTold.isEmpty && onlyTold.isEmpty)
      assert(host.status == 1 && host.faults == Vector(Fault.Worker(worker)))
      assert(only.status == 0 && only.faults.isEmpty)
      // The service did not start, so there is no record of a start.
      assert(
        records == Vector(
          "{Service} projection {Projection} stopped after terminal failure {ErrorKind}"
        )
      )
  }

  /** A batch that waits without an end, and a host with a shutdown limit of 10 ms. */
  private def endless(log: Logger, observer: EventingObserver) =
    Clock.withTimeControl { time =>
      for
        pair <- seeded(1)
        entered <- gate
        stopping <- gate
        handle <- handles
        control <- Fiber.Promise.init[RunControl, Any]
        entry = EventServices.projection[Unit, Int](
          worker,
          ctx =>
            control
              .completeDiscard(Result.succeed(ctx.control))
              .andThen(catchUp(pair)(_ => entered.completeUnitDiscard.andThen(Async.never))),
          observer = observer,
          logger = log,
          started = give(handle)
        )
        execution <- host(entry)
          .enclosing(timeout = ms(10))
          .start(shop, ()) {
            case HostEvent.Stopping(_) => stopping.completeUnitDiscard
            case _ => ()
          }(_ => Async.never)
        _ <- entered.get
        // The batch can start before the start hook ends, and a stop then skips `started`.
        running <- handle.get
        _ <- control.get.map(_.stopFromEmbedder())
        _ <- stopping.get
        _ <- time.awaitPendingSleepers(1)
        _ <- time.advance(10.millis, Duration.Zero)
        result <- execution.await
        status <- running.status
      yield (result.outcome, status)
    }

  "@j217.host R675 The shutdown limit ends a batch" in check {
    for
      trace <- trace
      (outcome, status) <- endless(Logger.silent, trace.observer())
      ends <- trace.ends
    yield
      assert(outcome.faults == Vector(Fault.Timeout(ms(10))))
      assert(status.phase == ProjectionPhase.Stopped(ProjectionEnd.Cancelled))
      assert(ends == Vector(ProjectionEnd.Cancelled))
  }

  "@j217.host R675 The records of a hosted worker" in check {
    def row(e: LogEvent) = (
      e.level,
      e.template,
      e.properties.map(p => p.name -> p.value.json).toMap,
      e.context.map(p => p.name -> p.value.text).toMap
    )
    val names = Map("Service" -> "\"orders\"", "Projection" -> "\"shipping\"")
    val scope = Map("eventing.service" -> "orders", "eventing.projection" -> "shipping")
    val safe =
      scope ++ Map("eventing.error_kind" -> "storage", "eventing.disposition" -> "permanent")
    val kind = "ErrorKind" -> "\"storage\""
    val started =
      (Level.Information, "{Service} started projection {Projection}", names, scope)
    for
      pair <- seeded(1)
      normal <- Logger.memory
      _ <- host(
        EventServices.projection[Unit, Int](
          worker,
          _ => catchUp(pair)(_ => ()),
          startup = StartupMode.CatchUpBeforeReady,
          logger = normal
        )
      ).run(shop, ())(_ => ())(_ => ())
      graceful <- normal.events
      (_, _, _, failed) <- terminal(TerminalFailureMode.StopServiceOnly)
      early <- Logger.memory
      _ <- refused(_ =>
        EventServices.projection[Unit, Int](
          worker,
          _ => catchUp((pair._1, NoCheckpoints))(_ => ()),
          startup = StartupMode.CatchUpBeforeReady,
          logger = early
        )
      )
      startup <- early.events
      late <- Logger.memory
      _ <- endless(late, EventingObserver.silent)
      cancelled <- late.events
    yield
      assert(
        graceful.map(row).toVector == Vector(
          started,
          (Level.Information, "{Service} stopped projection {Projection}", names, scope)
        )
      )
      assert(
        failed.map(row).toVector == Vector(
          started,
          (
            Level.Warning,
            "{Service} projection {Projection} batch failed with {ErrorKind} on consecutive failure {ConsecutiveFailures}",
            names + kind + ("ConsecutiveFailures" -> "1"),
            safe
          ),
          (
            Level.Error,
            "{Service} projection {Projection} stopped after terminal failure {ErrorKind}",
            names + kind,
            safe
          )
        )
      )
      assert(
        startup.map(row).toVector == Vector(
          (
            Level.Error,
            "{Service} failed startup catch-up for projection {Projection} ({ErrorKind})",
            names + kind,
            safe
          )
        )
      )
      assert(
        cancelled.map(row).toVector == Vector(
          started,
          (Level.Information, "{Service} cancelled projection {Projection}", names, scope)
        )
      )
    end for
  }

  "@j217.host R676 Hosted reactor processes events and stops cleanly" in check {
    val data = EventMetadata(CorrelationId.parse("buyer").toMaybe, Absent)
    for
      store <- newStore
      checkpoints <- newCheckpoints
      run <- runner(store)
      _ <- run.execute(stream, 2, data)
      handle <- handles
      seen <- AtomicRef.init(Vector.empty[(Int, String, String)])
      entry = EventServices.reactor[Unit, Int, Int](
        worker,
        projection,
        store,
        checkpoints,
        BatchSize.first,
        Reactor(n => Chunk(n, n + 1)),
        startup = StartupMode.CatchUpBeforeReady,
        started = give(handle)
      ) { (_, command, metadata) =>
        val row = (
          command,
          metadata.correlationId.fold("-")(_.value),
          metadata.causationId.fold("-")(_.value)
        )
        seen.updateAndGet(_ :+ row).unit
      }
      outcome <- host(entry).run(shop, ())(_ => ())(_ => ())
      commands <- seen.get
      cp <- checkpoints.load(projection)
      last <- position(store, 2)
      status <- handle.get.map(_.status)
    yield
      assert(
        commands == Vector(
          (1, "buyer", "event-1"),
          (2, "buyer", "event-1"),
          (1, "buyer", "event-2"),
          (2, "buyer", "event-2")
        )
      )
      assert(outcome.status == 0 && status.phase == graceful)
      assert(cp.isDefined && cp == last)
    end for
  }

  "@j217.host R676 Old and mixed streams" in check {
    val old = must(EventType.parse("placed-v1"))
    val orders = must(StreamType.parse("order"))
    val carts = must(StreamType.parse("cart"))
    def event(id: String, kind: EventType, n: Int) =
      must(codec.encode(n)).copy(eventType = kind).toProposedEvent(must(EventId.parse(id)))
    def put(on: String, kind: StreamType, event: ProposedEvent)(store: EventStore) =
      store.append(
        must(StreamId.parse(on)),
        ExpectedVersion.NoStream,
        Chunk(event),
        Present(kind)
      )
    for
      store <- newStore
      checkpoints <- newCheckpoints
      _ <- put("order-1", orders, event("a", old, 1))(store)
      _ <- put("cart-1", carts, event("b", kind, 2))(store)
      _ <- put("order-2", orders, event("c", kind, 3))(store)
      seen <- AtomicRef.init(Vector.empty[Int])
      entry = EventServices.reactor[Unit, Int, Int](
        worker,
        projection,
        store,
        checkpoints,
        BatchSize.first,
        Reactor(n => Chunk(n)),
        startup = StartupMode.CatchUpBeforeReady,
        upcaster = Present(
          Upcaster((t, payload) => Result.succeed((if t == old then kind else t) -> payload))
        ),
        streamType = Present(orders)
      )((_, command, _) => seen.updateAndGet(_ :+ command).unit)
      outcome <- host(entry).run(shop, ())(_ => ())(_ => ())
      commands <- seen.get
    yield assert(outcome.status == 0 && commands == Vector(1, 3))
    end for
  }

  "@j217.host R676 A reactor that fails at its start" in check {
    for
      pair <- seeded(1)
      failures <- refused(tell =>
        EventServices.reactor[Unit, Int, Int](
          worker,
          projection,
          pair._1,
          pair._2,
          BatchSize.first,
          Reactor(n => Chunk(n)),
          startup = StartupMode.CatchUpBeforeReady,
          onStartupFailure = tell
        )((_, _, _) => Abort.fail(offline))
      )
    yield assert(failures == Vector(StartupFailure.CatchUpFailed(worker, offline)))
  }
end HostCases
