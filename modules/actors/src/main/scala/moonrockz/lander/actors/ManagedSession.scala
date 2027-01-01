package moonrockz.lander.actors

import kyo.*

/** Managed worker session supplied by a driver factory. `waitExit` must allow concurrent waiters
  * and complete after `close` or `kill`. Private constructor preserves forward compatibility for
  * future extensions (e.g. heartbeat probes).
  */
final class ManagedSession[Q, A] private (
    val initialize: () => Unit < (Async & Abort[Throwable]),
    val invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
    val close: () => Unit < Sync,
    val kill: () => Unit < Sync,
    val waitExit: () => Unit < Async
)

object ManagedSession:
  private enum Lifecycle derives CanEqual:
    case Open, Releasing, Closed

  /** Construct a session with explicit lifecycle callbacks (no hanging defaults, `J215-3`). */
  def of[Q, A](
      initialize: () => Unit < (Async & Abort[Throwable]),
      invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
      close: () => Unit < Sync,
      kill: () => Unit < Sync,
      waitExit: () => Unit < Async
  ): ManagedSession[Q, A] =
    new ManagedSession(initialize, invoke, close, kill, waitExit)

  /** Construct a signal-backed in-memory session whose `close` and `kill` run `release` at most
    * once inside an uninterruptible owner and wake every concurrent `waitExit` observer cleanly
    * (`J215-3`, `J215-C4`).
    */
  def inMemory[Q, A](
      invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
      initialize: () => Unit < (Async & Abort[Throwable]) = () => (),
      release: () => Unit < Sync = () => ()
  ): ManagedSession[Q, A] < Sync =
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
            // Run `release()` in a dedicated uninterruptible owner fiber so interrupting the
            // caller of `close()` or `kill()` can never strand `waitExit()` observers (`J215-C4`).
            Fiber
              .initUnscoped(
                Sync.ensure(
                  Sync.Unsafe.defer {
                    exited.synchronized {
                      state = Lifecycle.Closed
                    }
                    exited.completeDiscard(())
                  }
                )(Abort.run[Throwable](Sync.defer(release())).unit)
              )
              .unit
          else ()
          end if
        }
      new ManagedSession(initialize, invoke, stopOnce, stopOnce, () => exited.await)
    }

  /** Adapt an in-memory `WorkerSession` into a cleanly terminating `ManagedSession`. */
  def fromWorkerSession[Q, A](session: WorkerSession[Q, A]): ManagedSession[Q, A] < Sync =
    inMemory((_, q) => session.invoke(q), session.initialize, session.release)
end ManagedSession

/** Supervised, bounded, fixed-or-elastic worker pool supporting `FirstAvailable` and `Keyed`
  * dispatch, per-slot restart budgets, safe membership changes, and point-in-time metrics.
  */
trait ManagedPool[Q, A]:
  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError])

  def metrics: PoolMetrics < Sync

  def shutdown: Unit < Async

/** Additive capability trait for starting managed worker pools without breaking existing
  * `ActorPlatform` implementations (`J215-12`).
  */
trait ManagedWorkerPlatform:
  def managedPool[Q, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      spec: WorkerSpec = WorkerSpec.default,
      measure: Option[PoolMetrics => Unit] = None,
      observe: Option[WorkerEvent => Unit < Sync] = None
  )(
      driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
  ): ManagedPool[Q, A] < (Scope & Sync)
