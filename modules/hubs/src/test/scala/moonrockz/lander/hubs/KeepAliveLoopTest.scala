package moonrockz.lander.hubs

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.{ConnectionTimes, KeepAlive}
import moonrockz.lander.signalr.testkit.{Limits, Protocols}
import moonrockz.lander.testkit.Waits.ends

/** Unit tests for the clock wait of `KeepAliveLoop` (`R114`). */
class KeepAliveLoopTest extends Test[Async]:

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
            opened <- Clock.now
            state = ConnectionTimes
              .opened(opened, interval = Limits.millis(150), timeout = Limits.millis(300))
              .keepAlive(Protocols.open)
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
