package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

class StopDecisionLaws extends PropertyTest[Sync]:
  "R43 the first cause and signal are stable, and the first request and each write give the code" - forAll(
    Gen.int
  ) { seed =>
    val actions = Vector.tabulate(8)(index => ((seed >>> (4 * index)) & 15) % 9)
    def cause(n: Int): StopReason = n match
      case 0 | 1 => StopReason.Requested
      case 2 | 3 => StopReason.Embedder
      case 4 => StopReason.Signal(SignalKind.Interrupt)
      case 5 => StopReason.Signal(SignalKind.Terminate)
      case 8 => StopReason.Signal(SignalKind.Quit)
      case _ => StopReason.Failed(Fault.Command())
    val first = actions.indexWhere(_ != 7)
    val request = actions.indexWhere(n => n != 6 && n != 7)
    val writes = actions.zipWithIndex.collect {
      case (7, i) => i
      case (1 | 3, i) if i == request => i
    }
    val actual = actions.zipWithIndex.foldLeft(Decision()) { case (d, (n, i)) =>
      val code = must(ExitCode.from(i))
      if n == 7 then d.exit(code) else d.finish(cause(n), Option.when(n == 1 || n == 3)(code))
    }
    assert(actual.first == actions.lift(first).map(cause))
    assert(actual.application.map(_.value) == writes.lastOption)
    assert(actual.signal == actions.collectFirst {
      case 4 => SignalKind.Interrupt
      case 5 => SignalKind.Terminate
      case 8 => SignalKind.Quit
    })
    assert(actual.faults == Vector.fill(actions.count(_ == 6))(Fault.Command()))
  }
end StopDecisionLaws
