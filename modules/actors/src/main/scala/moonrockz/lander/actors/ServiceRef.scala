package moonrockz.lander.actors

import kyo.*

final private[actors] case class ServiceCall[S](
    run: S => Unit < (Async & Abort[Throwable])
)

/** Handle to a serialized service owned by one actor task. Supports heterogeneous typed `ask` calls
  * whose errors stay local to the caller, `tell` calls whose uncaught errors fail the service and
  * its owner scope, and lifecycle operations that never expose queued closures or private state.
  */
trait ServiceRef[S]:
  /** Unique identity of the underlying service actor. */
  def address: ActorAddress

  /** Current lifecycle status of the service actor. */
  def status: ActorStatus < Sync

  /** Execute a typed operation sequentially on the service and return its result to the caller.
    * Failures thrown by `operation` fail only this `ask` call without killing the service.
    */
  def ask[R](
      operation: S => R < (Async & Abort[Throwable]),
      wait: WaitPolicy = WaitPolicy.default
  ): R < (Async & Abort[ActorError | Throwable])

  /** Enqueue a fire-and-forget operation on the service. Uncaught failures terminate the service
    * and propagate to its owner scope.
    */
  def tell(
      operation: S => Unit < (Async & Abort[Throwable])
  ): Unit < (Async & Abort[ActorError])

  /** Immediately close the service mailbox without exposing queued closures or private state. */
  def close: Unit < Sync

  /** Seal the mailbox, process admitted operations, and await terminal completion. */
  def drain: ActorEnd < Async

  /** Cancel the service, discard pending operations, and await cleanup and termination. */
  def cancel: ActorEnd < Async

  /** Wait for the service to reach its terminal `ActorEnd` outcome. */
  def join: ActorEnd < Async
end ServiceRef

private[actors] object ServiceRef:
  def fromActor[S](actor: Actor[ServiceCall[S]]): ServiceRef[S] =
    new ServiceRef[S]:
      def address: ActorAddress = actor.address
      def status: ActorStatus < Sync = actor.status

      def ask[R](
          operation: S => R < (Async & Abort[Throwable]),
          wait: WaitPolicy
      ): R < (Async & Abort[ActorError | Throwable]) =
        actor.ref
          .ask[Result[Throwable, R]](
            reply =>
              ServiceCall { service =>
                Abort.run[Throwable](operation(service)).map(result => reply.send(result).unit)
              },
            wait
          )
          .map(Abort.get)

      def tell(
          operation: S => Unit < (Async & Abort[Throwable])
      ): Unit < (Async & Abort[ActorError]) =
        actor.ref.send(ServiceCall(operation))

      def close: Unit < Sync = actor.close.unit
      def drain: ActorEnd < Async = actor.drain
      def cancel: ActorEnd < Async = actor.cancel
      def join: ActorEnd < Async = actor.join
end ServiceRef
