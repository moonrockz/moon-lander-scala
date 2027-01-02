package moonrockz.lander.hubs

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Time bounds on Kyo `Clock` for the SignalR server and client, so every bound follows
  * `Clock.withTimeControl` in tests.
  */
object Deadline:
  /** Run `work`, or give `Absent` when `limit` passes on `Clock` first.
    *
    * Work that has not ended when the limit passes is interrupted, and the call returns only after
    * the interrupt took effect. Work that ends at the very instant of the limit can give either
    * result, because the two events have no order.
    *
    * The timer is armed before the work starts. So the bound never starts late, and under
    * `Clock.withTimeControl` a test that sees an effect of the work knows that the timer is set.
    * `Async.timeout` gives that order; it guards only the wait for the work here, because the work
    * itself must be interrupted and awaited. A timer whose work ended is cancelled, so no sleeper
    * of an ended bound stays pending. The cancel can take effect an instant after the call returns.
    *
    * The work runs on its own fiber, which ends with this call. A fiber that the work starts with
    * `Fiber.initUnscoped`, such as the session of an opened socket, is not tied to that fiber and
    * stays alive after the call returns. Work that ended between the timeout and the interrupt
    * keeps its result, so what it opened is not dropped with nobody to close it.
    *
    * An interrupt in Kyo completes the promise that the interrupted fiber waits on. So work that
    * waits on a promise that other fibers share must wait through `uninterruptible`, or the end of
    * the limit completes that promise for each of them.
    */
  def within[A](limit: TimeLimit)(work: => A < Async)(using Frame): Maybe[A] < Async =
    bounded[A, Any](limit)(work)

  /** As `within`, for work that acquires into the scope of the caller. That scope releases what the
    * work acquired, also when the limit passed or the result was lost on its way.
    */
  def withinScope[A](limit: TimeLimit)(work: => A < (Scope & Async))(using
      Frame
  ): Maybe[A] < (Scope & Async) =
    bounded[A, Scope](limit)(work)

  private def bounded[A, S](limit: TimeLimit)(work: => A < (Async & S))(using
      Isolate[S, Sync, S],
      Frame
  ): Maybe[A] < (Async & S) =
    for
      armed <- Fiber.Promise.init[Unit, Any]
      ended <- Fiber.Promise.init[Unit, Any]
      out <- Fiber.use[Nothing, A, S, S](armed.get.andThen(work)) { worker =>
        for
          _ <- worker.onComplete(_ => ended.completeUnitDiscard)
          // The body runs once the timer is armed, and it lets the work start.
          _ <- Abort.run[Timeout](
            Async.timeout(limit.toKyoDuration)(armed.completeUnitDiscard.andThen(ended.get))
          )
          finished <- worker.done
          out <- (if finished then worker.get.map(Maybe(_))
                  else
                    // Work that ended between the check and the interrupt keeps its result, so
                    // what it opened is not dropped with nobody to close it.
                    worker.interruptAwait.andThen(worker.poll).map {
                      case Present(Result.Success(value)) => value.map(Maybe(_))
                      case _ => Maybe.empty[A]
                    }
          ): Maybe[A] < (Async & S)
        yield out
      }
    yield out
end Deadline
