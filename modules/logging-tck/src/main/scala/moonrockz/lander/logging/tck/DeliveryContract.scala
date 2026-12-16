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
end DeliveryContract
