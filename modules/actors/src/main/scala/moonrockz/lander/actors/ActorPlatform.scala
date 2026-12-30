package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Optional facilities alongside the minimal J2.2 actor factory. */
trait ActorPlatform extends ActorRuntime with Coordinator:
  /** Open a scope-owned channel. Only actors started through its runtime publish. */
  def events: RuntimeEvents < (Sync & Scope)

  /** Wait for each delay after the previous admission. Scope exit stops the timer. */
  def sendRepeated[M](
      ref: ActorRef[M],
      schedule: ActorSchedule,
      message: M
  ): ActorTimer < (Sync & Scope)

  /** Schedule one send. Cancelling a fired timer preserves the admitted message. */
  final def sendAfter[M](
      ref: ActorRef[M],
      delay: TimeLimit,
      message: M
  ): ActorTimer < (Sync & Scope) =
    sendRepeated(ref, ActorSchedule.fixed(delay).upTo(MessageCount.one), message)

  /** Start an actor with one typed timer table bound to its lifetime. */
  def startTimed[S, M, K](initial: S, mailbox: MailboxPolicy = MailboxPolicy.default)(
      handle: (ActorTimers[K, M], S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Scope)

  /** Choose one existing reference per attempt. The caller keeps ownership. */
  def router[M](
      members: Vector[ActorRef[M]],
      routing: Routing[M] = Routing.RoundRobin
  ): Router[M] < (Sync & Abort[InvalidPoolSize])

  /** Own fixed slots in the current scope. The pending bound applies to each slot. */
  def pool[Q, A](
      size: PoolSize,
      pending: MailboxCapacity = MailboxCapacity.default,
      routing: Routing[Q] = Routing.RoundRobin
  )(
      create: Int => WorkerSession[Q, A]
  ): WorkerPool[Q, A] < (Scope & Sync)

  /** Dispatch independent calls to the oldest idle session with pool-wide admission bounds. */
  def firstAvailable[Q, A](size: PoolSize, limits: QueueLimits)(
      create: Int => WorkerSession[Q, A]
  ): AvailablePool[Q, A] < (Scope & Sync)
end ActorPlatform
