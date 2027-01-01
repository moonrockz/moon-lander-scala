package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}

final class ElasticWorkerSteps extends ScalaDsl with EN:
  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def limits(pending: Int, waiters: Int): QueueLimits =
    must(QueueLimits.of(pending, waiters))
  private def slot(n: Int): SlotId = must(SlotId.of(n))

  private def await(condition: => Boolean < Sync): Unit < Async =
    Waits.eventually(condition)(identity).unit

  private enum ProjectCall derives CanEqual:
    case Hold(key: String)
    case Read(key: String)

  private val atlasHash = KeyHash.of(0x890c8c80c57b984cL)
  private val lunaHash = KeyHash.of(0xb1ba25adf2988067L)

  private def keyOf(req: ProjectCall): String = req match
    case ProjectCall.Hold(k) => k
    case ProjectCall.Read(k) => k

  private val projectDispatch = DispatchPolicy.Keyed[ProjectCall](
    req => if keyOf(req) == "atlas" then atlasHash else lunaHash,
    (a, b) => keyOf(a) == keyOf(b)
  )

  final private case class PolicyRendezvousObservation(
      invertedBoundsRejected: Boolean,
      displacedOutsideAdded: Int,
      displacedOutsideRemoved: Int,
      movedOnAdd: Int
  )

  final private case class ElasticHandoffObservation(
      atlasSlot: Int,
      fencedStartedBeforeHoldFinished: Boolean,
      fencedReply: Int,
      admissionExpiredPhase: Option[ExpiryPhase],
      queuedExpiredPhase: Option[ExpiryPhase],
      executionExpiredPhase: Option[ExpiryPhase]
  )

  final private case class SupervisionStopObservation(
      exhaustedError: Option[ManagedPoolError],
      recoveredReply: Int,
      bufferedFinalReply: Int,
      freshSessionReply: Int,
      stopDuringResizeError: Option[ManagedPoolError],
      liveAfterStop: ActorCount
  )

  final private case class DirectoryObservation(
      searchOverloaded: Option[ServiceCallError],
      renderReplyUnderSearchLoad: String,
      duplicateNameError: Option[ServiceError],
      aliasedPoolError: Option[ServiceError],
      unknownServiceError: Option[ServiceCallError],
      afterShutdownError: Option[ServiceCallError]
  )

  private var policyObs = Option.empty[PolicyRendezvousObservation]
  private var elasticObs = Option.empty[ElasticHandoffObservation]
  private var superviseObs = Option.empty[SupervisionStopObservation]
  private var directoryObs = Option.empty[DirectoryObservation]

  When(
    """I validate checked elastic policy bounds and select owners for 1008 keys across slot addition and removal"""
  ) { () =>
    val inverted = ElasticPolicy.of(size(4), size(2), ms(10), ms(20), ms(100))
    val base = must(Membership.of(Vector(slot(0), slot(1), slot(2))))
    val added = must(Membership.of(Vector(slot(0), slot(1), slot(2), slot(3))))
    val removed = must(Membership.of(Vector(slot(0), slot(2))))

    var badOnAdd = 0
    var movedOnAdd = 0
    var badOnRemove = 0
    var i = 0
    while i < 1008 do
      val h = KeyHash.fnv1a64(s"project-$i")
      val b = base.select(h)
      val a = added.select(h)
      val r = removed.select(h)
      if a != b then
        movedOnAdd += 1
        if a != slot(3) then badOnAdd += 1
      if r != b && b != slot(1) then badOnRemove += 1
      i += 1
    policyObs = Some(
      PolicyRendezvousObservation(
        invertedBoundsRejected = inverted.isFailure,
        displacedOutsideAdded = badOnAdd,
        displacedOutsideRemoved = badOnRemove,
        movedOnAdd = movedOnAdd
      )
    )
  }

  Then(
    """invalid bounds are rejected cleanly and only keys mapped to the added or removed slot move"""
  ) { () =>
    val obs = policyObs.getOrElse(throw new AssertionError("missing policy observation"))
    assert(obs.invertedBoundsRejected)
    assert(obs.displacedOutsideAdded == 0)
    assert(obs.displacedOutsideRemoved == 0)
    assert(obs.movedOnAdd > 0)
  }

  When(
    """two distinct project keys contend on one elastic slot with a fenced follow-up and a first-available deadline runs"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    val policy = must(ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000)))
    elasticObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { clock =>
            Scope.run {
              Abort
                .run[Any] {
                  for
                    holdStarted <- Fiber.Promise.init[Unit, Any]
                    holdRelease <- Fiber.Promise.init[Unit, Any]
                    holdFinished <- AtomicInt.init(0)
                    fencedEarly <- AtomicInt.init(0)
                    pool <- Actors.managedPool[ProjectCall, Int](
                      PoolSizing.Elastic(policy),
                      projectDispatch,
                      limits(6, 1)
                    ) { slotId =>
                      ManagedSession.inMemory[ProjectCall, Int] { (_, req) =>
                        req match
                          case ProjectCall.Hold(_) =>
                            holdStarted.completeUnitDiscard
                              .andThen(holdRelease.get)
                              .andThen(holdFinished.incrementAndGet)
                              .andThen(slotId.value)
                          case ProjectCall.Read("luna") =>
                            holdFinished.get.map { done =>
                              if done == 0 then fencedEarly.incrementAndGet.andThen(slotId.value)
                              else slotId.value + 100
                            }
                          case ProjectCall.Read(_) =>
                            slotId.value
                      }
                    }
                    // Luna stays on slot 0 while Atlas moves to slot 1 under rendezvous hashing!
                    holdFiber <- Fiber.init(pool.call(ProjectCall.Hold("luna")))
                    _ <- holdStarted.get
                    atlasFiber <- Fiber.init(pool.call(ProjectCall.Read("atlas")))
                    fencedFiber <- Fiber.init(pool.call(ProjectCall.Read("luna")))
                    _ <- await(pool.metrics.map(_.pending.value == 2))
                    _ <- clock.advance(ms(10))
                    atlasSlot <- atlasFiber.get
                    early <- fencedEarly.get
                    _ <- holdRelease.completeUnitDiscard
                    _ <- holdFiber.get
                    fencedReply <- fencedFiber.get
                    _ <- pool.shutdown

                    // Also exercise FirstAvailable admission, queued, and execution deadline phases (`J215-C13`).
                    availHoldStart <- Fiber.Promise.init[Unit, Any]
                    availHoldEnd <- Fiber.Promise.init[Unit, Any]
                    execStarted <- Fiber.Promise.init[Unit, Any]
                    availPool <- Actors.managedPool[Int, Int](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(1, 1)
                    )(_ =>
                      ManagedSession.inMemory[Int, Int]((_, n) =>
                        if n == 1 then
                          availHoldStart.completeUnitDiscard.andThen(availHoldEnd.get).andThen(1)
                        else if n == 4 then
                          execStarted.completeUnitDiscard.andThen(Async.sleep(10.millis)).andThen(4)
                        else n
                      )
                    )
                    a1 <- Fiber.init(availPool.call(1))
                    _ <- availHoldStart.get
                    queuedDl <- Clock.deadline(10.millis)
                    a2 <- Fiber.init(
                      Abort.run[ManagedPoolError](availPool.call(2, deadline = Some(queuedDl)))
                    )
                    _ <- await(availPool.metrics.map(_.pending.value == 1))
                    admCut <- Clock.deadline(5.millis)
                    a3 <- Fiber.init(
                      Abort.run[ManagedPoolError](
                        availPool.call(3, admission = AdmissionPolicy.WaitUntil(admCut))
                      )
                    )
                    _ <- await(availPool.metrics.map(_.waiting.value == 1))
                    _ <- clock.advance(ms(5))
                    admOut <- a3.get
                    _ <- clock.advance(ms(5))
                    queuedOut <- a2.get
                    _ <- availHoldEnd.completeUnitDiscard
                    _ <- a1.get
                    execDl <- Clock.deadline(10.millis)
                    a4 <- Fiber.init(
                      Abort.run[ManagedPoolError](availPool.call(4, deadline = Some(execDl)))
                    )
                    _ <- execStarted.get
                    _ <- clock.advance(ms(10))
                    execOut <- a4.get
                    _ <- availPool.shutdown
                  yield ElasticHandoffObservation(
                    atlasSlot = atlasSlot,
                    fencedStartedBeforeHoldFinished = early > 0,
                    fencedReply = fencedReply,
                    admissionExpiredPhase = admOut.failure.toOption.collect {
                      case ManagedPoolError.Expired(p) => p
                    },
                    queuedExpiredPhase = queuedOut.failure.toOption.collect {
                      case ManagedPoolError.Expired(p) => p
                    },
                    executionExpiredPhase = execOut.failure.toOption.collect {
                      case ManagedPoolError.Expired(p) => p
                    }
                  )
                }
                .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
            }
          }
        }
        .getOrThrow
    )
  }

  Then(
    """the pool grows to separate the second key, fences the same key until the in-flight call settles, and reports exact deadline expiry phases"""
  ) { () =>
    val obs = elasticObs.getOrElse(throw new AssertionError("missing elastic observation"))
    assert(obs.atlasSlot == 1)
    assert(!obs.fencedStartedBeforeHoldFinished)
    assert(obs.fencedReply >= 100)
    assert(obs.admissionExpiredPhase.contains(ExpiryPhase.Admission))
    assert(obs.queuedExpiredPhase.contains(ExpiryPhase.Queued))
    assert(obs.executionExpiredPhase.contains(ExpiryPhase.Execution))
  }

  When(
    """a supervised worker exhausts and ages out its restart budget, delivers a buffered reply after exit, and shuts down during active resize"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    val boom = new RuntimeException("worker fault")
    superviseObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { clock =>
            Scope.run {
              Abort
                .run[Any] {
                  val budget =
                    must(RestartBudget.of(must(RestartCount.of(1)), ms(100), Vector(ms(10))))
                  for
                    // 1. Restart exhaustion and age-out recovery
                    p1 <- Actors.managedPool[Int, Int](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(2, 1),
                      spec = WorkerSpec.default.withRestartBudget(budget)
                    )(_ =>
                      ManagedSession
                        .inMemory[Int, Int]((_, n) => if n < 0 then Abort.fail(boom) else n * 3)
                    )
                    _ <- Abort.run[ManagedPoolError](p1.call(-1))
                    exhausted <- Abort.run[ManagedPoolError](p1.call(1))
                    _ <- clock.advance(ms(100))
                    recovered <- p1.call(7)
                    _ <- p1.shutdown

                    // 2. Buffered final reply after exit before next session
                    starts <- AtomicInt.init(0)
                    exitNow <- Fiber.Promise.init[Unit, Any]
                    replyNow <- Fiber.Promise.init[Unit, Any]
                    p2 <- Actors.managedPool[Int, Int](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(2, 1),
                      spec = WorkerSpec.default.withRestartBudget(
                        must(RestartBudget.of(must(RestartCount.of(3)), ms(10_000), Vector(ms(10))))
                      )
                    ) { _ =>
                      for
                        gen <- starts.incrementAndGet
                        exited <- Fiber.Promise.init[Unit, Any]
                      yield ManagedSession.of[Int, Int](
                        initialize = () => (),
                        invoke = (_, n) =>
                          if gen == 1 then
                            exitNow.completeUnitDiscard.andThen(replyNow.get).andThen(n * 10)
                          else n * 100,
                        close = () => exited.completeUnitDiscard,
                        kill = () => exited.completeUnitDiscard,
                        waitExit = () =>
                          if gen == 1 then exitNow.get.andThen(exited.completeUnitDiscard)
                          else exited.get
                      )
                    }
                    f1 <- Fiber.init(p2.call(2))
                    _ <- exitNow.get
                    _ <- await(p2.metrics.map(_.live.value == 0))
                    _ <- replyNow.completeUnitDiscard
                    buffered <- f1.get
                    f2 <- Fiber.init(p2.call(3))
                    _ <- await(p2.metrics.map(_.pending.value == 1))
                    _ <- clock.advance(ms(10))
                    fresh <- f2.get
                    _ <- p2.shutdown

                    // 3. Shutdown during active resize
                    resizePolicy = must(
                      ElasticPolicy.of(size(1), size(2), ms(10), ms(20), ms(30_000))
                    )
                    holdOn0 <- Fiber.Promise.init[Unit, Any]
                    growInit <- Fiber.Promise.init[Unit, Any]
                    p3 <- Actors.managedPool[ProjectCall, Int](
                      PoolSizing.Elastic(resizePolicy),
                      projectDispatch,
                      limits(4, 1)
                    ) { slotId =>
                      ManagedSession.inMemory[ProjectCall, Int](
                        invoke = (_, _) => holdOn0.completeUnitDiscard.andThen(Async.never),
                        initialize = () =>
                          if slotId.value == 1 then
                            growInit.completeUnitDiscard.andThen(Async.never)
                          else ()
                      )
                    }
                    active <- Fiber
                      .init(Abort.run[ManagedPoolError](p3.call(ProjectCall.Hold("atlas"))))
                    _ <- holdOn0.get
                    waiting <- Fiber
                      .init(Abort.run[ManagedPoolError](p3.call(ProjectCall.Read("luna"))))
                    _ <- await(p3.metrics.map(_.pending.value == 1))
                    _ <- clock.advance(ms(10))
                    _ <- growInit.get
                    _ <- p3.shutdown
                    activeErr <- active.get
                    _ <- waiting.get
                    afterMetrics <- p3.metrics
                  yield SupervisionStopObservation(
                    exhaustedError = exhausted.failure.toOption,
                    recoveredReply = recovered,
                    bufferedFinalReply = buffered,
                    freshSessionReply = fresh,
                    stopDuringResizeError = activeErr.failure.toOption,
                    liveAfterStop = afterMetrics.live
                  )
                  end for
                }
                .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
            }
          }
        }
        .getOrThrow
    )
  }

  Then(
    """restart exhaustion recovers after the window, the buffered reply succeeds before a fresh session starts, and shutdown settles callers cleanly with zero leaked sessions"""
  ) { () =>
    val obs = superviseObs.getOrElse(throw new AssertionError("missing supervision observation"))
    assert(obs.exhaustedError.contains(ManagedPoolError.RestartBudgetExhausted))
    assert(obs.recoveredReply == 21)
    assert(obs.bufferedFinalReply == 20)
    assert(obs.freshSessionReply == 300)
    assert(obs.stopDuringResizeError.contains(ManagedPoolError.Stopping))
    assert(obs.liveAfterStop == ActorCount.zero)
  }

  When(
    """I register independent search and render pools in a ServiceDirectory, test duplicate and aliased rejections, and shut down the directory"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    val searchName = must(ServiceName.parse("search"))
    val renderName = must(ServiceName.parse("render"))
    val aliasName = must(ServiceName.parse("search-alias"))
    val missingName = must(ServiceName.parse("billing"))
    directoryObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          Scope.run {
            Abort
              .run[Any] {
                for
                  holdStarted <- Fiber.Promise.init[Unit, Any]
                  holdRelease <- Fiber.Promise.init[Unit, Any]
                  searchPool <- Actors.managedPool[String, String](
                    PoolSizing.Fixed(size(1)),
                    DispatchPolicy.FirstAvailable,
                    limits(1, 1)
                  )(_ =>
                    ManagedSession.inMemory[String, String]((_, q) =>
                      if q == "slow" then
                        holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("done")
                      else s"search:$q"
                    )
                  )
                  renderPool <- Actors.managedPool[String, String](
                    PoolSizing.Fixed(size(1)),
                    DispatchPolicy.FirstAvailable,
                    limits(2, 1)
                  )(_ => ManagedSession.inMemory[String, String]((_, q) => s"render:$q"))
                  dupName = ServiceDirectory
                    .of(Vector(searchName -> searchPool, searchName -> renderPool))
                  aliased = ServiceDirectory
                    .of(Vector(searchName -> searchPool, aliasName -> searchPool))
                  dir <- Abort.get(
                    ServiceDirectory.of(Vector(searchName -> searchPool, renderName -> renderPool))
                  )
                  slow <- Fiber.init(dir.call(searchName, "slow"))
                  _ <- holdStarted.get
                  queued <- Fiber.init(dir.call(searchName, "queued"))
                  _ <- await(searchPool.metrics.map(_.pending.value == 1))
                  overloaded <- Abort.run[ServiceCallError](dir.call(searchName, "overflow"))
                  rendered <- dir.call(renderName, "ok")
                  unknown <- Abort.run[ServiceCallError](dir.call(missingName, "x"))
                  _ <- holdRelease.completeUnitDiscard
                  _ <- slow.get
                  _ <- queued.get
                  _ <- dir.shutdown
                  afterStop <- Abort.run[ServiceCallError](dir.call(renderName, "late"))
                yield DirectoryObservation(
                  searchOverloaded = overloaded.failure.toOption,
                  renderReplyUnderSearchLoad = rendered,
                  duplicateNameError = dupName.failure.toOption,
                  aliasedPoolError = aliased.failure.toOption,
                  unknownServiceError = unknown.failure.toOption,
                  afterShutdownError = afterStop.failure.toOption
                )
              }
              .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
          }
        }
        .getOrThrow
    )
  }

  Then(
    """overload in search does not block render, duplicate names and aliased pools are rejected, unknown services fail cleanly, and shutdown closes every registered pool"""
  ) { () =>
    val obs = directoryObs.getOrElse(throw new AssertionError("missing directory observation"))
    assert(obs.searchOverloaded.contains(ServiceCallError.Pool(ManagedPoolError.Overloaded)))
    assert(obs.renderReplyUnderSearchLoad == "render:ok")
    assert(obs.duplicateNameError.exists(_.isInstanceOf[ServiceError.DuplicateService]))
    assert(obs.aliasedPoolError.exists(_.isInstanceOf[ServiceError.DuplicatePool]))
    assert(obs.unknownServiceError.exists(_.isInstanceOf[ServiceCallError.UnknownService]))
    assert(obs.afterShutdownError.contains(ServiceCallError.Pool(ManagedPoolError.Stopping)))
  }
end ElasticWorkerSteps
