package moonrockz.lander.actors

import kyo.*
import scala.util.control.NonFatal

/** Worker session capable of emitting zero or more ordered typed partial updates `P` during an
  * active call before returning the final reply `A` (`R621`).
  */
final class ProgressiveSession[Q, P, A] private (
    val initialize: () => Unit < (Async & Abort[Throwable]),
    val invoke: (CallId, Q, P => Unit) => A < (Async & Abort[Throwable]),
    val close: () => Unit < Sync,
    val kill: () => Unit < Sync,
    val waitExit: () => Unit < Async,
    val probe: Option[() => Unit < (Async & Abort[Throwable])]
):
  /** Return a copy of this progressive session with an opt-in idle liveness probe (`R623`). */
  def withProbe(probe: () => Unit < (Async & Abort[Throwable])): ProgressiveSession[Q, P, A] =
    new ProgressiveSession(initialize, invoke, close, kill, waitExit, Some(probe))

object ProgressiveSession:
  private enum Lifecycle derives CanEqual:
    case Open, Releasing, Closed

  /** Construct a progressive session with explicit lifecycle callbacks. */
  def of[Q, P, A](
      initialize: () => Unit < (Async & Abort[Throwable]),
      invoke: (CallId, Q, P => Unit) => A < (Async & Abort[Throwable]),
      close: () => Unit < Sync,
      kill: () => Unit < Sync,
      waitExit: () => Unit < Async
  ): ProgressiveSession[Q, P, A] =
    new ProgressiveSession(initialize, invoke, close, kill, waitExit, None)

  /** Construct a signal-backed in-memory progressive session whose `close` and `kill` run `release`
    * at most once inside an uninterruptible owner and wake every concurrent `waitExit` observer.
    */
  def inMemory[Q, P, A](
      invoke: (CallId, Q, P => Unit) => A < (Async & Abort[Throwable]),
      initialize: () => Unit < (Async & Abort[Throwable]) = () => (),
      release: () => Unit < Sync = () => ()
  ): ProgressiveSession[Q, P, A] < Sync =
    Sync.defer {
      val exited = new SharedSignal[Unit]
      var state: Lifecycle = Lifecycle.Open
      val stopOnce: () => Unit < Sync = () =>
        Sync.Unsafe.defer {
          val shouldRelease = exited.synchronized {
            state match
              case Lifecycle.Open =>
                state = Lifecycle.Releasing
                true
              case Lifecycle.Releasing | Lifecycle.Closed => false
          }
          if shouldRelease then
            val _ = Fiber.Unsafe.init(
              Sync.ensure(
                Sync.Unsafe.defer {
                  exited.synchronized {
                    state = Lifecycle.Closed
                  }
                  exited.completeDiscard(())
                }
              )(Abort.run[Throwable](Sync.defer(release())).unit)
            )
        }
      new ProgressiveSession(initialize, invoke, stopOnce, stopOnce, () => exited.await, None)
    }
end ProgressiveSession

/** Supervised, bounded progressive worker pool emitting ordered partial updates `P` before the
  * final reply `A` (`R621`). Callbacks supplied via `onPartial` MUST be quick and nonblocking.
  */
trait ProgressivePool[Q, P, A]:
  def call(
      request: Q,
      onPartial: P => Unit,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError])

  def callWithRetry(
      request: Q,
      onPartial: P => Unit,
      retry: WorkerRetryPolicy,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError])

  def metrics: PoolMetrics < Sync

  def shutdown: Unit < Async
end ProgressivePool

