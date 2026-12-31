package moonrockz.lander.actors

import kyo.*

private[actors] trait LocalRuntime extends ActorRuntime with ReceiveRuntime with ScopeRuntime:
  private[actors] def observation: Option[EventHub]
  def openScope: ActorScope < (Scope & Sync) = LocalActorScope.open(this)
  def startTimed[S, M, K](initial: S, mailbox: MailboxPolicy)(
      handle: (ActorTimers[K, M], S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Scope) =
    Actors.spawn[S, M, Any](
      initial,
      mailbox,
      () => (),
      observation,
      PayloadPolicy.omit,
      ActorTask.single
    ) { inbox =>
      val timers = inbox.timers[K]
      (s, m) => handle(timers, s, m)
    }

  def startReceive[M, A](program: Receive[M, A], mailbox: MailboxPolicy, cleanup: ActorCleanup) =
    Actors.launchProgram[M, Scope, A](
      mailbox,
      () => (),
      observation,
      PayloadPolicy.omit,
      loop => ActorTask.supervised(loop, cleanup)
    )(inbox => Receive.live(program, inbox))

  def receive[M, K](mailbox: MailboxPolicy, cleanup: ActorCleanup)(
      program: ActorInbox[M, K] => Unit < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync) =
    Actors
      .launchProgram[M, Scope, Unit](
        mailbox,
        () => (),
        observation,
        PayloadPolicy.omit,
        loop => ActorTask.supervised(loop, cleanup)
      ) { inbox =>
        program(inbox.reader[K]).andThen(ReceiveEnd.Finished(()))
      }
      .map(_.plain)

  def start[S, M](
      initial: S,
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      payload: PayloadPolicy[M]
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync) =
    Actors.spawn[S, M, Any](initial, mailbox, onStop, observation, payload, ActorTask.single)(_ =>
      handle
    )

  def startWith[S, M](
      initial: => S < (Async & Abort[Throwable]),
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      payload: PayloadPolicy[M]
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Scope & Async & Abort[Throwable]) =
    Async.defer(initial).map { state =>
      Actors.spawn[S, M, Scope](state, mailbox, onStop, observation, payload, ActorTask.family) {
        inbox =>
          val context = new ActorContext[M]:
            def runtime = LocalRuntime.this
            def reenqueue(message: M) = inbox.trySend(message)
          (s, m) => handle(context, s, m)
      }
    }
end LocalRuntime

/** A contextual actor signals cancellation to a supervisor. Only the handler is interrupted, so the
  * supervisor cannot return before the scope has finished releasing its children.
  */
final private[actors] class ActorTask[A] private (
    val worker: Fiber[ReceiveEnd[A], Abort[Throwable]],
    val stop: AllowUnsafe ?=> Unit
)
private[actors] object ActorTask:
  type Loop[E, A] = ReceiveEnd[A] < (Async & Abort[Throwable] & E)

  def fromWorker[A](
      worker: Fiber[ReceiveEnd[A], Abort[Throwable]],
      stop: AllowUnsafe ?=> Unit
  ): ActorTask[A] = new ActorTask(worker, stop)

  def single(loop: Loop[Any, Unit]): ActorTask[Unit] < Sync =
    Fiber.initUnscoped(loop).ensureMap { worker =>
      new ActorTask(worker, { val _ = worker.unsafe.interrupt() })
    }

  def family(loop: Loop[Scope, Unit]): ActorTask[Unit] < Sync = supervised(loop, ActorCleanup.None)

  def supervised[A](loop: Loop[Scope, A], cleanup: ActorCleanup): ActorTask[A] < Sync =
    Fiber.Promise.init[Unit, Any].map(cancel => supervisedWithCancel(cancel, loop, cleanup))

  def supervisedWithCancel[A](
      cancel: Fiber.Promise[Unit, Any],
      loop: Loop[Scope, A],
      cleanup: ActorCleanup
  ): ActorTask[A] < Sync =
    Fiber
      .initUnscoped {
        def body = Scope.run {
          Fiber.init(loop).map { handler =>
            Async.raceFirst(handler.get, cancel.get.andThen(ReceiveEnd.Cancelled))
          }
        }
        cleanup match
          case ActorCleanup.None => body
          case ActorCleanup.Within(limit, run) =>
            Abort.run[Throwable](body).map { result =>
              ActorClock.current.map { clock =>
                Abort
                  .run[Throwable](
                    clock.within[Throwable, Unit](limit, CleanupTimedOut(limit))(run())
                  )
                  .map { cleaned =>
                    Abort.get(result).map(_.afterCleanup(cleaned))
                  }
              }
            }
      }
      .ensureMap { supervisor =>
        new ActorTask(supervisor, cancel.unsafe.completeUnitDiscard())
      }
end ActorTask
