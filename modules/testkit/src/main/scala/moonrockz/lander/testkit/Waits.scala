package moonrockz.lander.testkit

import kyo.*

/** Waits for something that another fiber does. Each one but `poll` uses no clock, so it works
  * under `Clock.withTimeControl`. A wait never fails: it gives what it saw last, for the test to
  * check.
  */
object Waits:
  /** Let other fibers run. A virtual clock does not move for it. */
  def pause: Unit < Async = Fiber.initUnscoped(()).map(_.get)

  /** Let other fibers run `turns` times. */
  def settle(turns: Int = 50): Unit < Async = Kyo.foreachDiscard(1 to turns)(_ => pause)

  /** Read again until `done` holds, without a clock. Gives the last value after many tries. */
  def eventually[A, S](read: => A < S, tries: Int = 100000)(done: A => Boolean): A < (S & Async) =
    read.map { value =>
      if done(value) || tries <= 0 then value
      else pause.andThen(eventually(read, tries - 1)(done))
    }

  /** True when `fiber` ends without a move of the clock, false after many tries. */
  def ends[A](fiber: Fiber[A, Any], tries: Int = 100000): Boolean < Async =
    eventually(fiber.done, tries)(identity)

  /** Read again until `done` holds, with a short sleep between tries: about ten seconds in all. For
    * a test on a real clock, where another thread or a socket does the work.
    */
  def poll[A, S](read: => A < S, tries: Int = 5000)(done: A => Boolean): A < (S & Async) =
    read.map { value =>
      if done(value) || tries <= 0 then value
      else Async.sleep(2.millis).andThen(poll(read, tries - 1)(done))
    }

  /** Move the virtual clock one second at a time until `done` holds, for at most `seconds`. This
    * fits a wait whose timer starts at a moment the test cannot see.
    */
  def advanceUntil(
      control: Clock.TimeControl,
      done: => Boolean < Sync,
      seconds: Int
  ): Unit < Async =
    done.map { finished =>
      if finished || seconds <= 0 then ()
      else
        control
          .advance(1.second, Duration.Zero)
          .andThen(settle(20))
          .andThen(advanceUntil(control, done, seconds - 1))
    }
end Waits
