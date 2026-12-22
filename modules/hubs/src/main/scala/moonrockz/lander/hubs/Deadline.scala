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
    * itself must be interrupted and awaited. A timer whose work ended is cancelled at once, so no
    * sleeper of an ended bound stays pending.
    *
    * The work runs on a fiber of the caller's own scope, not on one that ends with this call. A Kyo
    * fiber inherits the scope of the fiber that starts it, so a fiber that `work` starts to outlive
    * the bound, such as the session of an opened socket, stays alive after the call returns.
    *
    * An interrupt in Kyo completes the promise that the interrupted fiber waits on. So work that
    * waits on a promise that other fibers share must wait through `uninterruptible`, or the end of
    * the limit completes that promise for each of them.
    */
  def within[A](limit: TimeLimit)(work: => A < Async)(using Frame): Maybe[A] < Async =
    for
      armed <- Fiber.Promise.init[Unit, Any]
      ended <- Fiber.Promise.init[Unit, Any]
      out <- Fiber.use[Nothing, A, Any, Any](armed.get.andThen(work)) { worker =>
        for
          _ <- worker.onComplete(_ => ended.completeUnitDiscard)
          // The body runs once the timer is armed, and it lets the work start.
          _ <- Abort.run[Timeout](
            Async.timeout(limit.toKyoDuration)(armed.completeUnitDiscard.andThen(ended.get))
          )
          finished <- worker.done
          out <- (if finished then worker.get.map(Maybe(_))
                  else worker.interruptAwait.andThen(Maybe.empty[A])): Maybe[A] < Async
        yield out
      }
    yield out
end Deadline
