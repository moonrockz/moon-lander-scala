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
end WorkflowTest
