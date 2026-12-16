package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Sync, Result, <}
import moonrockz.lander.diagnostics.Code
import moonrockz.lander.logging.{Logger, Arg, LogEvent}

final class PortableObservations extends ScalaDsl with EN:
  private var code = Option.empty[Result[moonrockz.lander.diagnostics.DiagnosticError, Code]]
  private var event = Option.empty[LogEvent]
  private def capture(body: Logger => Unit < kyo.Sync): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val events = Sync.Unsafe.evalOrThrow {
      for
        memory <- Logger.memory
        _ <- body(memory)
        events <- memory.events
      yield events
    }
    assert(events.size == 1)
    event = events.headOption

  When("I parse diagnostic code {string}") { (s: String) => code = Some(Code.parse(s)) }
  Then("the code matches {string} but excludes {string}") { (yes: String, no: String) =>
    val c = code.get.getOrElse(sys.error("invalid code"))
    assert(c.matchesPrefix(Code.parse(yes).getOrElse(sys.error("invalid prefix"))))
    assert(!c.matchesPrefix(Code.parse(no).getOrElse(sys.error("invalid sibling"))))
  }
  Then("diagnostic code parsing fails")(() => assert(code.exists(_.isFailure)))
  When("I log a build for {string} in the {string} context") { (target: String, ctx: String) =>
    capture(_.withProperty("Target", ctx).info("Building {Target}", Arg(target)))
  }
  When("I log the template {string} with number {int}") { (t: String, n: Int) =>
    capture(_.info(t, Arg(n)))
  }
  Then("the build message is {string}")((s: String) => assert(event.get.message == s))
  Then("the ordered targets are {string} and {string}") { (a: String, b: String) =>
    assert(
      event.get.allProperties.map(p => p.name -> p.value.text) == Vector(
        "Target" -> a,
        "Target" -> b
      )
    )
  }
  Then("the single property is the number {int}") { (n: Int) =>
    assert(event.get.properties.map(p => p.name -> p.value.json) == Vector("Count" -> n.toString))
  }
end PortableObservations
