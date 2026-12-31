package moonrockz.lander.hosting

import kyo.*
import kyo.test.*

class SignalHoldTest extends Test[Sync]:
  private def signals(count: Int)(hold: SignalHold[String]): List[SignalAction] =
    List
      .unfold((hold, count)) { (now, left) =>
        Option.when(left > 0) {
          val (next, action) = SignalHold.signal(now)
          (action, (next, left - 1))
        }
      }

  "R364 the first signal asks for a stop and each later one ends the process" in {
    val actions = signals(3)(SignalHold.Listening("before"))
    assert(
      actions == List(SignalAction.RequestStop, SignalAction.EndProcess, SignalAction.EndProcess)
    )
  }

  "R364 a hold keeps what it replaced until the release, and then does nothing" in {
    val listening = SignalHold.Listening("before")
    val (stopping, _) = SignalHold.signal(listening)
    assert(SignalHold.held(listening).contains("before"))
    assert(SignalHold.held(stopping).contains("before"))
    assert(SignalHold.held(SignalHold.Released).isEmpty)
    assert(signals(2)(SignalHold.Released) == List(SignalAction.Ignore, SignalAction.Ignore))
  }

  "R364 a hold that already stops still takes more to give back" in {
    val (stopping, _) = SignalHold.signal(SignalHold.Listening(List("first")))
    assert(SignalHold.held(SignalHold.add(stopping, "second")).contains(List("second", "first")))
    assert(SignalHold.held(SignalHold.add(SignalHold.Released, "late")).isEmpty)
  }
end SignalHoldTest
