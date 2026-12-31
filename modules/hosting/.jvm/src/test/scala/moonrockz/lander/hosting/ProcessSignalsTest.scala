package moonrockz.lander.hosting

import kyo.{Async, Scope, Sync}
import kyo.test.*
import sun.misc.SignalHandler

class ProcessSignalsTest extends Test[Async]:
  "R41 exclusive ownership, partial rollback, full restoration and reacquisition" in {
    var current = Map("INT" -> SignalHandler.SIG_DFL, "TERM" -> SignalHandler.SIG_DFL)
    val initial = current
    var denyTerm = true
    val adapter = new ProcessSignals.Adapter((signal, handler) =>
      if signal.getName == "TERM" && denyTerm then throw new IllegalArgumentException("reserved")
      val previous = current(signal.getName)
      current = current.updated(signal.getName, handler)
      previous
    )
    def install = adapter.install(_ => ())
    for
      denied <- Scope.run(install)
      restored <- Sync.defer { denyTerm = false; current == initial }
      pair <- Scope.run {
        for
          first <- install
          second <- Scope.run(install)
          both <- Sync.defer(current.forall((k, v) => v != initial(k)))
        yield (first, second, both)
      }
      again <- Scope.run(install)
    yield assert(!denied && restored && pair == (true, false, true) && again && current == initial)
  }
end ProcessSignalsTest
