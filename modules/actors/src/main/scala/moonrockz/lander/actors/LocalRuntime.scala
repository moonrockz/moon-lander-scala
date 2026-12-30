package moonrockz.lander.actors

import kyo.*

private[actors] trait LocalRuntime extends ActorRuntime:
  private[actors] def observation: Option[EventHub]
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
final private[actors] class ActorTask private (
    val worker: Fiber[Unit, Abort[Throwable]],
    val stop: AllowUnsafe ?=> Unit
)
private[actors] object ActorTask:
  type Loop[E] = Unit < (Async & Abort[Throwable] & E)

  def single(loop: Loop[Any]): ActorTask < Sync =
    Fiber.initUnscoped(loop).ensureMap { worker =>
      new ActorTask(worker, { val _ = worker.unsafe.interrupt() })
    }

  def family(loop: Loop[Scope]): ActorTask < Sync =
    Fiber.Promise.init[Unit, Any].map { cancel =>
      Fiber
        .initUnscoped {
          Scope.run {
            Fiber.init(loop).map { handler =>
              Async.raceFirst(handler.get, cancel.get)
            }
          }
        }
        .ensureMap { supervisor =>
          new ActorTask(supervisor, cancel.unsafe.completeUnitDiscard())
        }
    }
end ActorTask
