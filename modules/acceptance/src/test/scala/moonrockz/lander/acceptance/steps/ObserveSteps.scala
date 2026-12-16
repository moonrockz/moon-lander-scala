package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.Files
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class ObserveSteps extends ScalaDsl with EN:
  private var result = Option.empty[Output]
  private var logs = Vector.empty[ujson.Value]
  private val env = Map("MOON_LANDER_DIAGNOSTICS" -> "jsonl", "MOON_LANDER_TRACE" -> "1")
  private def check(maximum: String) = HelloProcess.inDirectory { dir =>
    Files.writeString(dir.resolve("check.toml"), "[server]\nmin_workers=8711")
    HelloProcess(
      dir,
      env = env.updated("CHECK_SERVER__MAX_WORKERS", maximum),
      main = "moonrockz.lander.Check"
    )
  }
  When("I check conflicting worker bounds with machine diagnostics and trace") { () =>
    result = Some(check("5311"))
  }
  Then("one diagnostic identifies both worker sources without the rejected numbers") { () =>
    val output = result.get
    assert(output.status == 2 && output.out.isEmpty && output.err.linesIterator.size == 1)
    val d = ujson.read(output.err)
    assert(d("schema_version").num == 1 && d("code").str == "config.validation")
    assert(d("primary")("kind").str == "logical")
    assert(d("primary")("path").arr.map(_.str).toList == List("server", "min_workers"))
    assert(d("labels")(0)("location")("path")(1).str == "max_workers")
    assert(
      output.err.contains("file check.toml") && output.err.contains(
        "environment CHECK_SERVER__MAX_WORKERS"
      )
    )
    assert(!output.err.contains("8711") && !output.err.contains("5311"))
  }
  Then("correcting the worker bounds gives a clean run") { () =>
    val fixed = check("9000")
    assert(fixed.status == 0 && fixed.err.isEmpty && fixed.out.trim == "Server settings valid")
  }
  When("I run the check with a named JSON file destination") { () =>
    HelloProcess.inDirectory { dir =>
      Files.writeString(
        dir.resolve("check.toml"),
        """[logging]
level="Warning"
[logging.files.audit]
directory="."
level="Information"
format="jsonl"
json_properties="named_object"
"""
      )
      val output = HelloProcess(dir, env = env, main = "moonrockz.lander.Check")
      assert(output.status == 0 && output.err.isEmpty, output.toString)
      val file = dir.toFile.listFiles().find(_.getName.endsWith(".jsonl")).get
      logs = Files.readString(file.toPath).linesIterator.map(s => ujson.read(s)).toVector
    }
  }
  Then("the file contains ordered host events through Stopped") { () =>
    assert(logs.forall(l => l("schemaVersion").num == 2 && l("properties")("App").str == "check"))
    assert(logs.map(_("message").str) == Vector("Started", "Stopping", "Stopped"))
  }
end ObserveSteps
