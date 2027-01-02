package moonrockz.lander.actors

import kyo.*
import scala.annotation.tailrec

/** Immutable directory mapping unique `ServiceName`s to distinct, independent `ManagedPool`
  * instances without sharing admission limits, queues, or worker slots across services (`R619`,
  * `J215-9`).
  */
final class ServiceDirectory[Q, A] private (
    private val order: Vector[ServiceName],
    private val pools: Map[ServiceName, ManagedPool[Q, A]]
):
  /** Registered service names in registration order. */
  def services: Vector[ServiceName] = order

  /** Look up the `ManagedPool` registered for `name`. */
  def lookup(name: ServiceName): Result[ServiceError, ManagedPool[Q, A]] =
    pools.get(name) match
      case Some(pool) => Result.succeed(pool)
      case None => Result.fail(ServiceError.UnknownService.create(name))

  /** Dispatch one call to the pool registered under `name`. Fails immediately with
    * `ServiceCallError.UnknownService` without touching any pool when `name` is unregistered.
    */
  def call(
      name: ServiceName,
      request: Q,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ServiceCallError]) =
    pools.get(name) match
      case None => Abort.fail(ServiceCallError.UnknownService(name))
      case Some(pool) =>
        Abort
          .run[ManagedPoolError](pool.call(request, priority, admission, deadline))
          .map {
            case Result.Success(value) => value
            case Result.Failure(err) => Abort.fail(ServiceCallError.Pool(err))
            case Result.Panic(cause) => Abort.panic(cause)
          }

  /** Dispatch one call with an explicit `WorkerRetryPolicy` (`R622`) to the pool registered under
    * `name`.
    */
  def callWithRetry(
      name: ServiceName,
      request: Q,
      retry: WorkerRetryPolicy,
      priority: CallPriority = CallPriority.Batch,
      admission: AdmissionPolicy = AdmissionPolicy.Reject,
      deadline: Option[Clock.Deadline] = None
  ): A < (Async & Abort[ServiceCallError]) =
    pools.get(name) match
      case None => Abort.fail(ServiceCallError.UnknownService(name))
      case Some(pool) =>
        Abort
          .run[ManagedPoolError](pool.callWithRetry(request, retry, priority, admission, deadline))
          .map {
            case Result.Success(value) => value
            case Result.Failure(err) => Abort.fail(ServiceCallError.Pool(err))
            case Result.Panic(cause) => Abort.panic(cause)
          }

  /** Shut down every registered service pool cleanly in registration order. Safe to repeat. */
  def shutdown: Unit < Async =
    Kyo.foreachDiscard(order) { name =>
      pools.get(name).fold[Unit < Async](())(_.shutdown)
    }
end ServiceDirectory

object ServiceDirectory:
  /** Build an immutable `ServiceDirectory`, rejecting duplicate `ServiceName`s (`DuplicateService`)
    * and distinct names aliasing the same `ManagedPool` instance (`DuplicatePool`, `J215-9`).
    */
  def of[Q, A](
      entries: Seq[(ServiceName, ManagedPool[Q, A])]
  ): Result[ServiceError, ServiceDirectory[Q, A]] =
    val vec = entries.toVector
    @tailrec
    def build(
        index: Int,
        order: Vector[ServiceName],
        pools: Map[ServiceName, ManagedPool[Q, A]]
    ): Result[ServiceError, ServiceDirectory[Q, A]] =
      if index >= vec.length then Result.succeed(new ServiceDirectory(order, pools))
      else
        val (name, pool) = vec(index)
        if pools.contains(name) then Result.fail(ServiceError.DuplicateService.create(name))
        else
          order.find(existing => pools(existing) eq pool) match
            case Some(existingName) =>
              ServiceError.DuplicatePool.reject(existingName, name) match
                case Some(err) => Result.fail(err)
                case None => Result.fail(ServiceError.DuplicateService.create(name))
            case None =>
              build(index + 1, order :+ name, pools.updated(name, pool))

    build(0, Vector.empty, Map.empty)
  end of
end ServiceDirectory
