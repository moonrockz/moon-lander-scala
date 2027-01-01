package moonrockz.lander.hosting

import kyo.{Async, Scope, Sync}
import kyo.test.*
import sun.misc.SignalHandler

class ProcessSignalsTest extends Test[Async]:
  // One lease has the signals of the whole process, so two leaves at the same time refuse each other.
  override def config: RunConfig = super.config.sequential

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

  "R41 the handler from before is never called, not even for a comparison" in {
    // The handler of a `KyoApp` is a proxy that takes each call with an argument for its signal.
    var calls = Vector.empty[String]
    val proxy = java.lang.reflect.Proxy
      .newProxyInstance(
        getClass.getClassLoader,
        Array(classOf[SignalHandler]),
        (_, method, arguments) =>
          if arguments != null && arguments.nonEmpty then calls = calls :+ method.getName
          null
      )
      .asInstanceOf[SignalHandler]
    var current = Map("INT" -> proxy, "TERM" -> proxy)
    val adapter = new ProcessSignals.Adapter((signal, handler) =>
      val previous = current(signal.getName)
      current = current.updated(signal.getName, handler)
      previous
    )
    for
      installed <- Scope.run(adapter.install(_ => ()))
      restored <- Sync.defer(current.values.forall(_ eq proxy))
      // A signal that the process inherited as ignored still refuses the installation.
      ignored <- Sync
        .defer {
          current = Map("INT" -> SignalHandler.SIG_IGN, "TERM" -> SignalHandler.SIG_DFL)
        }
        .andThen(Scope.run(adapter.install(_ => ())))
    yield assert(installed && restored && calls.isEmpty && !ignored)
  }
end ProcessSignalsTest
