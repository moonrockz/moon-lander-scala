package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

/** Supply the adapter around the probe to exercise a destination without inspecting its state. */
abstract class DeliveryContract extends Test[Async]:
  private def name(s: String)(using Frame): SinkName =
    must(SinkName.parse(s))
  private def custom(s: String)(using Frame): SinkTarget = SinkTarget.Custom(name(s))

  /** The failure of the destination `sink` whose step raised an exception with the text `text`. */
  private def raised(sink: String, operation: SinkOperation, text: String)(using
      Frame
  ): SinkFailure = SinkFailure(custom(sink), SinkFault(operation, None, text))
  def adapt(probe: Destination): Destination

  "R32 and R34 delivery" - {
    "routes per output, isolates faults and closes exactly once" in Scope.run {
      for
        writes <- AtomicRef.init(Vector.empty[String])
        attempts <- AtomicInt.init
        closed <- AtomicInt.init
        good = adapt(
          Destination(
            custom("good"),
            _.event.message,
            (_, s) => writes.updateAndGet(_ :+ s).unit,
            () => closed.incrementAndGet.unit,
            Some(FilterRules(LevelFilter.AtLeast(Level.Debug)))
          )
        )
        bad = Destination(
          custom("bad"),
          _.event.message,
          (_, _) => attempts.incrementAndGet.map(_ => Sync.defer(sys.error("fault")))
        )
        session <- Session.open(Vector(good, bad), FilterRules(LevelFilter.AtLeast(Level.Warning)))
        _ <- session.logger.debug("debug")
        _ <- session.logger.warn("one")
        first <- session.drain
        _ <- session.logger.warn("two")
        result <- session.close
        _ <- session.logger.error("late")
        again <- session.close
        _ <- session.logger.receive(LogEvent.bind(Level.Error, None, "late", Vector.empty))
        // A category wrapper asks the closed session before it forwards, so this one is dropped
        // like a write and is not counted.
        _ <- session.logger
          .category("late")
          .receive(LogEvent.bind(Level.Error, None, "late", Vector.empty))
        late <- session.status
        lines <- writes.get
        tries <- attempts.get
        count <- closed.get
      yield
        assert(
          first.accepted == 2 && first.failures == Vector(
            raised("bad", SinkOperation.Write, "fault")
          )
        )
        assert(lines == Vector("debug", "one", "two") && tries == 1 && count == 1)
        assert(result.counts(name("bad")) == SinkCounts(0, 2, 0) && late.rejected == 1)
        assert(result == again && result.written == 3 && !result.timedOut)
    }
    "charges every renderer and counts the in-flight event" in Scope.run {
      for
        entered <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        gate = adapt(
          Destination(
            custom("gate"),
            _.event.message,
            (_, _) => entered.completeUnitDiscard.map(_ => release.get)
          )
        )
        mirror = Destination(custom("mirror"), _.event.message, (_, _) => ())
        limits = must(Limits.create(2, 10, 10, 5.seconds))
        session <- Session.open(Vector(gate, mirror), limits = limits)
        _ <- session.logger.info("界界")
        _ <- session.logger.info("hello")
        _ <- entered.get
        _ <- session.logger.info("x")
        snapshot <- session.status
        _ <- release.completeUnitDiscard
        result <- session.close
      yield
        assert(snapshot.oversized == 1 && snapshot.full == 1 && snapshot.accepted == 1)
        assert(result.written == 2 && !result.timedOut)
    }
    "drain covers the accepted prefix while newer work is blocked" in Clock.withTimeControl { time =>
      Scope.run {
        for
          first <- Fiber.Promise.init[Unit, Any]
          second <- Fiber.Promise.init[Unit, Any]
          gate = adapt(
            Destination(
              custom("gate"),
              _.event.message,
              (r, _) => if r.sequence == 1 then first.get else second.get
            )
          )
          limits = must(Limits.create(2, 4096, 4096, 5.seconds))
          session <- Session.open(Vector(gate), limits = limits)
          _ <- session.logger.info("one")
          draining <- Fiber.init(session.drain)
          _ <- time.awaitPendingSleepers(1)
          _ <- session.logger.info("two")
          _ <- session.logger.info("three")
          _ <- first.completeUnitDiscard
          prefix <- draining.get
          _ <- second.completeUnitDiscard
          end <- session.close
        yield
          assert(prefix.written == 1 && prefix.full == 1 && !prefix.timedOut)
          assert(end.written == 2 && end.accepted == 2)
      }
    }
    "bounds close at the virtual deadline" in Clock.withTimeControl { time =>
      Scope.run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          gate = adapt(
            Destination(
              custom("gate"),
              _.event.message,
              (_, _) => entered.completeUnitDiscard.map(_ => release.get)
            )
          )
          session <- Session.open(Vector(gate))
          _ <- session.logger.info("waiting")
          _ <- entered.get
          closing <- Fiber.init(session.close)
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(4999.millis, Duration.Zero)
          before <- closing.poll
          _ <- time.advance(1.millis, Duration.Zero)
          result <- closing.get
          _ <- release.completeUnitDiscard
        yield assert(before.isEmpty && result.timedOut)
      }
    }
  }

  "R76 multi-sink overload, byte relief and render accounting" - {
    "preserves order, drops newest and delivers prefix to both sinks after stall recovery" in Scope
      .run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          stalledOut <- AtomicRef.init(Vector.empty[(Long, String)])
          healthyOut <- AtomicRef.init(Vector.empty[(Long, String)])
          stalled = adapt(
            Destination(
              custom("stalled"),
              _.event.message,
              (r, line) =>
                (if r.sequence == 1 then entered.completeUnitDiscard.andThen(release.get)
                 else Kyo.unit).andThen(stalledOut.updateAndGet(_ :+ (r.sequence, line)).unit)
            )
          )
          healthy = Destination(
            custom("healthy"),
            _.event.message,
            (r, line) => healthyOut.updateAndGet(_ :+ (r.sequence, line)).unit
          )
          limits = must(Limits.create(3, 64, 16, 5.seconds))
          session <- Session.open(Vector(stalled, healthy), limits = limits)
          _ <- session.logger.info("e1")
          _ <- entered.get
          _ <- session.logger.info("e2")
          _ <- session.logger.info("e3")
          _ <- session.logger.info("e4")
          _ <- session.logger.info("e5")
          _ <- session.logger.info("oversized-payload")
          stillEnabled <- session.logger.enabled(Level.Information)
          mid <- session.status
          _ <- release.completeUnitDiscard
          snapshot <- session.close
          sLines <- stalledOut.get
          hLines <- healthyOut.get
        yield
          val expected = Vector(1L -> "e1", 2L -> "e2", 3L -> "e3")
          assert(stillEnabled, s"stillEnabled=$stillEnabled mid=$mid")
          assert(mid.accepted == 3, s"mid=$mid")
          assert(mid.full == 2, s"mid=$mid")
          assert(mid.oversized == 1, s"mid=$mid")
          assert(sLines == expected && hLines == expected)
          snapshot match
            case d if d.phase == SessionPhase.Closed =>
              assert(d.accepted == 3 && d.written == 6 && d.full == 2 && d.oversized == 1)
              assert(d.totalDropped == 3 && !d.timedOut && !d.successful)
              assert(d.counts(name("stalled")) == SinkCounts(3, 0, 0))
              assert(d.counts(name("healthy")) == SinkCounts(3, 0, 0))
            case other => fail(s"expected Acknowledged, got $other")
      }

    "freezes exact per-sink counts when second sink stalls under overload until deadline" in Clock
      .withTimeControl { time =>
        Scope.run {
          for
            entered <- Fiber.Promise.init[Unit, Any]
            release <- Fiber.Promise.init[Unit, Any]
            healthyOut <- AtomicRef.init(Vector.empty[String])
            healthy = Destination(
              custom("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
            stalled = adapt(
              Destination(
                custom("stalled"),
                _.event.message,
                (_, _) => entered.completeUnitDiscard.andThen(release.get)
              )
            )
            limits = must(Limits.create(3, 4096, 1024, 50.millis))
            session <- Session.open(Vector(healthy, stalled), limits = limits)
            _ <- session.logger.info("one")
            _ <- entered.get
            _ <- session.logger.info("two")
            _ <- session.logger.info("three")
            _ <- session.logger.info("four-dropped")
            _ <- session.logger.info("five-dropped")
            closing <- Fiber.init(session.close)
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(49.millis, Duration.Zero)
            before <- closing.poll
            _ <- time.advance(1.millis, Duration.Zero)
            snapshot <- closing.get
            _ <- release.completeUnitDiscard
            hLines <- healthyOut.get
          yield
            assert(before.isEmpty && hLines == Vector("one"))
            snapshot match
              case d if d.phase == SessionPhase.TimedOut =>
                assert(d.timedOut && d.accepted == 3 && d.full == 2 && d.written == 1)
                assert(d.counts(name("healthy")) == SinkCounts(1, 0, 2))
                assert(d.counts(name("stalled")) == SinkCounts(0, 0, 3))
              case other => fail(s"expected TimedOut, got $other")
        }
      }

    "frees failed-sink byte budget for healthy sibling and counts render-only failures accurately" in Scope
      .run {
        for
          healthyOut <- AtomicRef.init(Vector.empty[String])
          healthy = adapt(
            Destination(
              custom("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
          )
          failing = Destination(
            custom("failing"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("disk full"))
          )
          // 10-byte record limit holds "12345" (5 bytes) for both sinks (10 bytes total),
          // and once `failing` fails, healthy alone can accept an 8-byte record ("12345678").
          limits = must(Limits.create(4, 10, 10, 5.seconds))
          session <- Session.open(Vector(healthy, failing), limits = limits)
          _ <- session.logger.info("12345")
          _ <- session.drain
          _ <- session.logger.info("12345678")
          snapshot <- session.close
          hLines <- healthyOut.get
          // Separate session where the sole selected sink fails in render.
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          renderBad = Destination(
            custom("render-bad"),
            _ => throw new RuntimeException("boom"),
            (_, _) => ()
          )
          renderSession <- Session.open(
            Vector(renderBad),
            observer = f => observed.updateAndGet(_ :+ f).unit
          )
          _ <- renderSession.logger.info("lost-in-render")
          renderSnapshot <- renderSession.close
          seen <- observed.get
        yield
          assert(hLines == Vector("12345", "12345678"))
          snapshot match
            case d if d.phase == SessionPhase.Closed =>
              assert(d.accepted == 2 && d.oversized == 0 && d.full == 0)
              assert(d.counts(name("healthy")) == SinkCounts(2, 0, 0))
              assert(d.counts(name("failing")) == SinkCounts(0, 2, 0))
            case other => fail(s"expected Acknowledged, got $other")
          assert(seen == Vector(raised("render-bad", SinkOperation.Render, "boom")))
          renderSnapshot match
            case d if d.phase == SessionPhase.Closed =>
              assert(d.accepted == 1 && d.lost == 1)
              assert(d.counts(name("render-bad")) == SinkCounts(0, 1, 0))
            case other => fail(s"expected Acknowledged, got $other")
      }

    "keeps non-negative unsettled counts when render fails while an earlier write is in flight" in Scope
      .run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          flaky = adapt(
            Destination(
              custom("flaky"),
              r =>
                if r.sequence == 1 then r.event.message
                else throw new RuntimeException("render-2-failed"),
              (_, _) => entered.completeUnitDiscard.andThen(release.get)
            )
          )
          healthy = Destination(custom("healthy"), _.event.message, (_, _) => ())
          session <- Session.open(Vector(flaky, healthy))
          _ <- session.logger.info("one")
          _ <- entered.get
          _ <- session.logger.info("two")
          _ <- release.completeUnitDiscard
          snapshot <- session.close
        yield snapshot match
          case d if d.phase == SessionPhase.Closed =>
            assert(
              d.accepted == 2 && d.failures ==
                Vector(raised("flaky", SinkOperation.Render, "render-2-failed"))
            )
            assert(d.counts(name("flaky")) == SinkCounts(1, 1, 0))
            assert(d.counts(name("healthy")) == SinkCounts(2, 0, 0))
          case other => fail(s"expected Acknowledged, got $other")
      }

    "does not double-count partial render failures when the remaining line is oversized or full" in Scope
      .run {
        for
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          healthy = adapt(Destination(custom("healthy"), _.event.message, (_, _) => ()))
          renderBad = Destination(
            custom("render-bad"),
            _ => throw new RuntimeException("render-boom"),
            (_, _) => ()
          )
          limits = must(Limits.create(2, 5, 5, 5.seconds))
          session <- Session.open(
            Vector(renderBad, healthy),
            limits = limits,
            observer = f => observed.updateAndGet(_ :+ f).unit
          )
          _ <- session.logger.info("too-long")
          _ <- session.logger.info("ok")
          snapshot <- session.close
          seen <- observed.get
        yield
          assert(seen == Vector(raised("render-bad", SinkOperation.Render, "render-boom")))
          snapshot match
            case d if d.phase == SessionPhase.Closed =>
              assert(d.oversized == 1 && d.accepted == 1)
              assert(d.counts(name("render-bad")) == SinkCounts(0, 1, 0))
              assert(d.counts(name("healthy")) == SinkCounts(1, 0, 0))
            case other => fail(s"expected Acknowledged, got $other")
      }
  }

  "R77 reentrant logging guard and failure observer isolation" - {
    "rejects recursive log attempts from failure observer without deadlocking healthy siblings" in Scope
      .run {
        for
          sessionRef <- AtomicRef.init(Option.empty[Session])
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          healthyOut <- AtomicRef.init(Vector.empty[String])
          broken = Destination(
            custom("broken"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("write failed"))
          )
          healthy = adapt(
            Destination(
              custom("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
          )
          session <- Session.open(
            Vector(broken, healthy),
            observer = failure =>
              observed.updateAndGet(_ :+ failure).andThen {
                sessionRef.get.map {
                  case Some(s) => s.logger.info("from observer")
                  case None => ()
                }
              }
          )
          _ <- sessionRef.set(Some(session))
          _ <- session.logger.info("first")
          _ <- session.drain
          report <- session.close
          seen <- observed.get
          hLines <- healthyOut.get
        yield
          assert(seen == Vector(raised("broken", SinkOperation.Write, "write failed")))
          assert(report.accepted == 1 && report.reentrant == 1 && report.totalDropped == 1)
          assert(hLines == Vector("first"))
      }

    "rejects recursive log attempts from error formatter and keeps Delivery.successful unchanged" in Scope
      .run {
        for
          sessionRef <- AtomicRef.init(Option.empty[Session])
          writes <- AtomicRef.init(Vector.empty[(Long, String)])
          sink = adapt(
            Destination(
              custom("sink"),
              _.event.message,
              (r, line) => writes.updateAndGet(_ :+ (r.sequence, line)).unit
            )
          )
          session <- Session.open(Vector(sink))
          _ <- sessionRef.set(Some(session))
          loudError = new RuntimeException("boom"):
            override def toString: String =
              import kyo.AllowUnsafe.embrace.danger
              Sync.Unsafe.evalOrThrow(
                sessionRef.get.map {
                  case Some(s) => s.logger.info("from error toString")
                  case None => ()
                }
              )
              "LoudError"
          _ <- session.logger
            .category("app")
            .write(
              Level.Error,
              "outer",
              error = Some(loudError)
            )
          report <- session.close
          lines <- writes.get
        yield
          assert(lines == Vector(1L -> "outer"))
          assert(report.accepted == 1 && report.reentrant == 1 && report.successful)
      }

    "rejects recursive log attempts from Destination.render without deadlocking or reordering" in Scope
      .run {
        for
          sessionRef <- AtomicRef.init(Option.empty[Session])
          writes <- AtomicRef.init(Vector.empty[(Long, String)])
          sink = adapt(
            Destination(
              custom("sink"),
              r =>
                import kyo.AllowUnsafe.embrace.danger
                Sync.Unsafe.evalOrThrow(
                  sessionRef.get.map {
                    case Some(s) => s.logger.info("from render")
                    case None => ()
                  }
                )
                r.event.message
              ,
              (r, line) => writes.updateAndGet(_ :+ (r.sequence, line)).unit
            )
          )
          session <- Session.open(Vector(sink))
          _ <- sessionRef.set(Some(session))
          _ <- session.logger.info("outer")
          report <- session.close
          lines <- writes.get
        yield
          assert(lines == Vector(1L -> "outer"))
          assert(report.accepted == 1 && report.reentrant == 1 && report.successful)
      }

    "isolates throwing failure observers across Render and Write without disrupting healthy siblings" in Scope
      .run {
        for
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          healthyOut <- AtomicRef.init(Vector.empty[String])
          renderBad = Destination(
            custom("render-bad"),
            _ => throw new RuntimeException("render boom"),
            (_, _) => ()
          )
          writeBad = Destination(
            custom("write-bad"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("write boom"))
          )
          healthy = adapt(
            Destination(
              custom("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
          )
          session <- Session.open(
            Vector(renderBad, writeBad, healthy),
            observer = failure =>
              observed
                .updateAndGet(_ :+ failure)
                .andThen(Sync.defer(sys.error("observer boom")))
          )
          _ <- session.logger.info("first")
          _ <- session.logger.info("second")
          snapshot <- session.close
          seen <- observed.get
          hLines <- healthyOut.get
        yield
          val expected = Vector(
            raised("render-bad", SinkOperation.Render, "render boom"),
            raised("write-bad", SinkOperation.Write, "write boom")
          )
          assert(seen.size == 2 && seen.toSet == expected.toSet)
          assert(hLines == Vector("first", "second"))
          snapshot match
            case d if d.phase == SessionPhase.Closed =>
              assert(d.accepted == 2 && d.failures == expected)
              assert(d.counts(name("healthy")) == SinkCounts(2, 0, 0))
              assert(d.counts(name("render-bad")) == SinkCounts(0, 2, 0))
              assert(d.counts(name("write-bad")) == SinkCounts(0, 2, 0))
            case other => fail(s"expected Acknowledged, got $other")
      }

    "propagates reentrancy guard through Logger.fanOut for error formatters and observers" in Scope
      .run {
        for
          sessionRef <- AtomicRef.init(Option.empty[Session])
          writes <- AtomicRef.init(Vector.empty[(Long, String)])
          mem <- Logger.memory
          sink = adapt(
            Destination(
              custom("sink"),
              _.event.message,
              (r, line) => writes.updateAndGet(_ :+ (r.sequence, line)).unit
            )
          )
          session <- Session.open(Vector(sink))
          _ <- sessionRef.set(Some(session))
          fan = Logger.fanOut(session.logger, mem)
          loudError = new RuntimeException("boom"):
            override def toString: String =
              import kyo.AllowUnsafe.embrace.danger
              Sync.Unsafe.evalOrThrow(
                sessionRef.get.map {
                  case Some(s) => s.logger.info("from fanout error")
                  case None => ()
                }
              )
              "FanOutError"
          _ <- fan.write(Level.Error, "outer", error = Some(loudError))
          report <- session.close
          lines <- writes.get
          memEvents <- mem.events
          obsMem <- Logger.memory
          obsSessionRef <- AtomicRef.init(Option.empty[Session])
          broken = Destination(
            custom("broken"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("write failed"))
          )
          obsSession <- Session.open(
            Vector(broken),
            observer = _ =>
              obsSessionRef.get.map {
                case Some(s) => Logger.fanOut(s.logger, obsMem).info("from observer via fanout")
                case None => ()
              }
          )
          _ <- obsSessionRef.set(Some(obsSession))
          _ <- obsSession.logger.info("trigger")
          obsReport <- obsSession.close
          obsMemEvents <- obsMem.events
        yield
          assert(lines == Vector(1L -> "outer"))
          assert(memEvents.map(_.message) == Vector("outer"))
          assert(report.accepted == 1 && report.reentrant == 1 && report.successful)
          assert(obsReport.accepted == 1 && obsReport.reentrant == 1)
          assert(obsMemEvents.map(_.message) == Vector("from observer via fanout"))
      }
  }

  "R78 immediate drain on and after timed-out close" -
    List(false, true).foreach { queueSecond =>
      s"wakes concurrent drain before its own deadline when pending = $queueSecond and returns immediately afterward" in Clock
        .withTimeControl { time =>
          Scope.run {
            for
              entered <- Fiber.Promise.init[Unit, Any]
              release <- Fiber.Promise.init[Unit, Any]
              stalled = adapt(
                Destination(
                  custom("stalled"),
                  _.event.message,
                  (_, _) => entered.completeUnitDiscard.andThen(release.get)
                )
              )
              limits = must(Limits.create(4, 4096, 1024, 50.millis))
              session <- Session.open(Vector(stalled), limits = limits)
              _ <- session.logger.info("in-flight")
              _ <- entered.get
              _ <- if queueSecond then session.logger.info("queued") else Kyo.unit
              closing <- Fiber.init(session.close)
              _ <- time.awaitPendingSleepers(1)
              _ <- time.advance(25.millis, Duration.Zero)
              concurrentDrain <- Fiber.init(session.drain)
              _ <- time.awaitPendingSleepers(2)
              _ <- time.advance(24.millis, Duration.Zero)
              closingBefore <- closing.poll
              drainBefore <- concurrentDrain.poll
              _ <- time.advance(1.millis, Duration.Zero)
              closeRes <- closing.get
              drainDuringClose <- concurrentDrain.get
              drainAfterClose <- session.drain
              _ <- release.completeUnitDiscard
            yield
              assert(closingBefore.isEmpty && drainBefore.isEmpty)
              assert(closeRes.phase == SessionPhase.TimedOut)
              assert(drainDuringClose.timedOut)
              assert(drainAfterClose.timedOut)
          }
        }
    }

  "R609 the report of a session" - {
    val old = SinkFault(SinkOperation.DeleteOldFile, Some("app-1.log"), "EBUSY")
    val newer = SinkFault(SinkOperation.DeleteOldFile, Some("app-2.log"), "EPERM")
    val full = SinkFault(SinkOperation.Write, Some("app-3.log"), "disk full")

    "a warning does not stop a destination, and the report keeps the latest one" in Scope.run {
      for
        observed <- AtomicRef.init(Vector.empty[SinkFailure])
        sink = adapt(
          Destination(
            custom("files"),
            _.event.message,
            (r, _) =>
              r.sequence match
                case 1 => Emit.value(old)
                case 2 => Emit.value(newer)
                case _ => ()
          )
        )
        session <- Session.open(
          Vector(sink),
          observer = failure => observed.updateAndGet(_ :+ failure).unit
        )
        _ <- Kyo.foreachDiscard(1 to 3)(n => session.logger.info(s"event $n"))
        report <- session.close
        seen <- observed.get
      yield
        val target = custom("files")
        assert(
          report.destinations ==
            Vector(DestinationReport(target, SinkCounts(3, 0, 0), None, Some(newer)))
        )
        assert(seen == Vector(SinkFailure(target, old), SinkFailure(target, newer)))
        assert(report.failures.isEmpty && report.successful)
        assert(
          report.messages ==
            Vector("logging: delete old file failed for custom files (app-2.log): EPERM")
        )
    }
    "a typed failure stops one destination and keeps its warning, its subject and its text" in Scope
      .run {
        for
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          bad = adapt(
            Destination(
              custom("bad"),
              _.event.message,
              (_, _) => Emit.value(old).andThen(Abort.fail(full))
            )
          )
          good = Destination(custom("good"), _.event.message, (_, _) => ())
          session <- Session.open(
            Vector(bad, good),
            observer = failure => observed.updateAndGet(_ :+ failure).unit
          )
          _ <- session.logger.info("one")
          _ <- session.logger.info("two")
          report <- session.close
          seen <- observed.get
        yield
          assert(
            report.destinations == Vector(
              DestinationReport(custom("bad"), SinkCounts(0, 2, 0), Some(full), Some(old)),
              DestinationReport(custom("good"), SinkCounts(2, 0, 0), None, None)
            )
          )
          assert(seen == Vector(SinkFailure(custom("bad"), old), SinkFailure(custom("bad"), full)))
          assert(report.written == 2 && report.lost == 2 && !report.successful)
      }
    "a close that fails stops a healthy destination, and is a warning after an earlier failure" in Scope
      .run {
        val unclosed = SinkFault(SinkOperation.CloseFile, None, "EIO")
        def sink(name: String)(write: => Destination.Step) =
          Destination(custom(name), _.event.message, (_, _) => write, () => Abort.fail(unclosed))
        for
          session <- Session.open(
            Vector(adapt(sink("healthy")(())), sink("failed")(Abort.fail(full)))
          )
          _ <- session.logger.info("one")
          report <- session.close
        yield assert(
          report.destinations == Vector(
            DestinationReport(custom("healthy"), SinkCounts(1, 0, 0), Some(unclosed), None),
            DestinationReport(custom("failed"), SinkCounts(0, 1, 0), Some(full), Some(unclosed))
          )
        )
      }
    "the phase follows the session, and only a drain that timed out is overdue" in Clock
      .withTimeControl { time =>
        Scope.run {
          for
            entered <- Fiber.Promise.init[Unit, Any]
            release <- Fiber.Promise.init[Unit, Any]
            gate = adapt(
              Destination(
                custom("gate"),
                _.event.message,
                (_, _) => entered.completeUnitDiscard.andThen(release.get)
              )
            )
            session <- Session.open(Vector(gate))
            _ <- session.logger.info("one")
            _ <- entered.get
            open <- session.status
            draining <- Fiber.init(session.drain)
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(5.seconds, Duration.Zero)
            overdue <- draining.get
            again <- session.status
            closing <- Fiber.init(session.close)
            _ <- time.awaitPendingSleepers(1)
            during <- session.status
            _ <- release.completeUnitDiscard
            closed <- closing.get
            after <- session.drain
          yield
            assert(open.phase == SessionPhase.Open && open.counts(name("gate")).unsettled == 1)
            assert(overdue.phase == SessionPhase.Overdue && overdue.timedOut)
            assert(
              overdue.messages == Vector(
                "logging: the drain ended at its time limit before all accepted records were written"
              )
            )
            assert(again == open && during.phase == SessionPhase.Closing)
            assert(closed.phase == SessionPhase.Closed && closed.successful && after == closed)
        }
      }
    "a fault after a close that timed out does not change the report" in Clock.withTimeControl {
      time =>
        Scope.run {
          for
            entered <- Fiber.Promise.init[Unit, Any]
            never <- Fiber.Promise.init[Unit, Any]
            late <- Fiber.Promise.init[SinkFailure, Any]
            gate = adapt(
              Destination(
                custom("gate"),
                _.event.message,
                (_, _) => entered.completeUnitDiscard.andThen(never.get),
                () => Abort.fail(SinkFault(SinkOperation.CloseFile, None, "EIO"))
              )
            )
            session <- Session.open(
              Vector(gate),
              observer = failure => late.completeDiscard(Result.succeed(failure))
            )
            _ <- session.logger.info("one")
            _ <- entered.get
            closing <- Fiber.init(session.close)
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(5.seconds, Duration.Zero)
            end <- closing.get
            seen <- late.get
            after <- session.status
            _ <- session.logger.receive(LogEvent.bind(Level.Error, None, "two", Vector.empty))
            last <- session.status
          yield
            assert(end.phase == SessionPhase.TimedOut && end.failures.isEmpty)
            assert(seen.operation == SinkOperation.CloseFile)
            assert(after == end, after.toString)
            // An event that came too late still counts.
            assert(last == end.copy(rejected = 1), last.toString)
        }
    }
  }

  "R624 a fiber that is interrupted while it logs does not stop the writer" in Scope.run {
    // The session calls the renderer in the step that takes the event. The renderer interrupts the
    // fiber that logs, so this is the last step of that fiber.
    val caller = new java.util.concurrent.atomic.AtomicReference(Option.empty[Fiber[Unit, Any]])
    def render(record: LogRecord): String =
      import AllowUnsafe.embrace.danger
      if record.event.message == "interrupted" then
        caller.get.foreach(fiber => fiber.unsafe.interrupt())
      record.event.message
    for
      writes <- AtomicRef.init(Vector.empty[String])
      session <- Session.open(
        Vector(
          adapt(Destination(custom("good"), render, (_, s) => writes.updateAndGet(_ :+ s).unit))
        )
      )
      _ <- session.logger.info("first")
      _ <- session.drain
      // The writer goes to sleep only after the drain.
      _ <- Async.sleep(50.millis)
      ready <- Fiber.Promise.init[Unit, Any]
      fiber <- Fiber.init(ready.get.andThen(session.logger.info("interrupted")))
      _ <- Sync.defer(caller.set(Some(fiber)))
      _ <- ready.completeUnitDiscard
      end <- fiber.getResult
      _ <- session.logger.info("last")
      result <- session.close
      lines <- writes.get
    yield
      assert(end.isPanic, end.toString)
      assert(result.phase == SessionPhase.Closed, result.toString)
      assert(lines == Vector("first", "interrupted", "last"), lines.toString)
    end for
  }

  List(true, false).foreach { writing =>
    s"R47 one bounded snapshot for concurrent closers with blocked write = $writing" in Clock
      .withTimeControl { time =>
        Scope.run {
          for
            entered <- Fiber.Promise.init[Unit, Any]
            release <- Fiber.Promise.init[Unit, Any]
            closed <- AtomicInt.init
            block = () => entered.completeUnitDiscard.andThen(release.get)
            healthy = Destination(custom("healthy"), _.event.message, (_, _) => ())
            bad = Destination(
              custom("bad"),
              _.event.message,
              (_, _) => Sync.defer(sys.error("broken"))
            )
            gate = adapt(
              Destination(
                custom("gate"),
                _.event.message,
                (_, _) => if writing then block() else (),
                () => closed.incrementAndGet.andThen(if writing then Kyo.unit else block())
              )
            )
            session <- Session.open(Vector(healthy, bad, gate))
            _ <- session.logger.info("first")
            _ <- if writing then entered.get else Kyo.unit
            _ <- session.logger.info("queued")
            first <- Fiber.init(session.close)
            _ <- entered.get
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(4999.millis, Duration.Zero)
            second <- Fiber.init(session.close)
            before <- first.poll
            _ <- time.advance(1.millis, Duration.Zero)
            a <- first.get
            b <- second.get
            _ <- release.completeUnitDiscard
            c <- session.close
            n <- closed.get
          yield
            assert(before.isEmpty && a == b && a == c && n <= 1)
            a match
              case delivery if delivery.phase == SessionPhase.TimedOut =>
                assert(delivery.timedOut && delivery.accepted == 2)
                assert(
                  delivery.messages == Vector(
                    "logging: write failed for custom bad: broken",
                    "logging: the drain ended at its time limit before all accepted records were written"
                  )
                )
                val pending = if writing then 1L else 0L
                assert(delivery.counts(name("healthy")) == SinkCounts(2L - pending, 0, pending))
                assert(
                  delivery
                    .counts(name("gate")) == SinkCounts(if writing then 0 else 2, 0, 2L * pending)
                )
                assert(delivery.counts(name("bad")) == SinkCounts(0, 2, 0))
              case _ => fail("close should time out")
            end match
        }
      }
  }
end DeliveryContract
