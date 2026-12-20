package moonrockz.lander.actors

import kyo.*

/** One scoped consumer per anonymous actor. */
object Actors extends ActorRuntime:
  def start[S, M](initial: S, mailbox: MailboxPolicy, onStop: () => Unit < Sync)(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync) =
    Fiber.Promise.init[ActorEnd, Any].map { ended =>
      val inbox = new Mailbox[M](mailbox, ended)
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
          worker.onComplete(result => finish(result.unit)).andThen {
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