/** Shared opt-in idempotent retry runner (`R622`, `J216-A8`, `J216-A9`, `J216-A10`, `J216-A15`). */
private[actors] object RetryRunner:
  private enum BackoffOutcome derives CanEqual:
    case Elapsed
    case PoolSealed

  private def safeRetryable(
      predicate: ManagedPoolError => Boolean,
      err: ManagedPoolError
  ): Boolean =
    try predicate(err)
    catch case NonFatal(_) => false

  private def remainingOf(deadline: Option[Clock.Deadline])(using AllowUnsafe): Duration =
    deadline.fold(Duration.Infinity)(_.unsafe.timeLeft())

  def run[A](
      retry: WorkerRetryPolicy,
      deadline: Option[Clock.Deadline],
      clock: ActorClock,
      admissionSealed: Option[SharedSignal[Unit]],
      onDeadlineExpired: () => Unit < Sync,
      beforeCompare: () => Unit < Async = () => (),
      beforeSchedule: () => Unit < Async = () => ()
  )(
      attempt: => A < (Async & Abort[ManagedPoolError])
  ): A < (Async & Abort[ManagedPoolError]) =
    retry match
      case WorkerRetryPolicy.NoRetry => attempt
      case WorkerRetryPolicy.Idempotent(budget, retryable) =>
        def loop(progress: RetryProgress): A < (Async & Abort[ManagedPoolError]) =
          Abort.run[ManagedPoolError](attempt).map {
            case Result.Success(reply) => reply
            case Result.Panic(cause) =>
              // Worker defects raised via `Abort.panic` NEVER enter the retry classifier (`J216-A9`).
              Abort.panic(cause)
            case Result.Failure(err) =>
              val sealedNow = admissionSealed.exists(_.isCompleted)
              err match
                case ManagedPoolError.Stopping | ManagedPoolError.Cancelled |
                    _: ManagedPoolError.Expired =>
                  Abort.fail(err)
                case _ if sealedNow || !safeRetryable(retryable, err) =>
                  Abort.fail(err)
                case _ =>
                  RetryProgress.nextAttempt(progress, budget) match
                    case None => Abort.fail(err)
                    case Some(nextAttempt) =>
                      val delay = budget.delayFor(nextAttempt).toKyoDuration
                      Clock.let(clock.underlying)(Clock.deadline(delay)).map { backoffTarget =>
                        beforeCompare().andThen {
                          Sync.Unsafe
                            .defer(clock.backoffExceedsDeadline(backoffTarget, deadline))
                            .map {
                              case true =>
                                onDeadlineExpired().andThen(
                                  Abort.fail(ManagedPoolError.Expired(ExpiryPhase.Queued))
                                )
                              case false =>
                                beforeSchedule().andThen {
                                  val sleepStep: BackoffOutcome < Async =
                                    admissionSealed match
                                      case Some(seal) =>
                                        Async.raceFirst(
                                          clock
                                            .sleepUntilDeadlines(Some(backoffTarget), deadline)
                                            .andThen(BackoffOutcome.Elapsed),
                                          seal.await.andThen(BackoffOutcome.PoolSealed)
                                        )
                                      case None =>
                                        clock
                                          .sleepUntilDeadlines(Some(backoffTarget), deadline)
                                          .andThen(BackoffOutcome.Elapsed)

                                  sleepStep.map {
                                    case BackoffOutcome.PoolSealed =>
                                      Abort.fail(ManagedPoolError.Stopping)
                                    case BackoffOutcome.Elapsed =>
                                      Sync.Unsafe
                                        .defer {
                                          if admissionSealed.exists(_.isCompleted) then
                                            Some(ManagedPoolError.Stopping)
                                          else if remainingOf(deadline) <= Duration.Zero then
                                            Some(ManagedPoolError.Expired(ExpiryPhase.Queued))
                                          else None
                                        }
                                        .map {
                                          case Some(err @ ManagedPoolError.Expired(_)) =>
                                            onDeadlineExpired().andThen(Abort.fail(err))
                                          case Some(stopErr) =>
                                            Abort.fail(stopErr)
                                          case None =>
                                            loop(RetryProgress.Retrying(nextAttempt))
                                        }
                                  }
                                }
                            }
                        }
                      }
              end match
          }

        loop(RetryProgress.Initial)
  end run

  /** Fallback retry loop for custom external `ManagedPool` implementations that do not inherit from
    * `ManagedPoolImpl` (`J216-A2`).
    */
  def runFallback[A](
      retry: WorkerRetryPolicy,
      deadline: Option[Clock.Deadline]
  )(
      attempt: => A < (Async & Abort[ManagedPoolError])
  ): A < (Async & Abort[ManagedPoolError]) =
    retry match
      case WorkerRetryPolicy.NoRetry => attempt
      case _ =>
        ActorClock.current.map { clock =>
          run(
            retry = retry,
            deadline = deadline,
            clock = clock,
            admissionSealed = None,
            onDeadlineExpired = () => ()
          )(attempt)
        }
end RetryRunner

