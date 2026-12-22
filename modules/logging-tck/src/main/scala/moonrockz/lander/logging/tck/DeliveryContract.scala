package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.*

/** Supply the adapter around the probe to exercise a destination without inspecting its state. */
abstract class DeliveryContract extends Test[Async]:
  private def name(s: String)(using AssertScope): SinkName =
    SinkName.parse(s).getOrElse(fail("name"))
  def adapt(probe: Destination): Destination

  "R32 and R34 delivery" - {
    "routes per output, isolates faults and closes exactly once" in Scope.run {
      for
        writes <- AtomicRef.init(Vector.empty[String])
        attempts <- AtomicInt.init
        closed <- AtomicInt.init
        good = adapt(
          Destination(
            name("good"),
            _.event.message,
            (_, s) => writes.updateAndGet(_ :+ s).unit,
            () => closed.incrementAndGet.unit,
            Some(FilterRules(LevelFilter.AtLeast(Level.Debug)))
          )
        )
        bad = Destination(
          name("bad"),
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
        assert(first.accepted == 2 && first.failures.map(_.target) == Vector(name("bad")))
        assert(lines == Vector("debug", "one", "two") && tries == 1 && count == 1)
        assert(result.undelivered == Map(name("bad") -> 2L) && late.rejected == 1)
        assert(result == again && result.written == 3 && !result.timedOut)
    }
    "charges every renderer and counts the in-flight event" in Scope.run {
      for
        entered <- Fiber.Promise.init[Unit, Any]
        release <- Fiber.Promise.init[Unit, Any]
        gate = adapt(
          Destination(
            name("gate"),
            _.event.message,
            (_, _) => entered.completeUnitDiscard.map(_ => release.get)
          )
        )
        mirror = Destination(name("mirror"), _.event.message, (_, _) => ())
        limits = Limits.create(2, 10, 10, 5.seconds).getOrElse(fail("limits"))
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
              name("gate"),
              _.event.message,
              (r, _) => if r.sequence == 1 then first.get else second.get
            )
          )
          limits = Limits.create(2, 4096, 4096, 5.seconds).getOrElse(fail("limits"))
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
              name("gate"),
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
              name("stalled"),
              _.event.message,
              (r, line) =>
                (if r.sequence == 1 then entered.completeUnitDiscard.andThen(release.get)
                 else Kyo.unit).andThen(stalledOut.updateAndGet(_ :+ (r.sequence, line)).unit)
            )
          )
          healthy = Destination(
            name("healthy"),
            _.event.message,
            (r, line) => healthyOut.updateAndGet(_ :+ (r.sequence, line)).unit
          )
          limits = Limits.create(3, 64, 16, 5.seconds).getOrElse(fail("limits"))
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
          snapshot <- session.closeSnapshot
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
            case LogClose.Acknowledged(d, counts) =>
              assert(d.accepted == 3 && d.written == 6 && d.full == 2 && d.oversized == 1)
              assert(d.totalDropped == 3 && !d.timedOut && !d.successful)
              assert(counts(name("stalled")) == SinkCounts(3, 0, 0))
              assert(counts(name("healthy")) == SinkCounts(3, 0, 0))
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
              name("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
            stalled = adapt(
              Destination(
                name("stalled"),
                _.event.message,
                (_, _) => entered.completeUnitDiscard.andThen(release.get)
              )
            )
            limits = Limits.create(3, 4096, 1024, 50.millis).getOrElse(fail("limits"))
            session <- Session.open(Vector(healthy, stalled), limits = limits)
            _ <- session.logger.info("one")
            _ <- entered.get
            _ <- session.logger.info("two")
            _ <- session.logger.info("three")
            _ <- session.logger.info("four-dropped")
            _ <- session.logger.info("five-dropped")
            closing <- Fiber.init(session.closeSnapshot)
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
              case LogClose.TimedOut(d, counts) =>
                assert(d.timedOut && d.accepted == 3 && d.full == 2 && d.written == 1)
                assert(counts(name("healthy")) == SinkCounts(1, 0, 2))
                assert(counts(name("stalled")) == SinkCounts(0, 0, 3))
              case other => fail(s"expected TimedOut, got $other")
        }
      }

    "frees failed-sink byte budget for healthy sibling and counts render-only failures accurately" in Scope
      .run {
        for
          healthyOut <- AtomicRef.init(Vector.empty[String])
          healthy = adapt(
            Destination(
              name("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
          )
          failing = Destination(
            name("failing"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("disk full"))
          )
          // 10-byte record limit holds "12345" (5 bytes) for both sinks (10 bytes total),
          // and once `failing` fails, healthy alone can accept an 8-byte record ("12345678").
          limits = Limits.create(4, 10, 10, 5.seconds).getOrElse(fail("limits"))
          session <- Session.open(Vector(healthy, failing), limits = limits)
          _ <- session.logger.info("12345")
          _ <- session.drain
          _ <- session.logger.info("12345678")
          snapshot <- session.closeSnapshot
          hLines <- healthyOut.get
          // Separate session where the sole selected sink fails in render.
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          renderBad = Destination(
            name("render-bad"),
            _ => throw new RuntimeException("boom"),
            (_, _) => ()
          )
          renderSession <- Session.open(
            Vector(renderBad),
            observer = f => observed.updateAndGet(_ :+ f).unit
          )
          _ <- renderSession.logger.info("lost-in-render")
          renderSnapshot <- renderSession.closeSnapshot
          seen <- observed.get
        yield
          assert(hLines == Vector("12345", "12345678"))
          snapshot match
            case LogClose.Acknowledged(d, counts) =>
              assert(d.accepted == 2 && d.oversized == 0 && d.full == 0)
              assert(counts(name("healthy")) == SinkCounts(2, 0, 0))
              assert(counts(name("failing")) == SinkCounts(0, 2, 0))
            case other => fail(s"expected Acknowledged, got $other")
          assert(seen == Vector(SinkFailure(name("render-bad"), Operation.Render)))
          renderSnapshot match
            case LogClose.Acknowledged(d, counts) =>
              assert(d.accepted == 1 && d.undelivered == Map(name("render-bad") -> 1L))
              assert(counts(name("render-bad")) == SinkCounts(0, 1, 0))
            case other => fail(s"expected Acknowledged, got $other")
      }

    "keeps non-negative unsettled counts when render fails while an earlier write is in flight" in Scope
      .run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          flaky = adapt(
            Destination(
              name("flaky"),
              r =>
                if r.sequence == 1 then r.event.message
                else throw new RuntimeException("render-2-failed"),
              (_, _) => entered.completeUnitDiscard.andThen(release.get)
            )
          )
          healthy = Destination(name("healthy"), _.event.message, (_, _) => ())
          session <- Session.open(Vector(flaky, healthy))
          _ <- session.logger.info("one")
          _ <- entered.get
          _ <- session.logger.info("two")
          _ <- release.completeUnitDiscard
          snapshot <- session.closeSnapshot
        yield snapshot match
          case LogClose.Acknowledged(d, counts) =>
            assert(
              d.accepted == 2 && d.failures == Vector(SinkFailure(name("flaky"), Operation.Render))
            )
            assert(counts(name("flaky")) == SinkCounts(1, 1, 0))
            assert(counts(name("healthy")) == SinkCounts(2, 0, 0))
          case other => fail(s"expected Acknowledged, got $other")
      }

    "does not double-count partial render failures when the remaining line is oversized or full" in Scope
      .run {
        for
          observed <- AtomicRef.init(Vector.empty[SinkFailure])
          healthy = adapt(Destination(name("healthy"), _.event.message, (_, _) => ()))
          renderBad = Destination(
            name("render-bad"),
            _ => throw new RuntimeException("render-boom"),
            (_, _) => ()
          )
          limits = Limits.create(2, 5, 5, 5.seconds).getOrElse(fail("limits"))
          session <- Session.open(
            Vector(renderBad, healthy),
            limits = limits,
            observer = f => observed.updateAndGet(_ :+ f).unit
          )
          _ <- session.logger.info("too-long")
          _ <- session.logger.info("ok")
          snapshot <- session.closeSnapshot
          seen <- observed.get
        yield
          assert(seen == Vector(SinkFailure(name("render-bad"), Operation.Render)))
          snapshot match
            case LogClose.Acknowledged(d, counts) =>
              assert(d.oversized == 1 && d.accepted == 1)
              assert(counts(name("render-bad")) == SinkCounts(0, 1, 0))
              assert(counts(name("healthy")) == SinkCounts(1, 0, 0))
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
            name("broken"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("write failed"))
          )
          healthy = adapt(
            Destination(
              name("healthy"),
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
          assert(seen == Vector(SinkFailure(name("broken"), Operation.Write)))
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
              name("sink"),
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
              name("sink"),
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
            name("render-bad"),
            _ => throw new RuntimeException("render boom"),
            (_, _) => ()
          )
          writeBad = Destination(
            name("write-bad"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("write boom"))
          )
          healthy = adapt(
            Destination(
              name("healthy"),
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
          snapshot <- session.closeSnapshot
          seen <- observed.get
          hLines <- healthyOut.get
        yield
          val expected = Vector(
            SinkFailure(name("render-bad"), Operation.Render),
            SinkFailure(name("write-bad"), Operation.Write)
          )
          assert(seen.size == 2 && seen.toSet == expected.toSet)
          assert(hLines == Vector("first", "second"))
          snapshot match
            case LogClose.Acknowledged(d, counts) =>
              assert(d.accepted == 2 && d.failures == expected)
              assert(counts(name("healthy")) == SinkCounts(2, 0, 0))
              assert(counts(name("render-bad")) == SinkCounts(0, 2, 0))
              assert(counts(name("write-bad")) == SinkCounts(0, 2, 0))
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
              name("sink"),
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
            name("broken"),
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
                  name("stalled"),
                  _.event.message,
                  (_, _) => entered.completeUnitDiscard.andThen(release.get)
                )
              )
              limits = Limits.create(4, 4096, 1024, 50.millis).getOrElse(fail("limits"))
              session <- Session.open(Vector(stalled), limits = limits)
              _ <- session.logger.info("in-flight")
              _ <- entered.get
              _ <- if queueSecond then session.logger.info("queued") else Kyo.unit
              closing <- Fiber.init(session.closeSnapshot)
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
              assert(closeRes.isInstanceOf[LogClose.TimedOut])
              assert(drainDuringClose.timedOut)
              assert(drainAfterClose.timedOut)
          }
        }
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
            healthy = Destination(name("healthy"), _.event.message, (_, _) => ())
            bad = Destination(
              name("bad"),
              _.event.message,
              (_, _) => Sync.defer(sys.error("broken"))
            )
            gate = adapt(
              Destination(
                name("gate"),
                _.event.message,
                (_, _) => if writing then block() else (),
                () => closed.incrementAndGet.andThen(if writing then Kyo.unit else block())
              )
            )
            session <- Session.open(Vector(healthy, bad, gate))
            _ <- session.logger.info("first")
            _ <- if writing then entered.get else Kyo.unit
            _ <- session.logger.info("queued")
            first <- Fiber.init(session.closeSnapshot)
            _ <- entered.get
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(4999.millis, Duration.Zero)
            second <- Fiber.init(session.closeSnapshot)
            before <- first.poll
            _ <- time.advance(1.millis, Duration.Zero)
            a <- first.get
            b <- second.get
            _ <- release.completeUnitDiscard
            c <- session.closeSnapshot
            n <- closed.get
          yield
            assert(before.isEmpty && a == b && a == c && n <= 1)
            a match
              case LogClose.TimedOut(delivery, counts) =>
                assert(delivery.timedOut && delivery.accepted == 2)
                val pending = if writing then 1L else 0L
                assert(counts(name("healthy")) == SinkCounts(2L - pending, 0, pending))
                assert(
                  counts(name("gate")) == SinkCounts(if writing then 0 else 2, 0, 2L * pending)
                )
                assert(counts(name("bad")) == SinkCounts(0, 2, 0))
              case _ => fail("close should time out")
        }
      }
  }
end DeliveryContract
