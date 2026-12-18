package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class EnclosingSteps extends ScalaDsl with EN:
  private var result = Option.empty[Output]
  When("the parent captures its running child's control and requests exit seven") { () =>
    result =
      Some(HelloProcess.inDirectory(dir => HelloProcess(dir, main = "moonrockz.lander.Parent")))
  }
  Then("the stop hook and outcome both identify the embedder") { () =>
    val out = result.get
    assert(
      out.out.linesIterator.take(2).toList == List("Stopping Embedder", "First Embedder 7"),
      out.toString
    )
  }
  And("a second child succeeds and the parent remains alive") { () =>
    val out = result.get
    assert(
      out.status == 0 && out.err.isEmpty && out.out.linesIterator.drop(2).toList == List(
        "Stopping Completed",
        "Second Completed 0",
        "Parent alive"
      ),
      out.toString
    )
  }
end EnclosingSteps
