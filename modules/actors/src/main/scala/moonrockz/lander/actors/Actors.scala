package moonrockz.lander.actors

import kyo.*

/** One scoped consumer per anonymous actor. */
object Actors extends ActorPlatform with LocalCoordinator:
  def events: RuntimeEvents < (Scope & Sync) =
    Scope.acquireRelease(Sync.defer(new EventHub))(_.close)

  def sendRepeated[M](ref: ActorRef[M], schedule: ActorSchedule, message: M) =
    Scheduled.scoped(ref, schedule, message)

  def startTimed[S, M, K](initial: S, mailbox: MailboxPolicy)(
      handle: (ActorTimers[K, M], S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Scope) =
    spawn[S, M](initial, mailbox, () => (), None) { inbox =>
      val timers = inbox.timers[K]
      (s, m) => handle(timers, s, m)
    }

  def router[M](members: Vector[ActorRef[M]], routing: Routing[M]) =
    LocalWorkers.router(members, routing)

  def pool[Q, A](size: PoolSize, pending: MailboxCapacity, routing: Routing[Q])(
      create: Int => WorkerSession[Q, A]
  ) =
    LocalWorkers.pool(size, pending, routing)(create)

  def firstAvailable[Q, A](size: PoolSize, limits: QueueLimits)(
      create: Int => WorkerSession[Q, A]
  ) =
    AvailableWorkers.scoped(size, limits, create)

  def start[S, M](initial: S, mailbox: MailboxPolicy, onStop: () => Unit < Sync)(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync) =
    spawn[S, M](initial, mailbox, onStop, None)(_ => handle)

  private[actors] def spawn[S, M](
      initial: S,
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      hub: Option[EventHub]
  )(
      make: Mailbox[M] => ((S, M) => Next[S] < (Async & Abort[Throwable]))
  ): Actor[M] < (Scope & Sync) =
    Fiber.Promise.init[ActorEnd, Any].map { ended =>
      val inbox = new Mailbox[M](mailbox, ended, hub)
      val handle = make(inbox)
      def loop(state: S, remaining: Int): Unit < (Async & Abort[Throwable]) =
        inbox.take.map {
          case Absent => ()
          case Present(message) =>
            handle(state, message).map {
              case Next.Stop => ()
              case Next.Continue(next) =>
                if remaining > 1 then loop(next, remaining - 1)
                else Fiber.use(Async.defer(()))(_.get).andThen(loop(next, 64))
            }
        }

      def finish(result: Result[Throwable, Unit]): Unit < Sync =
        val outcome = result.foldError(
          _ => ActorEnd.Completed,
          error =>
            error.failureOrPanic match
              case _: Interrupted => ActorEnd.Cancelled
              case cause => ActorEnd.Failed(cause)
        )
        inbox.finish(outcome, onStop)

      // Register ownership before publishing the handle. A scope can close even between
      // acquisition and installation of the completion hook, so release also calls finish.
      Scope
        .acquireRelease(Fiber.initUnscoped(loop(initial, 64))) { worker =>
          inbox.cancel(worker).andThen(worker.getResult).map(finish).andThen(inbox.join)
        }
        .map { worker =>
          worker.onComplete(result => finish(result.unit)).andThen(inbox.started).andThen {
            new Actor[M]:
              def ref: ActorRef[M] = inbox
              def status = inbox.status
              def join = inbox.join
              def close = inbox.close
              def drain = inbox.seal.andThen(join)
              def cancel = inbox.cancel(worker).andThen(join)
          }
        }
    }
end Actors
