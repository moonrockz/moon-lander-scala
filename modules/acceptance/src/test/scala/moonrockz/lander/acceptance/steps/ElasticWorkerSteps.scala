package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.{Waits, must}

final class ElasticWorkerSteps extends ScalaDsl with EN:
  private def size(n: Int): PoolSize = must(PoolSize.of(n))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def retries(n: Int): RetryCount = must(RetryCount.of(n))
  private def missed(n: Int): MissedProbeLimit = must(MissedProbeLimit.of(n))
  private def restartCount(n: Int): RestartCount = must(RestartCount.of(n))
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

  private def countOf(n: Int): ActorCount =
    var c = ActorCount.zero
    var i = 0
    while i < n do
      c = c.increment
      i += 1
    c

  final private case class CoalesceObservation(
      sharedInvocationCount: ActorCount,
      sharedReplyA: String,
      sharedReplyB: String,
      distinctReply: String,
      shortExpiredPhase: Option[ExpiryPhase],
      cancelledAllSkipped: Boolean
  )

  final private case class ProgressiveObservation(
      orderedPartials: Vector[String],
      finalReply: String,
      lateAfterTimeoutCount: ActorCount,
      timeoutPhase: Option[ExpiryPhase]
  )

  final private case class RetryObservation(
      noRetryAttempts: ActorCount,
      noRetryFailed: Boolean,
      recoveredReply: String,
      recoveredAttempts: ActorCount,
      nonRetryableAttempts: ActorCount,
      panicAttempts: ActorCount,
      panicPreserved: Boolean,
      deadlineExceededPhase: Option[ExpiryPhase]
  )

  final private case class HeartbeatObservation(
      defaultLocalProbes: ActorCount,
      killBeforeUnexpectedExit: Boolean,
      replacementReply: Int,
      replacementStarts: ActorCount
  )

  private var policyObs = Option.empty[PolicyRendezvousObservation]
  private var elasticObs = Option.empty[ElasticHandoffObservation]
  private var superviseObs = Option.empty[SupervisionStopObservation]
  private var directoryObs = Option.empty[DirectoryObservation]
  private var coalesceObs = Option.empty[CoalesceObservation]
  private var progressiveObs = Option.empty[ProgressiveObservation]
  private var retryObs = Option.empty[RetryObservation]
  private var heartbeatObs = Option.empty[HeartbeatObservation]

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

  When(
    """equivalent reads wait behind an active call on a coalescing pool alongside distinct contexts and independent expirations"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    coalesceObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { clock =>
            Scope.run {
              Abort
                .run[Any] {
                  for
                    holdStarted <- Fiber.Promise.init[Unit, Any]
                    holdRelease <- Fiber.Promise.init[Unit, Any]
                    hold2Started <- Fiber.Promise.init[Unit, Any]
                    hold2Release <- Fiber.Promise.init[Unit, Any]
                    invoked <- AtomicRef.init(Vector.empty[String])
                    pool <- Actors.managedPoolWithCoalescing[String, String](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(4, 1),
                      coalesce = (a, b) => a == b
                    )(_ =>
                      ManagedSession.inMemory[String, String]((_, req) =>
                        invoked.updateAndGet(_ :+ req).andThen {
                          req match
                            case "hold" =>
                              holdStarted.completeUnitDiscard.andThen(holdRelease.get).andThen("h1")
                            case "hold2" =>
                              hold2Started.completeUnitDiscard
                                .andThen(hold2Release.get)
                                .andThen("h2")
                            case other => s"ok:$other"
                        }
                      )
                    )
                    active <- Fiber.init(pool.call("hold"))
                    _ <- holdStarted.get
                    r1 <- Fiber.init(pool.call("alice:v1"))
                    _ <- await(pool.metrics.map(_.pending.value == 1))
                    r2 <- Fiber.init(pool.call("alice:v1"))
                    _ <- await(pool.metrics.map(_.pending.value == 2))
                    shortDl <- Clock.deadline(10.millis)
                    rExp <- Fiber.init(
                      Abort.run[ManagedPoolError](pool.call("alice:v1", deadline = Some(shortDl)))
                    )
                    _ <- await(pool.metrics.map(_.pending.value == 3))
                    rBob <- Fiber.init(pool.call("bob:v1"))
                    _ <- await(pool.metrics.map(_.pending.value == 4))
                    _ <- clock.advance(ms(10))
                    expOut <- rExp.get
                    _ <- holdRelease.completeUnitDiscard
                    _ <- active.get
                    a1 <- r1.get
                    a2 <- r2.get
                    bob <- rBob.get
                    seenAfterFirst <- invoked.get

                    // Cancelling ALL waiting recipients on a coalesced entry skips invocation completely.
                    active2 <- Fiber.init(pool.call("hold2"))
                    _ <- hold2Started.get
                    c1 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("cancelled-read")))
                    _ <- await(pool.metrics.map(_.pending.value == 1))
                    c2 <- Fiber.init(Abort.run[ManagedPoolError](pool.call("cancelled-read")))
                    _ <- await(pool.metrics.map(_.pending.value == 2))
                    _ <- c1.interruptAwait
                    _ <- c2.interruptAwait
                    _ <- await(pool.metrics.map(_.pending.value == 0))
                    _ <- hold2Release.completeUnitDiscard
                    _ <- active2.get
                    seenFinal <- invoked.get
                    _ <- pool.shutdown
                  yield CoalesceObservation(
                    sharedInvocationCount = countOf(seenAfterFirst.count(_ == "alice:v1")),
                    sharedReplyA = a1,
                    sharedReplyB = a2,
                    distinctReply = bob,
                    shortExpiredPhase = expOut.failure.toOption.collect {
                      case ManagedPoolError.Expired(p) => p
                    },
                    cancelledAllSkipped = !seenFinal.contains("cancelled-read")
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
    """equivalent waiting reads share one invocation, distinct contexts stay separate, and cancelling the last shared reader skips invocation"""
  ) { () =>
    val obs = coalesceObs.getOrElse(throw new AssertionError("missing coalesce observation"))
    assert(obs.sharedInvocationCount.value == 1)
    assert(obs.sharedReplyA == "ok:alice:v1" && obs.sharedReplyB == "ok:alice:v1")
    assert(obs.distinctReply == "ok:bob:v1")
    assert(obs.shortExpiredPhase.contains(ExpiryPhase.Queued))
    assert(obs.cancelledAllSkipped)
  }

  When(
    """a progressive worker emits ordered partial updates before replying and another timed-out session emits a late buffered update"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    progressiveObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { clock =>
            Scope.run {
              Abort
                .run[Any] {
                  val partials1 = scala.collection.mutable.ArrayBuffer.empty[String]
                  val partials2 = scala.collection.mutable.ArrayBuffer.empty[String]
                  for
                    capturedEmit <- Fiber.Promise.init[String => Unit, Any]
                    p1 <- Actors.progressivePool[String, String, String](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(2, 1)
                    )(_ =>
                      ProgressiveSession.inMemory[String, String, String]((_, req, emit) =>
                        Sync.defer {
                          emit(s"$req:step-1")
                          emit(s"$req:step-2")
                          emit(s"$req:step-3")
                          s"$req:done"
                        }
                      )
                    )
                    reply1 <- p1.call(
                      "build",
                      onPartial = p => partials1.synchronized { val _ = partials1 += p }
                    )
                    _ <- p1.shutdown

                    p2 <- Actors.progressivePool[String, String, String](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(2, 1)
                    )(_ =>
                      ProgressiveSession.inMemory[String, String, String]((_, _, emit) =>
                        Sync
                          .defer(emit("before-timeout"))
                          .andThen(capturedEmit.completeDiscard(Result.succeed(emit)))
                          .andThen(Async.never)
                      )
                    )
                    dl <- Clock.deadline(15.millis)
                    slow <- Fiber.init(
                      Abort.run[ManagedPoolError](
                        p2.call(
                          "slow",
                          onPartial = p => partials2.synchronized { val _ = partials2 += p },
                          deadline = Some(dl)
                        )
                      )
                    )
                    emit <- capturedEmit.get
                    _ <- clock.advance(ms(15))
                    out2 <- slow.get
                    beforeLate <- Sync.defer(partials2.synchronized(partials2.length))
                    _ <- Sync.defer(emit("after-timeout"))
                    afterLate <- Sync.defer(partials2.synchronized(partials2.length))
                    _ <- p2.shutdown
                  yield ProgressiveObservation(
                    orderedPartials = partials1.toVector,
                    finalReply = reply1,
                    lateAfterTimeoutCount = countOf(afterLate - beforeLate),
                    timeoutPhase = out2.failure.toOption.collect {
                      case ManagedPoolError.Expired(p) => p
                    }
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
    """the caller receives ordered partial updates before the final reply and late post-terminal updates are dropped"""
  ) { () =>
    val obs = progressiveObs.getOrElse(throw new AssertionError("missing progressive observation"))
    assert(obs.orderedPartials == Vector("build:step-1", "build:step-2", "build:step-3"))
    assert(obs.finalReply == "build:done")
    assert(obs.lateAfterTimeoutCount == ActorCount.zero)
    assert(obs.timeoutPhase.contains(ExpiryPhase.Execution))
  }

  When(
    """a call fails under default NoRetry and idempotent calls encounter transient, non-retryable, and panic failures under a deadline"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    val transientErr = new RuntimeException("transient")
    val fatalErr = new IllegalArgumentException("fatal")
    val panicErr = new IllegalStateException("bug")
    val budget = must(RetryBudget.of(retries(2), Vector(ms(15), ms(30))))
    val policy = WorkerRetryPolicy.Idempotent(
      budget,
      {
        case ManagedPoolError.Failed(err) => err eq transientErr
        case _ => false
      }
    )
    retryObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { clock =>
            Scope.run {
              Abort
                .run[Any] {
                  for
                    attempts <- AtomicInt.init(0)
                    released <- AtomicInt.init(0)
                    pool <- Actors.managedPool[String, String](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(4, 1),
                      spec = WorkerSpec.default.withRestartPolicy(RestartPolicy.Temporary)
                    )(_ =>
                      ManagedSession.inMemory[String, String](
                        invoke = (_, req) =>
                          attempts.incrementAndGet.map { n =>
                            req match
                              case "no-retry" => Abort.fail(transientErr)
                              case "recover" =>
                                if n == 1 then Abort.fail(transientErr) else s"recovered-$n"
                              case "fatal" => Abort.fail(fatalErr)
                              case "panic" => Abort.panic(panicErr)
                              case "short-dl" => Abort.fail(transientErr)
                              case other => other
                          },
                        release = () => released.incrementAndGet.unit
                      )
                    )
                    // 1. Default NoRetry
                    _ <- attempts.set(0)
                    noRetryRes <- Abort.run[ManagedPoolError](pool.call("no-retry"))
                    noRetryCount <- attempts.get
                    _ <- await(released.get.map(_ == 1))

                    // 2. Transient recovery within budget
                    _ <- attempts.set(0)
                    r2Start <- released.get
                    recFiber <- Fiber.init(
                      Abort.run[ManagedPoolError](pool.callWithRetry("recover", policy))
                    )
                    _ <- await(released.get.map(_ == r2Start + 1))
                    _ <- clock.awaitPending()
                    _ <- clock.advance(ms(15))
                    recRes <- recFiber.get
                    recCount <- attempts.get

                    // 3. Non-retryable stops immediately
                    _ <- attempts.set(0)
                    r3Start <- released.get
                    _ <- Abort.run[ManagedPoolError](pool.callWithRetry("fatal", policy))
                    nonRetryCount <- attempts.get
                    _ <- await(released.get.map(_ == r3Start + 1))

                    // 4. Panic stops immediately without entering classifier
                    _ <- attempts.set(0)
                    r4Start <- released.get
                    panicRes <- Abort.run[ManagedPoolError](pool.callWithRetry("panic", policy))
                    panicCount <- attempts.get
                    _ <- await(released.get.map(_ == r4Start + 1))

                    // 5. Absolute deadline shorter than backoff fails with Expired(Queued)
                    _ <- attempts.set(0)
                    shortDl <- Clock.deadline(5.millis)
                    dlRes <- Abort.run[ManagedPoolError](
                      pool.callWithRetry("short-dl", policy, deadline = Some(shortDl))
                    )
                    _ <- pool.shutdown
                  yield RetryObservation(
                    noRetryAttempts = countOf(noRetryCount),
                    noRetryFailed =
                      noRetryRes.failure.contains(ManagedPoolError.Failed(transientErr)),
                    recoveredReply = recRes.getOrElse(""),
                    recoveredAttempts = countOf(recCount),
                    nonRetryableAttempts = countOf(nonRetryCount),
                    panicAttempts = countOf(panicCount),
                    panicPreserved = panicRes.panic.contains(panicErr),
                    deadlineExceededPhase = dlRes.failure.toOption.collect {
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
    """NoRetry never replays, transient failures recover within budget and deadline, and non-retryable or panic failures stop immediately"""
  ) { () =>
    val obs = retryObs.getOrElse(throw new AssertionError("missing retry observation"))
    assert(obs.noRetryAttempts.value == 1 && obs.noRetryFailed)
    assert(obs.recoveredReply == "recovered-2" && obs.recoveredAttempts.value == 2)
    assert(obs.nonRetryableAttempts.value == 1)
    assert(obs.panicAttempts.value == 1 && obs.panicPreserved)
    assert(obs.deadlineExceededPhase.contains(ExpiryPhase.Queued))
  }

  When(
    """a default local pool runs alongside an opt-in probed remote pool whose idle session misses consecutive heartbeats"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    heartbeatObs = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          ActorTestClock.run { clock =>
            Scope.run {
              Abort
                .run[Any] {
                  val hb = HeartbeatSpec.of(ms(10), missed(2))
                  val budget =
                    must(RestartBudget.of(restartCount(3), ms(60_000), Vector(ms(5))))

                  for
                    localProbes <- AtomicInt.init(0)
                    localPool <- Actors.managedPool[Int, Int](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(2, 1)
                    )(_ =>
                      ManagedSession
                        .inMemory[Int, Int]((_, n) => n)
                        .map(_.withProbe(() => localProbes.incrementAndGet.unit))
                    )
                    _ <- localPool.call(1)
                    _ <- clock.advance(ms(50))
                    localProbeCount <- localProbes.get
                    _ <- localPool.shutdown

                    starts <- AtomicInt.init(0)
                    remoteProbes <- AtomicInt.init(0)
                    order <- AtomicRef.init(Vector.empty[String])
                    exitSeen <- Fiber.Promise.init[Unit, Any]
                    remotePool <- Actors.managedPool[Int, Int](
                      PoolSizing.Fixed(size(1)),
                      DispatchPolicy.FirstAvailable,
                      limits(2, 1),
                      spec = WorkerSpec.default.withRestartBudget(budget).withHeartbeat(hb),
                      observe = Some {
                        case WorkerEvent.UnexpectedExit(_, _) =>
                          order
                            .updateAndGet(_ :+ "unexpected-exit")
                            .andThen(exitSeen.completeUnitDiscard)
                        case _ => ()
                      }
                    ) { _ =>
                      starts.incrementAndGet.map { gen =>
                        Fiber.Promise.init[Unit, Any].map { exitGate =>
                          ManagedSession
                            .of[Int, Int](
                              initialize = () => (),
                              invoke = (_, n) => gen * 100 + n,
                              close = () => exitGate.completeUnitDiscard,
                              kill = () =>
                                order
                                  .updateAndGet(_ :+ "kill")
                                  .andThen(exitGate.completeUnitDiscard),
                              waitExit = () => exitGate.get
                            )
                            .withProbe(() =>
                              if gen == 1 then
                                remoteProbes.incrementAndGet
                                  .andThen(Abort.fail(new RuntimeException("silent")))
                              else ()
                            )
                        }
                      }
                    }
                    _ <- remotePool.call(1)
                    _ <- clock.awaitPending(must(MessageCount.of(2)))
                    r0 <- clock.totalRegistered
                    _ <- clock.advance(ms(10))
                    // Wait for probe #1 timeout + next heartbeat registration (`J216-C15`, zero wall-clock sleeps).
                    _ <- clock.awaitRegistered(r0.increment.increment)
                    _ <- clock.advance(ms(10))
                    _ <- exitSeen.get
                    ord <- order.get
                    _ <- await(remotePool.metrics.map(_.live.value == 0))
                    _ <- clock.advance(ms(5))
                    replacement <- remotePool.call(2)
                    totalStarts <- starts.get
                    _ <- remotePool.shutdown
                  yield HeartbeatObservation(
                    defaultLocalProbes = countOf(localProbeCount),
                    killBeforeUnexpectedExit = ord == Vector("kill", "unexpected-exit"),
                    replacementReply = replacement,
                    replacementStarts = countOf(totalStarts)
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
    """the default pool sends zero probes and the probed pool kills the unresponsive session before emitting UnexpectedExit and starts a replacement on demand"""
  ) { () =>
    val obs = heartbeatObs.getOrElse(throw new AssertionError("missing heartbeat observation"))
    assert(obs.defaultLocalProbes == ActorCount.zero)
    assert(obs.killBeforeUnexpectedExit)
    assert(obs.replacementReply == 202 && obs.replacementStarts.value == 2)
  }
end ElasticWorkerSteps
