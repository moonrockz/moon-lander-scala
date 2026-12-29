package moonrockz.lander.hubs

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.KeepAlive

/** Unit tests for the clock wait of `KeepAliveLoop` (`R114`). */
class KeepAliveLoopTest extends Test[Async]:
  private def limit(millis: Int): TimeLimit =
    TimeLimit.ofMillis(millis).getOrElse(sys.error("limit"))

  private def pause: Unit < Async = Fiber.initUnscoped(()).map(_.get)

  /** True when `fiber` ends without a move of the clock. */
  private def ends(fiber: Fiber[KeepAliveEvent, Any], tries: Int = 100000): Boolean < Async =
    fiber.done.map { done =>
      if done || tries <= 0 then done else pause.andThen(ends(fiber, tries - 1))
    }

  /** True when the loop gives the ping that is due in each of 200 rounds. Stops at the first miss.
    *
    * The loop reads the state after it read the clock and before it sleeps. The clock moves to the
    * time of the ping as soon as that read happens, so it often moves before the sleep starts.
    */
  private def pingsOnTime(
      awaitNext: (KeepAlive < Sync) => KeepAliveEvent < Async
  ): Boolean < Async =
    Clock.withTimeControl { control =>
      Scope.run {
        def round: Boolean < (Scope & Async) =
          for
            opened <- Clock.now.map(_.toJava.toEpochMilli)
            state = KeepAlive
              .create(opened, interval = limit(150), timeout = limit(300))
              .handshakeCompleted(opened)
            read <- Fiber.Promise.init[Unit, Any]
            loop <- Fiber.init(awaitNext(read.completeUnitDiscard.andThen(state)))
            _ <- read.get
            _ <- control.advance(150.millis, Duration.Zero)
            ended <- ends(loop)
            onTime <- (if ended then loop.get.map(_ == KeepAliveEvent.SendPing)
                       else loop.interruptAwait.andThen(false)): Boolean < Async
          yield onTime
        def rounds(left: Int): Boolean < (Scope & Async) =
          if left <= 0 then true
          else round.map(onTime => if onTime then rounds(left - 1) else false)
        rounds(200)
      }
    }

  "R114 a clock that moves before the timer sleeps does not delay the ping" in
    pingsOnTime(state => KeepAliveLoop.awaitNext(state)).map(onTime => assert(onTime))

  "R114 a clock that moves before the timer with a wake signal sleeps does not delay the ping" in
    KeepAliveSignal.init.map { signal =>
      pingsOnTime(state => KeepAliveLoop.awaitNext(state, signal))
        .map(onTime => assert(onTime))
    }
end KeepAliveLoopTest
