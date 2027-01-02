package moonrockz.ci

import java.nio.file.{Files, Path}
import kyo.test.*

class WorkflowTest extends Test[Any]:
  "only checked main builds can publish the site, using the artifact from the docs job" in {
    val workflow = Files.readString(Path.of(".github/workflows/ci.yml")).replace("\r\n", "\n")
    val jobs = workflow
      .split("(?m)(?=^  [a-z][a-z-]+:$)")
      .map(job => job.takeWhile(_ != ':').trim -> job)
      .toMap
    val docs = jobs("docs")
    val ready = jobs("pages-ready")
    val publish = jobs("pages")
    assert(
      workflow.contains("publish_pages:") && workflow.contains(
        "type: boolean\n        default: false"
      )
    )
    for job <- List(docs, publish) do
      assert(job.contains("github.ref == 'refs/heads/main'"))
      assert(
        job.contains(
          "github.event_name == 'push' || (github.event_name == 'workflow_dispatch' && inputs.publish_pages)"
        )
      )
    assert(docs.indexOf("mise run check:docs") >= 0)
    assert(docs.indexOf("mise run check:docs") < docs.indexOf("actions/upload-pages-artifact@"))
    assert(
      docs.contains("path: website/build") && docs.contains("if: steps.site.outputs.name != ''")
    )
    assert(docs.contains("pages_artifact: ${{ steps.site.outputs.name }}"))
    assert(docs.contains("name: ${{ steps.site.outputs.name }}"))
    assert(ready.contains("needs: [ci-ok, docs, native-programs]"))
    assert(ready.contains("!cancelled()") && ready.contains("needs.ci-ok.result == 'success'"))
    assert(ready.contains("needs.docs.outputs.pages_artifact != ''"))
    assert(publish.contains("needs: [pages-ready, docs]"))
    assert(publish.contains("needs.pages-ready.result == 'success'"))
    assert(publish.contains("needs.pages-ready.outputs.head == github.sha"))
    for job <- List(ready, publish) do
      assert(job.contains("git/ref/heads/main") && job.contains("--jq .object.sha"))
    assert(publish.contains("artifact_name: ${{ needs.docs.outputs.pages_artifact }}"))
    assert(publish.contains("group: github-pages") && publish.contains("cancel-in-progress: false"))
    assert(publish.contains("steps.current.outputs.head == github.sha"))
    assert(
      publish.contains("name: github-pages") && publish.contains(
        "steps.deployment.outputs.page_url"
      )
    )
    assert(publish.contains("actions/deploy-pages@") && !publish.contains("checkout@"))
    for permission <- List("pages: write", "id-token: write") do
      assert(
        publish.contains(permission) && workflow.indexOf(permission) == workflow.lastIndexOf(
          permission
        )
      )
  }

  "scope lookups, job conditions and saves agree with the policy" in {
    val workflow = Files.readString(Path.of(".github/workflows/ci.yml")).replace("\r\n", "\n")
    val action = Files.readString(Path.of(".github/actions/scope/action.yml")).replace("\r\n", "\n")
    val names = Policy.slices.map(_.name)
    // The list is longer than one line of YAML.
    val needs = "needs: [scope, lint, docs, " + names.mkString(", ") + "]"
    assert(workflow.replaceAll("\\s+", " ").contains(needs))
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
    // What the task runs on Linux and macOS, without what it runs on Windows in its place.
    def runs(name: String) =
      task(name).mkString.split("\n").filter(_.startsWith("run = ")).mkString("\n")
    val half = """^\[tasks\."test:native:(\w+)"\]""".r
    val halves = tasks.flatMap(half.findFirstMatchIn(_)).map(_.group(1))
    val tested = halves.flatMap { name =>
      """(\w+)Native/testFull""".r
        .findAllMatchIn(runs("test:native:" + name))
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
    val windows =
      workflow.substring(workflow.indexOf("\n  windows-native:"), workflow.indexOf("\n  native:"))
    assert(windows.contains("runs-on: windows-2022"))
    assert(windows.contains("half: [" + halves.mkString(", ") + "]"))
    assert(windows.contains("fail-fast: false"))
    assert(windows.contains("run: mise run test:windows-native:${{ matrix.half }}"))
    val runner = read("scripts/ci/windows-native.ps1")
    assert(runner.contains("sbt --server $Commands"))
    // The script refuses a list of commands that does not match its pattern.
    val accepted = """ValidatePattern\('(.+)'\)""".r.findFirstMatchIn(runner).get.group(1)
    halves.foreach { name =>
      val run = task("test:windows-native:" + name).mkString
      val commands = """windows-native\.ps1 "([^"]+)"""".r.findFirstMatchIn(run).get.group(1)
      assert(commands.matches(accepted), name)
    }
    // Without a limit the test programs of one project can take all memory that Windows has.
    assert(runner.contains("$env:GC_MAXIMUM_HEAP_SIZE = '4G'"))
    assert(runner.contains("[test-counts") && runner.contains("[error"))
    // `kyo-net` has no Scala Native backend for Windows, so the projects that link it stay out.
    val notOnWindows =
      List("signalrNet", "signalrServerNet", "signalrClientNet", "signalrCompat")
    assert(notOnWindows.diff(tested) == Nil, "an exception that names no project")
    halves.foreach { name =>
      val linuxTask = runs("test:native:" + name)
      val windowsTask = task("test:windows-native:" + name).mkString
      val test = """(\w+)Native/testFull""".r
      val onLinux = test.findAllMatchIn(linuxTask).map(_.group(1)).toList
      val expected = onLinux.diff(notOnWindows)
      // A local run of the half on Windows takes the list of Windows, and there is no third list.
      val whole = task("test:native:" + name).mkString
      val local = whole.contains("run_windows = [") &&
        whole.contains("\"mise run test:windows-native:" + name + "\"")
      assert(local == (expected != onLinux), name)
      assert(test.findAllMatchIn(whole).size == onLinux.size, name)
      assert(windowsTask.contains("scripts/ci/windows-native.ps1"))
      assert(test.findAllMatchIn(windowsTask).map(_.group(1)).toList == expected)
    }
  }
  "only main saves linked native programs, and only PRs restore them" in {
    val workflow = Files.readString(Path.of(".github/workflows/ci.yml")).replace("\r\n", "\n")
    def job(name: String) =
      workflow.substring(workflow.indexOf("\n  " + name + ":\n")).split("\n\n").head
    val native = job("native")
    val steps = native.split("\n      - ").toList.drop(1)
    def index(text: String) =
      val found = steps.zipWithIndex.filter(_._1.contains(text)).map(_._2)
      assert(found.size == 1, text)
      found.head
    val restore = index("uses: actions/cache/restore@")
    val test = index("run: mise run test:native:")
    val trim = index("name: Drop intermediate native code")
    val save = index("uses: actions/cache/save@")
    assert(restore < test && test < trim && trim < save)
    assert(steps(restore).contains("if: github.event_name == 'pull_request'"))
    List(trim, save).foreach(i => assert(steps(i).contains("if: github.event_name == 'push'")))
    // A step that both restores and saves would let a PR save, or main start from old programs.
    assert(!native.contains("uses: actions/cache@"))
    // GitHub finds a cache only by the same paths in the same order.
    def paths(step: Int) =
      steps(step).substring(steps(step).indexOf("path: |"), steps(step).indexOf(" key: "))
    assert(paths(restore) == paths(save))
    val key = "key: native-programs-v1-${{ matrix.half }}-${{ github.sha }}"
    assert(steps(restore).contains(key) && steps(save).contains(key))
    val prefix = "restore-keys: native-programs-v1-${{ matrix.half }}-"
    assert(steps(restore).linesIterator.exists(_.trim == prefix))
    val prune = job("native-programs")
    assert(prune.contains("needs: native\n") && prune.contains("if: github.event_name == 'push'"))
    assert(prune.contains("actions: write") && !native.contains("actions: write"))
  }

  "the SignalR peers have one job for each system, and the task tells the runner each system" in {
    def read(path: String) = Files.readString(Path.of(path)).replace("\r\n", "\n")
    val workflow = read(".github/workflows/ci.yml")
    val jobs = List(
      Slice.Signalr -> "ubuntu-latest",
      Slice.SignalrMacos -> "macos-latest",
      Slice.SignalrWindows -> "windows-latest"
    )
    jobs.foreach { (slice, system) =>
      val job =
        workflow.substring(workflow.indexOf("\n  " + slice.name + ":\n")).split("\n\n").head
      assert(job.contains("runs-on: " + system + "\n"), slice.name)
      assert(job.trim.endsWith("- uses: ./.github/actions/signalr-peers"), slice.name)
    }
    // The night runs the systems that no path rule selects.
    assert("""\n  schedule:\n    - cron: '[^']+'\n""".r.findFirstIn(workflow).nonEmpty)
    val action = read(".github/actions/signalr-peers/action.yml")
    // The task is a shell file that reads the system with `uname`.
    assert(action.contains("- run: mise run check:signalr\n      shell: bash"))
    val task = read("mise-tasks/check/signalr")
    val systems = List(
      "Linux)\n    required=\" --require-runs linux\"",
      "Darwin) required=\" --require-runs macos\"",
      "required=\" --require-runs windows\""
    )
    systems.foreach(line => assert(task.contains(line), line))
    assert(task.contains("MINGW* | MSYS*)"))
    // The console program is built on each system, and tests itself where it runs.
    assert(task.contains("dotnet build ConsoleEvents "))
    assert(task.contains("ConsoleEvents.dll check"))
    // The Linux job has the liburing headers, so the self-check of the client has to find a ring.
    assert(action.contains("sudo apt-get install --yes --no-install-recommends liburing-dev"))
    assert(action.contains("SIGNALR_RING: ${{ runner.os == 'Linux' && 'ready' || '' }}"))
    assert(task.contains("    mise run check:signalr-backend\n"))
    val backend = read("mise-tasks/check/signalr-backend")
    List(
      "check no-name",
      "check server-first",
      "check after-http",
      "KYO_NET_BACKEND=io_uring check io-uring"
    ).foreach(line => assert(backend.contains("\n" + line + "\n"), line))
    // The job with no liburing runs the same cases and has to find no ring.
    val native = workflow.substring(workflow.indexOf("\n  native:"), workflow.indexOf("\n  tck:"))
    assert(native.contains("run: mise run check:signalr-backend\n"))
    assert(native.contains("SIGNALR_RING: missing\n") && !native.contains("liburing-dev"))
    // The load run is in the job that each change of a SignalR module selects.
    assert(
      action.contains("    - if: runner.os == 'Linux'\n      run: mise run check:signalr-load\n")
    )
    assert(task.trim.endsWith("exec sbt \"signalrCompatJVM/run $*$required\""))
  }
end WorkflowTest
