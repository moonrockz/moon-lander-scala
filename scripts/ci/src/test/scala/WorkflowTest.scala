package moonrockz.ci

import java.nio.file.{Files, Path}
import kyo.test.*

class WorkflowTest extends Test[Any]:
  "scope lookups, job conditions and saves agree with the policy" in {
    val workflow = Files.readString(Path.of(".github/workflows/ci.yml")).replace("\r\n", "\n")
    val action = Files.readString(Path.of(".github/actions/scope/action.yml")).replace("\r\n", "\n")
    val names = Policy.slices.map(_.name)
    assert(workflow.contains("needs: [scope, lint, docs, " + names.mkString(", ") + "]"))
    val tck = workflow.substring(workflow.indexOf("  tck:"), workflow.indexOf("  ci-ok:"))
    assert(tck.contains("tools: java sbt scala-cli"))
    assert(tck.contains("run: mise run tck:compare"))
    assert(tck.contains("target/tck/reference.json") && tck.contains("target/tck/scala.json"))
    assert(!tck.contains("moonbit") && !tck.contains("scripts/tck/check-"))
    val gate = workflow.substring(workflow.indexOf("  ci-ok:"))
    val command = "scala-cli run scripts/ci --server=false -- "
    assert(action.contains(command + "select") && action.contains(command + "plan"))
    assert(action.indexOf(command + "select") < action.indexOf("lookup-only: true"))
    assert(action.lastIndexOf("lookup-only: true") < action.indexOf(command + "plan"))
    assert(workflow.take(workflow.indexOf("  lint:")).contains("tools: java scala-cli"))
    assert(gate.contains("tools: java scala-cli") && gate.contains(command + "evaluate"))
    assert(gate.contains("github.event.pull_request.head.repo.full_name == github.repository"))
    assert(gate.contains("needs.scope.outputs.suffix != ''"))
    assert(gate.contains("if: always() && steps.evaluate.outputs.ok != 'true'"))
    assert(gate.trim.endsWith("run: exit 1"))
    for name <- names do
      val key = "key: ci-" + name + "-passed-v2-"
      val lookup = action.split("    - id: ").find(_.startsWith(name + "\n")).get
      val save = gate.split("      - name: ").find(_.startsWith("Save " + name + " pass")).get
      assert(lookup.contains(key + "${{ steps.select.outputs.suffix }}"))
      assert(lookup.contains("lookup-only: true"))
      assert(lookup.contains("contains(fromJSON(steps.select.outputs.selected), '" + name + "')"))
      assert(workflow.contains("fromJSON(needs.scope.outputs.plan || '{}')." + name + " == 'run'"))
      assert(save.contains(key + "${{ needs.scope.outputs.suffix }}"))
      assert(save.contains("contains(fromJSON(steps.evaluate.outputs.passed), '" + name + "')"))
      assert(gate.indexOf(command + "evaluate") < gate.indexOf(key))
      assert(gate.indexOf(key) < gate.indexOf("steps.evaluate.outputs.ok"))
  }
  "every Scala Native project runs in exactly one half of the native slice" in {
    def read(path: String) = Files.readString(Path.of(path)).replace("\r\n", "\n")
    val project = """(?m)^lazy val (\w+) = crossProject\([^)]*\bNativePlatform\b[^)]*\)""".r
    val projects = project.findAllMatchIn(read("build.sbt")).map(_.group(1)).toList
    val tasks = read(".config/mise/config.toml").split("(?m)^(?=\\[)").toList
    def task(name: String) = tasks.filter(_.startsWith("[tasks.\"" + name + "\"]\n"))
    val half = """^\[tasks\."test:native:(\w+)"\]""".r
    val halves = tasks.flatMap(half.findFirstMatchIn(_)).map(_.group(1))
    val tested = halves.flatMap { name =>
      """(\w+)Native/testFull""".r
        .findAllMatchIn(task("test:native:" + name).mkString)
        .map(_.group(1))
    }
    assert(projects.nonEmpty && halves.size == 2)
    assert(projects.diff(tested) == Nil, "not tested on Scala Native")
    assert(tested.diff(projects) == Nil, "tested twice, or not a Scala Native project")
    // The local command and the CI matrix must both run every half.
    val local = """mise run test:native:(\w+)""".r.findAllMatchIn(task("test:native").mkString)
    assert(local.map(_.group(1)).toList == halves)
    val workflow = read(".github/workflows/ci.yml")
    val native = workflow.substring(workflow.indexOf("\n  native:"), workflow.indexOf("\n  tck:"))
    assert(native.contains("half: [" + halves.mkString(", ") + "]"))
    assert(native.contains("fail-fast: false"))
    assert(native.contains("run: mise run test:native:${{ matrix.half }}"))
  }
end WorkflowTest
