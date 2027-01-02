package moonrockz.lander.actors

import kyo.*

/** Managed worker session supplied by a driver factory. `waitExit` must allow concurrent waiters
  * and complete after `close` or `kill`. Private constructor preserves forward compatibility for
  * additive builders such as `withProbe`.
  */
final class ManagedSession[Q, A] private (
    val initialize: () => Unit < (Async & Abort[Throwable]),
    val invoke: (CallId, Q) => A < (Async & Abort[Throwable]),
    val close: () => Unit < Sync,
    val kill: () => Unit < Sync,
    val waitExit: () => Unit < Async,
    val probe: Option[() => Unit < (Async & Abort[Throwable])]
):
  /** Return a copy of this session with an opt-in idle liveness probe (`R623`). Probes run only
    * when `WorkerSpec.heartbeat` is also configured and only while the slot is idle (`Ready`). The
    * probe effect should be cooperative/interruptible Kyo `Async`.
    */
  def withProbe(probe: () => Unit < (Async & Abort[Throwable])): ManagedSession[Q, A] =
    new ManagedSession(initialize, invoke, close, kill, waitExit, Some(probe))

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
    new ManagedSession(initialize, invoke, close, kill, waitExit, None)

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
            // Spawn the standalone owner fiber synchronously inside the same `Sync.Unsafe.defer`
            // step so interrupting the caller of `close()` or `kill()` can never flip `state` to
            // `Releasing` without starting the release fiber (`J215-C4`).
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
      new ManagedSession(initialize, invoke, stopOnce, stopOnce, () => exited.await, None)
    }

  /** Adapt an in-memory `WorkerSession` into a cleanly terminating `ManagedSession`. */
  def fromWorkerSession[Q, A](session: WorkerSession[Q, A]): ManagedSession[Q, A] < Sync =
    inMemory((_, q) => session.invoke(q), session.initialize, session.release)
end ManagedSession

/** Supervised, bounded, fixed-or-elastic worker pool supporting `FirstAvailable` and `Keyed`
  * dispatch, per-slot restart budgets, safe membership changes, optional coalescing, opt-in
  * idempotent retries, optional heartbeats, and point-in-time metrics.
  */
trait ManagedPool[Q, A]:
  def call(
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError])

  /** Submit a call with an explicit `WorkerRetryPolicy` (`R622`). Defaults to
    * `RetryRunner.runFallback` for external `ManagedPool` implementations so existing subclasses
    * remain source-compatible (`J216-A2`). Built-in pools override this to race retry backoff
    * against immediate admission sealing.
    */
  def callWithRetry(
      request: Q,
      retry: WorkerRetryPolicy,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ManagedPoolError]) =
    RetryRunner.runFallback(retry, deadline)(call(request, priority, admission, deadline))

  def metrics: PoolMetrics < Sync

  def shutdown: Unit < Async
end ManagedPool

/** Additive capability trait for starting managed worker pools without breaking existing
  * `ActorPlatform` implementations (`J215-12`, `J216-A2`).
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

  /** Start a managed pool with explicit opt-in coalescing of equivalent waiting reads (`R620`). The
    * `coalesce` predicate MUST return `true` only when two waiting requests are completely
    * interchangeable — including caller authorization, freshness, and payload (`J216-A13`).
    */
  def managedPoolWithCoalescing[Q, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      coalesce: (Q, Q) => Boolean,
      spec: WorkerSpec = WorkerSpec.default,
      measure: Option[PoolMetrics => Unit] = None,
      observe: Option[WorkerEvent => Unit < Sync] = None
  )(
      driver: SlotId => ManagedSession[Q, A] < (Async & Abort[Throwable])
  ): ManagedPool[Q, A] < (Scope & Sync) =
    val _ = coalesce
    managedPool(sizing, dispatch, limits, spec, measure, observe)(driver)

  /** Start a `ProgressivePool` whose sessions stream ordered typed partial updates `P` before the
    * final reply `A` while dropping late updates after settlement, timeout, cancellation, natural
    * exit, or teardown (`R621`).
    */
  def progressivePool[Q, P, A](
      sizing: PoolSizing,
      dispatch: DispatchPolicy[Q],
      limits: QueueLimits,
      spec: WorkerSpec = WorkerSpec.default,
      measure: Option[PoolMetrics => Unit] = None,
      observe: Option[WorkerEvent => Unit < Sync] = None
  )(
      driver: SlotId => ProgressiveSession[Q, P, A] < (Async & Abort[Throwable])
  ): ProgressivePool[Q, P, A] < (Scope & Sync) =
    ProgressiveWorkers.scoped(this, sizing, dispatch, limits, spec, measure, observe)(driver)
end ManagedWorkerPlatform
