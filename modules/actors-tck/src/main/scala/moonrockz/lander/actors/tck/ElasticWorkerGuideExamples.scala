package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit

/** Cross-compiled examples published verbatim in `website/docs/journeys/elastic-workers.md`. */
object ElasticWorkerGuideExamples:
  // example:elastic-keyed-pool
  final case class KeyedSummary(
      selectedSlot: SlotId,
      atlasAnswer: String,
      lunaAnswer: String,
      metrics: PoolMetrics
  )

  def runElasticKeyedPool(
      platform: ManagedWorkerPlatform
  ): KeyedSummary < (Async & Scope & Abort[Any]) =
    for
      minSlots <- Abort.get(PoolSize.of(1))
      maxSlots <- Abort.get(PoolSize.of(2))
      threshold <- Abort.get(TimeLimit.ofMillis(10))
      cooldown <- Abort.get(TimeLimit.ofMillis(20))
      idle <- Abort.get(TimeLimit.ofMillis(30_000))
      elastic <- Abort.get(ElasticPolicy.of(minSlots, maxSlots, threshold, cooldown, idle))
      limits <- Abort.get(QueueLimits.of(pending = 4, waiters = 2))
      restarts <- Abort.get(RestartCount.of(3))
      window <- Abort.get(TimeLimit.ofMillis(60_000))
      backoff <- Abort.get(TimeLimit.ofMillis(50))
      budget <- Abort.get(RestartBudget.of(restarts, window, Vector(backoff)))
      spec = WorkerSpec.default
        .withRestartPolicy(RestartPolicy.Transient)
        .withRestartBudget(budget)
      dispatch = DispatchPolicy.Keyed[String](
        hash = key => KeyHash.fnv1a64(key),
        sameKey = _ == _
      )
      slot0 <- Abort.get(SlotId.of(0))
      slot1 <- Abort.get(SlotId.of(1))
      membership <- Abort.get(Membership.of(Vector(slot0, slot1)))
      selected = membership.select(KeyHash.fnv1a64("atlas"))
      pool <- platform.managedPool[String, String](
        sizing = PoolSizing.Elastic(elastic),
        dispatch = dispatch,
        limits = limits,
        spec = spec
      ) { slot =>
        ManagedSession.inMemory[String, String]((_, key) => s"${slot.value}:$key")
      }
      atlas <- pool.call("atlas", priority = CallPriority.Interactive)
      luna <- pool.call("luna", priority = CallPriority.Batch)
      snap <- pool.metrics
      _ <- pool.shutdown
    yield KeyedSummary(selected, atlas, luna, snap)
  // end:elastic-keyed-pool

  // example:first-available-deadlines
  final case class AvailableSummary(
      interactive: Int,
      batch: Int,
      expiredPhase: Option[ExpiryPhase]
  )

  def runFirstAvailableWithDeadlines(
      platform: ManagedWorkerPlatform
  ): AvailableSummary < (Async & Scope & Abort[Any]) =
    for
      size <- Abort.get(PoolSize.of(2))
      limits <- Abort.get(QueueLimits.of(pending = 4, waiters = 2))
      pool <- platform.managedPool[Int, Int](
        sizing = PoolSizing.Fixed(size),
        dispatch = DispatchPolicy.FirstAvailable,
        limits = limits
      ) { _ =>
        ManagedSession.inMemory[Int, Int]((_, n) => n * 10)
      }
      cutoff <- Clock.deadline(100.millis)
      budget <- Clock.deadline(1.second)
      fast <- pool.call(
        2,
        priority = CallPriority.Interactive,
        admission = AdmissionPolicy.WaitUntil(cutoff),
        deadline = Some(budget)
      )
      normal <- pool.call(4, priority = CallPriority.Batch)
      alreadyPast <- Clock.deadline(Duration.Zero)
      expired <- Abort.run[ManagedPoolError](pool.call(9, deadline = Some(alreadyPast)))
      _ <- pool.shutdown
      phase = expired.failure.toOption.collect { case ManagedPoolError.Expired(p) => p }
    yield AvailableSummary(fast, normal, phase)
  // end:first-available-deadlines

  // example:named-service-directory
  final case class DirectorySummary(
      services: Vector[ServiceName],
      searchReply: String,
      renderReply: String,
      unknownMissing: Boolean
  )

  def runNamedServiceDirectory(
      platform: ManagedWorkerPlatform
  ): DirectorySummary < (Async & Scope & Abort[Any]) =
    for
      size <- Abort.get(PoolSize.of(1))
      limits <- Abort.get(QueueLimits.of(pending = 2, waiters = 1))
      searchPool <- platform.managedPool[String, String](
        PoolSizing.Fixed(size),
        DispatchPolicy.FirstAvailable,
        limits
      )(_ => ManagedSession.inMemory[String, String]((_, q) => s"search:$q"))
      renderPool <- platform.managedPool[String, String](
        PoolSizing.Fixed(size),
        DispatchPolicy.FirstAvailable,
        limits
      )(_ => ManagedSession.inMemory[String, String]((_, q) => s"render:$q"))
      searchName <- Abort.get(ServiceName.parse("search"))
      renderName <- Abort.get(ServiceName.parse("render"))
      missingName <- Abort.get(ServiceName.parse("billing"))
      directory <- Abort.get(
        ServiceDirectory.of(Vector(searchName -> searchPool, renderName -> renderPool))
      )
      searchReply <- directory.call(searchName, "actors")
      renderReply <- directory.call(renderName, "report")
      missing <- Abort.run[ServiceCallError](directory.call(missingName, "invoice"))
      names = directory.services
      _ <- directory.shutdown
    yield DirectorySummary(
      services = names,
      searchReply = searchReply,
      renderReply = renderReply,
      unknownMissing = missing.failure.contains(ServiceCallError.UnknownService(missingName))
    )
  // end:named-service-directory
end ElasticWorkerGuideExamples
