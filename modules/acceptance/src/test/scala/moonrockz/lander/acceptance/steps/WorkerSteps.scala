package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.Files
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class WorkerSteps extends ScalaDsl with EN:
  private var result = Option.empty[Output]
  private var messages = Vector.empty[String]
  When("I run a configured worker for one item")(() => run(true))
  When("I run a single-item worker with an empty inbox")(() => run(false))
  private def run(hasJob: Boolean): Unit =
    HelloProcess.inDirectory { dir =>
      if hasJob then
        val _ = Files.writeString(dir.resolve("sample.job"), "sample")
      Files.writeString(
        dir.resolve("worker.toml"),
        """[worker]
once=true
[logging.console]
enabled=false
[logging.files.audit]
directory="."
format="jsonl"
rolling="size"
"""
      )
      val out = HelloProcess(dir, main = "moonrockz.lander.Worker")
      result = Some(out)
      val file = dir.resolve("audit.jsonl")
      if Files.exists(file) then
        messages =
          Files.readString(file).linesIterator.map(line => ujson.read(line)("message").str).toVector
    }
  Then("the worker rolls back without announcing readiness") { () =>
    val out = result.get
    assert(
      out.status == 1 && out.out.isEmpty && out.err.trim == "consumer Start failed",
      out.toString
    )
    assert(
      messages == Vector(
        "Opened",
        "Stopping",
        "Closed",
        "Stopped",
        "host.hook consumer Start failed"
      ),
      messages.toString
    )
  }
  Then("the worker announces readiness and exits successfully") { () =>
    val out = result.get
    assert(out.status == 0 && out.out.trim == "Ready" && out.err.isEmpty, out.toString)
  }
  And("the worker file shows ordered startup and cleanup exactly once") { () =>
    assert(
      messages == Vector("Opened", "Started", "Processed", "Stopping", "Closed", "Stopped"),
      messages.toString
    )
  }
end WorkerSteps
