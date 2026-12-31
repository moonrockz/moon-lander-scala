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
      launch: ActorTask.Loop[E, Unit] => ActorTask[Unit] < Sync
  )(
      make: Mailbox[M, Unit] => ((S, M) => Next[S] < (Async & Abort[Throwable] & E))
  ): Actor[M] < (Scope & Sync) =
    launchProgram[M, E, Unit](mailbox, onStop, hub, payload, launch) { inbox =>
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

      loop(initial, 64).andThen(ReceiveEnd.Finished(()))
    }.map(_.plain)

  private[actors] def launchProgram[M, E, A](
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      hub: Option[EventHub],
      payload: PayloadPolicy[M],
      launch: ActorTask.Loop[E, A] => ActorTask[A] < Sync
  )(program: Mailbox[M, A] => ActorTask.Loop[E, A]): ReceiveActor[M, A] < (Scope & Sync) =
    ActorClock.current.map { clock =>
      Fiber.Promise.init[ReceiveEnd[A], Any].map { ended =>
        val inbox = new Mailbox[M, A](
          mailbox,
          ended,
          hub,
          payload,
          clock,
          initialAnnouncement = Announcement.Starting
        )
        def finish(result: Result[Throwable, ReceiveEnd[A] < Any]): Unit < Sync =
          val outcome: ReceiveEnd[A] < Any = result.foldError(
            identity,
            error =>
              error.failureOrPanic match
                case _: Interrupted => ReceiveEnd.Cancelled
                case cause => ReceiveEnd.Failed(cause)
          )
          outcome.map(inbox.finish(_, onStop))

        // Gate program execution behind `announced` so Started is committed strictly after launch
        // succeeds (no lone Started on interrupted acquire) and strictly before the program can
        // finish or seal the mailbox (no lost Started/Ended on immediate completion).
        Fiber.Promise.init[Unit, Any].map { announced =>
          Scope
            .acquireRelease(Sync.Unsafe.defer {
              launch(
                Sync.ensure[ReceiveEnd[A], Throwable, Async & E](_ => inbox.finishReading)(
                  announced.get.andThen(Async.defer(program(inbox)))
                )
              ).ensureMap { task =>
                inbox.started()
                announced.unsafe.completeUnitDiscard()
                task
              }
            }) { task =>
              inbox
                .cancel(task)
                .andThen(task.worker.getResult)
                .map(result => finish(result.map(a => a: ReceiveEnd[A] < Any)))
                .andThen(inbox.join)
                .unit
            }
            .map { task =>
              task.worker.onComplete(finish).andThen {
                new ReceiveActor[M, A]:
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
    }
end Actors
