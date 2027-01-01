package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

class DeliveryOverloadLaws extends PropertyTest[Async]:
  final private case class OverloadCase(
      eventLimit: Int,
      recordBytes: Int,
      byteLimit: Int,
      payloadLengths: Chunk[Int],
      failSecondAt: Option[Int],
      postCloseCount: Int
  )

  private def range(min: Int, max: Int): Gen[Int] =
    Gen.oneOf((min to max)*)

  private val caseGen: Gen[OverloadCase] =
    for
      eventLimit <- range(1, 6)
      recordBytes <- range(4, 16)
      extraBytes <- range(0, 32)
      byteLimit = recordBytes + extraBytes
      firstLen <- range(1, 20)
      restLens <- Gen.list(range(1, 20)).map(_.take(12))
      failIdx <- range(0, 6)
      failSecondAt = if failIdx == 0 then None else Some(failIdx)
      postClose <- range(0, 3)
    yield OverloadCase(
      eventLimit,
      recordBytes,
      byteLimit,
      firstLen +: restLens,
      failSecondAt,
      postClose
    )

  private def sinkName(raw: String)(using Frame): SinkName =
    must(SinkName.parse(raw))
  private def custom(raw: String)(using Frame): SinkTarget = SinkTarget.Custom(sinkName(raw))

  "R76 multi-sink overload conservation, FIFO order and bounds" - forAll(caseGen) { scenario =>
    Scope.run {
      for
        release <- Fiber.Promise.init[Unit, Any]
        healthyDelivered <- AtomicRef.init(Vector.empty[(Long, Int)])
        secondSeq <- AtomicRef.init(Vector.empty[Long])
        secondWrites <- AtomicInt.init
        healthy = Destination(
          custom("healthy"),
          _.event.message,
          (r, line) => healthyDelivered.updateAndGet(_ :+ (r.sequence, line.length)).unit
        )
        second = Destination(
          custom("second"),
          _.event.message,
          (r, _) =>
            (if r.sequence == 1 then release.get else Kyo.unit).andThen {
              secondWrites.incrementAndGet.map { n =>
                if scenario.failSecondAt.contains(n) then Sync.defer(sys.error("sink fault"))
                else secondSeq.updateAndGet(_ :+ r.sequence).unit
              }
            }
        )
        limits = must(
          Limits.create(
            scenario.eventLimit,
            scenario.byteLimit.toLong,
            scenario.recordBytes.toLong,
            5.seconds
          )
        )
        session <- Session.open(Vector(healthy, second), limits = limits)
        _ <- Kyo.foreachDiscard(scenario.payloadLengths) { len =>
          val msg = "a" * len
          session.logger.receive(LogEvent.bind(Level.Information, None, msg, Vector.empty))
        }
        _ <- release.completeUnitDiscard
        snapshot <- session.close
        _ <- Kyo.foreachDiscard(1 to scenario.postCloseCount) { _ =>
          session.logger.receive(LogEvent.bind(Level.Information, None, "late", Vector.empty))
        }
        afterClose <- session.status
        hDelivered <- healthyDelivered.get
        sSeq <- secondSeq.get
      yield
        val expectedOpenAttempts = scenario.payloadLengths.size.toLong
        val hSeq = hDelivered.map(_._1)
        assert(sSeq == sSeq.sorted && sSeq.distinct == sSeq)
        assert(sSeq.forall(hSeq.contains))
        snapshot match
          case d if d.phase == SessionPhase.Closed =>
            assert(hSeq == (1L to d.accepted).toVector)
            assert(d.accepted <= scenario.eventLimit.toLong)
            assert(hDelivered.forall((_, len) => len.toLong * 2L <= scenario.recordBytes.toLong))
            assert(hDelivered.map((_, len) => len.toLong * 2L).sum <= scenario.byteLimit.toLong)
            assert(d.accepted + d.full + d.oversized + d.reentrant == expectedOpenAttempts)
            assert(afterClose.rejected == scenario.postCloseCount.toLong)
            assert(
              afterClose.accepted + afterClose.full + afterClose.oversized +
                afterClose.rejected + afterClose.reentrant ==
                expectedOpenAttempts + scenario.postCloseCount.toLong
            )
            val hc = d.counts(sinkName("healthy"))
            val sc = d.counts(sinkName("second"))
            assert(hc.confirmed == d.accepted && hc.lost == 0 && hc.unsettled == 0)
            assert(sc.confirmed + sc.lost + sc.unsettled == d.accepted)
            assert(sc.unsettled == 0 && sc.confirmed == sSeq.size.toLong)
            assert(d.written == hc.confirmed + sc.confirmed)
          case other => fail(s"expected Acknowledged, got $other")
        end match
    }
  }
end DeliveryOverloadLaws