private[actors] object ProgressiveWorkers:
  final private[actors] class Envelope[Q, P](
      val request: Q,
      val gate: PartialGate[P]
  )

  private def adaptSession[Q, P, A](
      session: ProgressiveSession[Q, P, A]
  ): ManagedSession[Envelope[Q, P], A] =
    val lock = new Object
    var emitState: SessionEmitState = SessionEmitState.Idle

    def closeSession(): Unit =
      val activeGate: Option[PartialGate[?]] = lock.synchronized {
        val current = emitState match
          case SessionEmitState.Active(g) => Some(g)
          case _ => None
        emitState = SessionEmitState.Closed
        current
      }
      activeGate.foreach(_.close())

    val base = ManagedSession.of[Envelope[Q, P], A](
      initialize = session.initialize,
      invoke = (callId, envelope) =>
        val enterAllowed = lock.synchronized {
          emitState match
            case SessionEmitState.Idle if envelope.gate.isOpen =>
              emitState = SessionEmitState.Active(envelope.gate)
              true
            case _ => false
        }
        if !enterAllowed then
          Abort.fail(new IllegalStateException("progressive call already closed"))
        else
          Sync.ensure[A, Throwable, Async](_ =>
            Sync.defer {
              val _ = lock.synchronized {
                emitState match
                  case SessionEmitState.Active(g) if g eq envelope.gate =>
                    emitState = SessionEmitState.Idle
                  case _ => ()
              }
              envelope.gate.close()
            }
          ) {
            session.invoke(callId, envelope.request, p => envelope.gate.emit(p))
          }
        end if
      ,
      close = () => Sync.defer(closeSession()).andThen(session.close()),
      kill = () => Sync.defer(closeSession()).andThen(session.kill()),
      // Close active partial gate as soon as natural exit becomes authoritative (`J216-C4`),
      // while still allowing `invoke` to return its buffered final reply `A`.
      waitExit = () => session.waitExit().andThen(Sync.defer(closeSession()))
    )

    session.probe match
      case None => base
      case Some(p) => base.withProbe(p)
  end adaptSession

  def scoped[Q, P, A](
      platform: ManagedWorkerPlatform,
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      spec: WorkerSpec,
      measure: Option[PoolMetrics => Unit],
      observe: Option[WorkerEvent => Unit < Sync]
  )(
      driver: SlotId => ProgressiveSession[Q, P, A] < (Async & Abort[Throwable])
  ): ProgressivePool[Q, P, A] < (Scope & Sync) =
    val innerDispatch: DispatchPolicy[Envelope[Q, P]] = dispatch match
      case DispatchPolicy.FirstAvailable => DispatchPolicy.FirstAvailable
      case DispatchPolicy.Keyed(hash, sameKey) =>
        DispatchPolicy.Keyed(env => hash(env.request), (a, b) => sameKey(a.request, b.request))

    platform
      .managedPool[Envelope[Q, P], A](sizing, innerDispatch, limits, spec, measure, observe) { slot =>
        driver(slot).map(adaptSession)
      }
      .map(wrapPool)
  end scoped

  private[actors] def wrapPool[Q, P, A](
      inner: ManagedPool[Envelope[Q, P], A]
  ): ProgressivePool[Q, P, A] =
    new ProgressivePool[Q, P, A]:
      private def singleAttempt(
          request: Q,
          onPartial: P => Unit,
          priority: CallPriority,
          admission: AdmissionPolicy,
          deadline: Option[Clock.Deadline]
      ): A < (Async & Abort[ManagedPoolError]) =
        Sync.defer(new PartialGate[P](onPartial)).map { gate =>
          val env = new Envelope[Q, P](request, gate)
          // Authoritative gate closure runs BEFORE `answer` completes inside `ManagedPoolImpl`
          // (`J216-A6`), and `Sync.ensure` guarantees closure on external `ManagedPool`s or Kyo
          // interruption as well.
          Sync.ensure[A, ManagedPoolError, Async](_ => Sync.defer(gate.close())) {
            inner match
              case impl: ManagedPoolImpl[Envelope[Q, P], A] =>
                impl.callWithSettlementHook(
                  env,
                  priority,
                  admission,
                  deadline,
                  onBeforeComplete = Some(() => gate.close())
                )
              case other =>
                other.call(env, priority, admission, deadline)
          }
        }

      def call(
          request: Q,
          onPartial: P => Unit,
          priority: CallPriority = CallPriority.Batch,
          admission: AdmissionPolicy = AdmissionPolicy.Reject,
          deadline: Option[Clock.Deadline] = None
      ): A < (Async & Abort[ManagedPoolError]) =
        singleAttempt(request, onPartial, priority, admission, deadline)

      def callWithRetry(
          request: Q,
          onPartial: P => Unit,
          retry: WorkerRetryPolicy,
          priority: CallPriority = CallPriority.Batch,
          admission: AdmissionPolicy = AdmissionPolicy.Reject,
          deadline: Option[Clock.Deadline] = None
      ): A < (Async & Abort[ManagedPoolError]) =
        inner match
          case impl: ManagedPoolImpl[Envelope[Q, P], A] =>
            RetryRunner.run(
              retry = retry,
              deadline = deadline,
              clock = impl.poolClock,
              admissionSealed = Some(impl.sealSignal),
              onDeadlineExpired = () => impl.recordQueuedDeadlineExpired,
              beforeCompare = impl.beforeRetryCompareHook,
              beforeSchedule = impl.beforeRetryScheduleHook
            )(singleAttempt(request, onPartial, priority, admission, deadline))
          case _ =>
            RetryRunner.runFallback(retry, deadline)(
              singleAttempt(request, onPartial, priority, admission, deadline)
            )

      def metrics: PoolMetrics < Sync = inner.metrics

      def shutdown: Unit < Async = inner.shutdown
end ProgressiveWorkers
