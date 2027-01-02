package moonrockz.lander.signalr.server

import kyo.*
import kyo.test.*
import moonrockz.lander.hubs.Deadline
import moonrockz.lander.signalr.testkit.Limits
import moonrockz.lander.testkit.Waits

/** The clock that the listener takes on Scala Native (`R671`). */
class ServerHostTest extends Test[Async]:
  // The cases count the timers of one clock.
  override def config: RunConfig = super.config.sequential

  private def queued: Int < Sync = Sync.defer(ServerHost.timers.getQueue.size)

  "R671 a time limit that ended early leaves no timer in the queue of the clock" in {
    val rounds = 500
    Clock.let(ServerHost.clockFor(Clock.live)) {
      for
        before <- queued
        limited <- Kyo.foreach(0 until rounds)(n =>
          Deadline.within(Limits.seconds(3600))(Sync.defer(n))
        )
        // The cancel can take effect an instant after the work returned.
        after <- Waits.poll(queued)(_ <= before)
      yield assert(limited.size == rounds && after <= before)
    }
  }

  "R671 the clock of the listener lets a time limit pass, and its timer then leaves the queue" in
    Clock.let(ServerHost.clockFor(Clock.live)) {
      for
        before <- queued
        result <- Deadline.within(Limits.millis(20))(Async.never[Int])
        after <- Waits.poll(queued)(_ <= before)
      yield assert(result.isEmpty && after <= before)
    }

  "R671 the listener keeps a clock that the program chose" in
    Clock.withTimeControl(_ => Clock.get).map { chosen =>
      assert(ServerHost.clockFor(chosen) eq chosen)
      assert(!(ServerHost.clockFor(Clock.live) eq Clock.live))
    }
end ServerHostTest
