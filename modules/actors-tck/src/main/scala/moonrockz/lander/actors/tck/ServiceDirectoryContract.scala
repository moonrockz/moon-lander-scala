package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.{Waits, must}

/** Black-box public contract for named service pools and `ServiceDirectory` isolation (`R619`). */
abstract class ServiceDirectoryContract extends Test[Async]:
  def platform: ManagedWorkerPlatform

  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def limits(pending: Int, waiters: Int): QueueLimits = must(
    QueueLimits.of(pending, waiters)
  )
  private def name(text: String): ServiceName = must(ServiceName.parse(text))

  "R619 Unknown service rejected: invalid name string and unregistered service fail immediately" in check {
    val empty = must(ServiceDirectory.of[Int, Int](Vector.empty))
    val missing = name("indexing")
    assert(empty.services.isEmpty)
    assert(
      empty.lookup(missing).failure match
        case Maybe.Present(ServiceError.UnknownService(n)) => n == missing
        case _ => false
    )
    assert(ServiceName.parse("").isFailure)
    assert(ServiceName.parse("9invalid").isFailure)
    assert(ServiceName.parse("bad/name").isFailure)
    Abort.run[ServiceCallError](empty.call(missing, 1)).map { outcome =>
      assert(outcome.failure.contains(ServiceCallError.UnknownService(missing)))
    }
  }

  "R619 Duplicate service name or aliased pool rejected before dispatch (J215-9)" in check {
    val analysis = name("analysis")
    val indexing = name("indexing")
    for
      poolA <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(1, 1)
      )(_ => ManagedSession.inMemory((_, n) => n * 2))
      poolB <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(1, 1)
      )(_ => ManagedSession.inMemory((_, n) => n * 3))
    yield
      assert(
        ServiceDirectory.of(Vector(analysis -> poolA, analysis -> poolB)).failure match
          case Maybe.Present(ServiceError.DuplicateService(dup)) => dup == analysis
          case _ => false
      )
      assert(
        ServiceDirectory.of(Vector(analysis -> poolA, indexing -> poolA)).failure match
          case Maybe.Present(ServiceError.DuplicatePool(existing, dup)) =>
            existing == analysis && dup == indexing
          case _ => false
      )
    end for
  }

  "R619 Independent service isolation and clean directory shutdown" in check {
    val analysis = name("analysis")
    val indexing = name("indexing")
    val missing = name("missing")
    for
      activeGate <- Fiber.Promise.init[Unit, Any]
      releaseGate <- Fiber.Promise.init[Unit, Any]
      analysisPool <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(1, 1)
      )(_ =>
        ManagedSession.inMemory((_, n) =>
          activeGate.completeUnitDiscard.andThen(releaseGate.get).andThen(n * 2)
        )
      )
      indexingPool <- platform.managedPool[Int, Int](
        PoolSizing.Fixed(size(1)),
        DispatchPolicy.FirstAvailable,
        limits(1, 1)
      )(_ => ManagedSession.inMemory((_, n) => n * 2))
      directory = must(
        ServiceDirectory.of(Vector(analysis -> analysisPool, indexing -> indexingPool))
      )
      _ = assert(directory.services == Vector(analysis, indexing))
      _ = assert(directory.lookup(analysis).contains(analysisPool))
      // Saturate `analysis`: 1 active + 1 queued -> 3rd rejects with Overloaded.
      first <- Fiber.init(directory.call(analysis, 10))
      _ <- activeGate.get
      second <- Fiber.init(directory.call(analysis, 20))
      _ <- Waits.eventually(analysisPool.metrics)(_.pending.value >= 1)
      overloaded <- Abort.run[ServiceCallError](directory.call(analysis, 30))
      // `indexing` continues immediately without sharing queues or permits.
      idxReply <- directory.call(indexing, 21, CallPriority.Interactive)
      // Unknown service fails immediately without touching either pool.
      unknown <- Abort.run[ServiceCallError](directory.call(missing, 1, CallPriority.Interactive))
      _ <- releaseGate.completeUnitDiscard
      r1 <- first.get
      r2 <- second.get
      // Directory shutdown closes every registered pool cleanly.
      _ <- directory.shutdown
      afterAnalysis <- Abort.run[ServiceCallError](directory.call(analysis, 1))
      afterIndexing <- Abort.run[ServiceCallError](directory.call(indexing, 1))
    yield
      assert(overloaded.failure.contains(ServiceCallError.Pool(ManagedPoolError.Overloaded)))
      assert(idxReply == 42)
      assert(unknown.failure.contains(ServiceCallError.UnknownService(missing)))
      assert(r1 == 20 && r2 == 40)
      assert(afterAnalysis.failure.contains(ServiceCallError.Pool(ManagedPoolError.Stopping)))
      assert(afterIndexing.failure.contains(ServiceCallError.Pool(ManagedPoolError.Stopping)))
    end for
  }

  "R613 R614 R615 R617 R618 R619 R620 R621 R622 R623 ElasticWorkerGuideExamples execute cleanly on this platform" in check {
    for
      keyed <- ElasticWorkerGuideExamples.runElasticKeyedPool(platform)
      avail <- ElasticWorkerGuideExamples.runFirstAvailableWithDeadlines(platform)
      dir <- ElasticWorkerGuideExamples.runNamedServiceDirectory(platform)
      coal <- ElasticWorkerGuideExamples.runCoalescingAndRetry(platform)
      prog <- ElasticWorkerGuideExamples.runProgressiveAndHeartbeats(platform)
    yield
      assert(keyed.atlasAnswer.endsWith(":atlas") && keyed.lunaAnswer.endsWith(":luna"))
      assert(keyed.metrics.slots.value >= 1)
      assert(avail.interactive == 20 && avail.batch == 40)
      assert(avail.expiredPhase.contains(ExpiryPhase.Admission))
      assert(dir.services.map(_.value) == Vector("search", "render"))
      assert(dir.searchReply == "search:actors" && dir.renderReply == "render:report")
      assert(dir.unknownMissing)
      assert(
        coal.sharedReplyA == "ok:tenant-a:profile" &&
          coal.sharedReplyB == "ok:tenant-a:profile" &&
          coal.sharedInvocations == 1
      )
      assert(coal.recoveredReply == "ok:flaky-read")
      assert(prog.partials == Vector("module-a:parsed", "module-a:compiled"))
      assert(prog.finalReply == "module-a:ready" && prog.probedReply == 42 && prog.probeObserved)
  }
end ServiceDirectoryContract
