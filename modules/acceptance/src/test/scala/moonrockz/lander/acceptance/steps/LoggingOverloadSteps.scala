package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.logging.*

final class LoggingOverloadSteps extends ScalaDsl with EN:
  private def sinkName(raw: String): SinkName =
    SinkName.parse(raw).getOrElse(throw new IllegalArgumentException(s"Invalid sink name: $raw"))

  private def runKyo[A](effect: A < Async): A =
    import kyo.AllowUnsafe.embrace.danger
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(effect).map(_.block(Duration.Infinity))) match
      case Result.Success(v) => v
      case Result.Failure(e) => throw new AssertionError(s"Kyo failure: $e")
      case Result.Panic(t) => throw t

  private var recoveryResult =
    Option.empty[(Vector[(Long, String)], Vector[(Long, String)], LogClose)]
  private var timeoutResult = Option.empty[(Vector[String], LogClose)]
  private var byteReliefResult = Option.empty[(Vector[String], LogClose)]
  private var reentrantResult = Option.empty[(Delivery, Vector[String], Delivery, Vector[String])]
  private var drainResult = Option.empty[(Boolean, Boolean, LogClose, Delivery, Delivery)]

  When(
    "a stalled sink and a healthy sibling share a 3-event bounded queue and receive 5 events plus an oversized event before recovery"
  ) { () =>
    recoveryResult = Some(runKyo {
      Scope.run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          stalledOut <- AtomicRef.init(Vector.empty[(Long, String)])
          healthyOut <- AtomicRef.init(Vector.empty[(Long, String)])
          stalled = Destination(
            sinkName("stalled"),
            _.event.message,
            (r, line) =>
              (if r.sequence == 1 then entered.completeUnitDiscard.andThen(release.get)
               else Kyo.unit).andThen(stalledOut.updateAndGet(_ :+ (r.sequence, line)).unit)
          )
          healthy = Destination(
            sinkName("healthy"),
            _.event.message,
            (r, line) => healthyOut.updateAndGet(_ :+ (r.sequence, line)).unit
          )
          limits = Limits.create(3, 64, 16, 5.seconds).getOrElse(sys.error("limits"))
          session <- Session.open(Vector(stalled, healthy), limits = limits)
          _ <- session.logger.info("e1")
          _ <- entered.get
          _ <- session.logger.info("e2")
          _ <- session.logger.info("e3")
          _ <- session.logger.info("e4")
          _ <- session.logger.info("e5")
          _ <- session.logger.info("oversized-payload")
          _ <- release.completeUnitDiscard
          snapshot <- session.closeSnapshot
          s <- stalledOut.get
          h <- healthyOut.get
        yield (s, h, snapshot)
      }
    })
  }

  Then("both sinks receive the exact 3 accepted events in sequence order") { () =>
    val (s, h, _) = recoveryResult.get
    val expected = Vector(1L -> "e1", 2L -> "e2", 3L -> "e3")
    assert(s == expected, s"stalled got $s")
    assert(h == expected, s"healthy got $h")
  }

  Then("close acknowledges 2 full-queue drops and 1 oversized drop with zero unsettled records") {
    () =>
      val (_, _, snapshot) = recoveryResult.get
      snapshot match
        case LogClose.Acknowledged(d, counts) =>
          assert(d.accepted == 3 && d.written == 6 && d.full == 2 && d.oversized == 1)
          assert(counts(sinkName("stalled")) == SinkCounts(3, 0, 0))
          assert(counts(sinkName("healthy")) == SinkCounts(3, 0, 0))
        case other => throw new AssertionError(s"Expected Acknowledged, got $other")
  }

  When(
    "a healthy first sink and a stalled second sink share a 3-event bounded queue and receive 5 events until the 50ms close deadline"
  ) { () =>
    timeoutResult = Some(runKyo {
      Clock.withTimeControl { time =>
        Scope.run {
          for
            entered <- Fiber.Promise.init[Unit, Any]
            release <- Fiber.Promise.init[Unit, Any]
            healthyOut <- AtomicRef.init(Vector.empty[String])
            healthy = Destination(
              sinkName("healthy"),
              _.event.message,
              (_, line) => healthyOut.updateAndGet(_ :+ line).unit
            )
            stalled = Destination(
              sinkName("stalled"),
              _.event.message,
              (_, _) => entered.completeUnitDiscard.andThen(release.get)
            )
            limits = Limits.create(3, 4096, 1024, 50.millis).getOrElse(sys.error("limits"))
            session <- Session.open(Vector(healthy, stalled), limits = limits)
            _ <- session.logger.info("one")
            _ <- entered.get
            _ <- session.logger.info("two")
            _ <- session.logger.info("three")
            _ <- session.logger.info("four")
            _ <- session.logger.info("five")
            closing <- Fiber.init(session.closeSnapshot)
            _ <- time.awaitPendingSleepers(1)
            _ <- time.advance(50.millis, Duration.Zero)
            snapshot <- closing.get
            _ <- release.completeUnitDiscard
            h <- healthyOut.get
          yield (h, snapshot)
        }
      }
    })
  }

  Then("close times out with 1 confirmed and 2 unsettled on the healthy sink") { () =>
    val (h, snapshot) = timeoutResult.get
    assert(h == Vector("one"))
    snapshot match
      case LogClose.TimedOut(d, counts) =>
        assert(d.timedOut && d.accepted == 3 && d.written == 1)
        assert(counts(sinkName("healthy")) == SinkCounts(1, 0, 2))
      case other => throw new AssertionError(s"Expected TimedOut, got $other")
  }

  Then("the stalled sink reports 0 confirmed and 3 unsettled with 2 full-queue drops") { () =>
    val (_, snapshot) = timeoutResult.get
    snapshot match
      case LogClose.TimedOut(d, counts) =>
        assert(d.full == 2)
        assert(counts(sinkName("stalled")) == SinkCounts(0, 0, 3))
      case other => throw new AssertionError(s"Expected TimedOut, got $other")
  }

  When(
    "a failing sink and a healthy sibling share a 10-byte record limit and the failing sink breaks on the first 5-byte event"
  ) { () =>
    byteReliefResult = Some(runKyo {
      Scope.run {
        for
          healthyOut <- AtomicRef.init(Vector.empty[String])
          healthy = Destination(
            sinkName("healthy"),
            _.event.message,
            (_, line) => healthyOut.updateAndGet(_ :+ line).unit
          )
          failing = Destination(
            sinkName("failing"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("disk full"))
          )
          limits = Limits.create(4, 10, 10, 5.seconds).getOrElse(sys.error("limits"))
          session <- Session.open(Vector(healthy, failing), limits = limits)
          _ <- session.logger.info("12345")
          _ <- session.drain
          _ <- session.logger.info("12345678")
          snapshot <- session.closeSnapshot
          h <- healthyOut.get
        yield (h, snapshot)
      }
    })
  }

  Then(
    "a subsequent 8-byte event is accepted and delivered to the healthy sibling with zero oversized drops"
  ) { () =>
    val (h, snapshot) = byteReliefResult.get
    assert(h == Vector("12345", "12345678"))
    snapshot match
      case LogClose.Acknowledged(d, counts) =>
        assert(d.accepted == 2 && d.oversized == 0 && d.full == 0)
        assert(counts(sinkName("healthy")) == SinkCounts(2, 0, 0))
        assert(counts(sinkName("failing")) == SinkCounts(0, 2, 0))
      case other => throw new AssertionError(s"Expected Acknowledged, got $other")
  }

  When(
    "a failing sink notifies an observer that logs back into the same session and an error formatter logs recursively"
  ) { () =>
    reentrantResult = Some(runKyo {
      Scope.run {
        for
          obsRef <- AtomicRef.init(Option.empty[Session])
          obsLines <- AtomicRef.init(Vector.empty[String])
          broken = Destination(
            sinkName("broken"),
            _.event.message,
            (_, _) => Sync.defer(sys.error("fault"))
          )
          healthy = Destination(
            sinkName("healthy"),
            _.event.message,
            (_, line) => obsLines.updateAndGet(_ :+ line).unit
          )
          obsSession <- Session.open(
            Vector(broken, healthy),
            observer = _ =>
              obsRef.get.map {
                case Some(s) => s.logger.info("from observer")
                case None => ()
              }
          )
          _ <- obsRef.set(Some(obsSession))
          _ <- obsSession.logger.info("first")
          obsReport <- obsSession.close
          h1 <- obsLines.get
          fmtRef <- AtomicRef.init(Option.empty[Session])
          fmtLines <- AtomicRef.init(Vector.empty[String])
          sink = Destination(
            sinkName("sink"),
            _.event.message,
            (_, line) => fmtLines.updateAndGet(_ :+ line).unit
          )
          fmtSession <- Session.open(Vector(sink))
          _ <- fmtRef.set(Some(fmtSession))
          loud = new RuntimeException("boom"):
            override def toString: String =
              import kyo.AllowUnsafe.embrace.danger
              Sync.Unsafe.evalOrThrow(
                fmtRef.get.map {
                  case Some(s) => s.logger.info("from error")
                  case None => ()
                }
              )
              "LoudError"
          _ <- fmtSession.logger.write(Level.Error, "outer", error = Some(loud))
          fmtReport <- fmtSession.close
          h2 <- fmtLines.get
        yield (obsReport, h1, fmtReport, h2)
      }
    })
  }

  Then("both recursive attempts are counted in reentrant drops without blocking healthy delivery") {
    () =>
      val (obsReport, h1, fmtReport, h2) = reentrantResult.get
      assert(obsReport.reentrant == 1 && obsReport.accepted == 1 && h1 == Vector("first"))
      assert(
        fmtReport.reentrant == 1 && fmtReport.accepted == 1 && fmtReport.successful &&
          h2 == Vector("outer")
      )
  }

  When("a stalled sink blocks an in-flight event while a drain waits and close times out at 50ms") {
    () =>
      drainResult = Some(runKyo {
        Clock.withTimeControl { time =>
          Scope.run {
            for
              entered <- Fiber.Promise.init[Unit, Any]
              release <- Fiber.Promise.init[Unit, Any]
              stalled = Destination(
                sinkName("stalled"),
                _.event.message,
                (_, _) => entered.completeUnitDiscard.andThen(release.get)
              )
              limits = Limits.create(4, 4096, 1024, 50.millis).getOrElse(sys.error("limits"))
              session <- Session.open(Vector(stalled), limits = limits)
              _ <- session.logger.info("in-flight")
              _ <- entered.get
              _ <- session.logger.info("queued")
              closing <- Fiber.init(session.closeSnapshot)
              _ <- time.awaitPendingSleepers(1)
              _ <- time.advance(25.millis, Duration.Zero)
              waitingDrain <- Fiber.init(session.drain)
              _ <- time.awaitPendingSleepers(2)
              _ <- time.advance(24.millis, Duration.Zero)
              closingBefore <- closing.poll
              drainBefore <- waitingDrain.poll
              _ <- time.advance(1.millis, Duration.Zero)
              closeSnap <- closing.get
              firstDrain <- waitingDrain.get
              laterDrain <- session.drain
              _ <- release.completeUnitDiscard
            yield (closingBefore.isEmpty, drainBefore.isEmpty, closeSnap, firstDrain, laterDrain)
          }
        }
      })
  }

  Then("both the waiting drain and a subsequent drain return timedOut immediately") { () =>
    val (closingPending, drainPending, closeSnap, firstDrain, laterDrain) = drainResult.get
    assert(closingPending && drainPending)
    assert(closeSnap.isInstanceOf[LogClose.TimedOut])
    assert(firstDrain.timedOut)
    assert(laterDrain.timedOut)
  }
end LoggingOverloadSteps
