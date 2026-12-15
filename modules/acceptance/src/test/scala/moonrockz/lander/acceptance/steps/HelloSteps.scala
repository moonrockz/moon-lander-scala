package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class HelloSteps extends ScalaDsl with EN:
  private var result = Option.empty[Output]

  When("I run hello with tracing") { () =>
    result = Some(
      HelloProcess.inDirectory(dir => HelloProcess(dir, env = Map("MOON_LANDER_TRACE" -> "1")))
    )
  }

  Then("hello prints {string} and exits successfully") { (line: String) =>
    assert(result.exists(r => r.status == 0 && r.out == line + System.lineSeparator()), result)
  }

  Then("hello traces {string} then the complete lifetime") { (source: String) =>
    val expected =
      Vector(s"hello greeting.name $source", "hello Started", "hello Stopping", "hello Stopped")
    assert(result.exists(_.err.linesIterator.toVector == expected), result)
  }
end HelloSteps
