package moonrockz.lander.actors

import kyo.*

/** One scoped consumer per anonymous actor. */
object Actors extends ActorPlatform with LocalCoordinator with LocalRuntime:
  private[actors] def observation = None
  def events: RuntimeEvents < (Scope & Sync) =
    Scope.acquireRelease(Sync.defer(new EventHub))(_.close)

  def sendRepeated[M](ref: ActorRef[M], schedule: ActorSchedule, message: M) =
    Scheduled.scoped(ref, schedule, message)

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

  private[actors] def spawn[S, M, E](
      initial: S,
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      hub: Option[EventHub],
      payload: PayloadPolicy[M],
      launch: ActorTask.Loop[E] => ActorTask < Sync
  )(
      make: Mailbox[M] => ((S, M) => Next[S] < (Async & Abort[Throwable] & E))
  ): Actor[M] < (Scope & Sync) =
    launchProgram[M, E](mailbox, onStop, hub, payload, launch) { inbox =>
      val handle = make(inbox)
      def loop(state: S, remaining: Int): Unit < (Async & Abort[Throwable] & E) =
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

      loop(initial, 64)
    }

  private[actors] def launchProgram[M, E](
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      hub: Option[EventHub],
      payload: PayloadPolicy[M],
      launch: ActorTask.Loop[E] => ActorTask < Sync
  )(program: Mailbox[M] => ActorTask.Loop[E]): Actor[M] < (Scope & Sync) =
    ActorClock.current.map { clock =>
      Fiber.Promise.init[ActorEnd, Any].map { ended =>
        val inbox = new Mailbox[M](mailbox, ended, hub, payload, clock)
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
          .acquireRelease(Sync.Unsafe.defer {
            launch(
              Sync.ensure[Unit, Throwable, Async & E](_ => inbox.finishReading)(
                Async.defer(program(inbox))
              )
            ).ensureMap { task =>
              inbox.started()
              task
            }
          }) { task =>
            inbox.cancel(task).andThen(task.worker.getResult).map(finish).andThen(inbox.join)
          }
          .map { task =>
            task.worker.onComplete(result => finish(result.unit)).andThen {
              new Actor[M]:
                def ref: ActorRef[M] = inbox
                def status = inbox.status
                def join = inbox.join
                def close = inbox.close
                def drain = inbox.seal.andThen(join)
                def cancel = inbox.cancel(task).andThen(join)
            }
          }
      }
    }
end Actors
