package moonrockz.ci

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.HexFormat
import kyo.{Json, Result}
import kyo.test.*
import Slice.*

class ScopeTest extends Test[Any]:
  private val linux = Selection(Set(Linux))
  private val onPush = Selection(Set(Linux, Native, Signalr))
  private val withBrowser = Selection(Set(Linux, Browser))

  /** What a pull request runs when its diff cannot be proven: each slice that a path can select. */
  private val uncertain = Selection(Set(Linux, Browser, Signalr))
  private val all = Selection(Slice.values.toSet)

  "select" - {
    "selects Windows Native independently of Windows JVM and Linux Native" in {
      val expected = Result.succeed(Selection(Set(Linux, WindowsNative)))
      assert(Policy.select("pull_request", List("ci:windows-native"), "") == expected)
      assert(Policy.select("workflow_dispatch", Nil, "windows-native") == expected)
    }
    "selects the SignalR peers on macOS and Windows for a label, a manual run and the night only" in {
      val systems = List("signalr-macos" -> SignalrMacos, "signalr-windows" -> SignalrWindows)
      systems.foreach { (name, slice) =>
        val expected = Result.succeed(Selection(Set(Linux, slice)))
        assert(Policy.select("pull_request", List("ci:" + name), "") == expected)
        assert(Policy.select("workflow_dispatch", Nil, name) == expected)
      }
      val night = Result.succeed(Selection(Set(Linux, SignalrMacos, SignalrWindows)))
      assert(Policy.select("schedule", List("ci:full"), "full") == night)
      // The payload of the event names no commit before it, so no pass is reused.
      val event = """{"schedule":"17 7 * * *","repository":{"full_name":"fixture/repo"}}"""
      GitFixture.use { f =>
        val selected =
          Ci.select("schedule", event, f.repo, "", f.checkout, (_, _) => Result.succeed(Nil))
        assert(selected == night)
      }
      assert(
        Policy.select("pull_request", List("ci:signalr"), "") ==
          Result.succeed(Selection(Set(Linux, Signalr)))
      )
    }
    "adds known slices to Linux and only rejects unknown manual tokens" in {
      assert(
        Policy.select(
          "pull_request",
          List("bug", "ci:unknown", "ci:native", "ci:windows", "ci:windows"),
          "full"
        ) ==
          Result.succeed(Selection(Set(Linux, Windows, Native)))
      )
      assert(
        Policy.select("workflow_dispatch", Nil, " js, macos, tck ") ==
          Result.succeed(Selection(Set(Linux, Js, Macos, Tck)))
      )
      assert(Policy.select("workflow_dispatch", Nil, "full") == Result.succeed(all))
      assert(Policy.select("workflow_dispatch", Nil, "  ") == Result.succeed(linux))
      assert(Policy.select("workflow_dispatch", Nil, "\uFEFF\u00A0") == Result.succeed(linux))
      assert(
        Policy.select("workflow_dispatch", Nil, "\u00A0js,\u2007macos\u202F") ==
          Result.succeed(Selection(Set(Linux, Js, Macos)))
      )
      List("full,typo", "full,", "js,,macos", "\u001cwindows", "js,\u00A0").foreach { input =>
        assert(Policy.select("workflow_dispatch", Nil, input).isFailure)
      }
      assert(Policy.select("merge_group", List("ci:full"), "full") == Result.succeed(linux))
      assert(Policy.select("push", List("ci:full"), "full") == Result.succeed(onPush))
    }

    "adds Scala Native and the SignalR peers to code pushes" in
      GitFixture.use { f =>
        def push() = Ci.select(
          "push",
          s"""{"before":"${f.base}"}""",
          f.repo,
          "",
          f.checkout,
          (_, _) => Result.fail(CiError("A push has no labels"))
        )
        f.write("openspec/specs/x/spec.md", "rule")
        val _ = f.merge()
        assert(push() == Result.succeed(Selection(Set.empty)))
        f.write("core.scala", "changed")
        val _ = f.merge()
        assert(push() == Result.succeed(onPush))
      }

    "uses live labels before checking the diff and fails on API errors" in GitFixture.use { f =>
      val event = f.merge()
      val stale =
        Json.encode(event).replace("\"base\":", "\"labels\":[{\"name\":\"ci:macos\"}],\"base\":")
      def select(payload: String, labels: Result[CiError, List[String]]) =
        Ci.select("pull_request", payload, f.repo, "", f.checkout, (_, _) => labels)
      assert(select(stale, Result.succeed(Nil)) == Result.succeed(uncertain))
      assert(select(stale, Result.succeed(List("ci:full"))) == Result.succeed(all))
      val unavailable = Result.fail(CiError("API down"))
      assert(select(stale, unavailable) == unavailable)
      val noBase = """{"number":7,"pull_request":{}}"""
      assert(select(noBase, unavailable) == unavailable)
      assert(select(noBase, Result.succeed(Nil)).isFailure)
    }

    "skips only a proven requirements diff, never a move out of the code tree" in GitFixture.use {
      f =>
        List("openspec/specs/x/spec.md", "openspec/changes/x/tasks.md", "openspec/ears.yaml")
          .foreach(f.write(_, "rule"))
        val event = f.merge()
        assert(f.pr(event, List("ci:full")) == Selection(Set.empty))
        assert(f.checkout.compare(linux, f.base, None, f.repo) == Selection(Set.empty))
        assert(f.checkout.compare(linux, "0" * 40, None, f.repo) == linux)
        assert(f.checkout.compare(linux, "1" * 40, None, f.repo) == linux)
        val pr = event.pull_request
        assert(f.pr(event.copy(pull_request = pr.copy(head = None)), Nil) == uncertain)
        val wrong = Some(Wire.Revision(Some("2" * 40), None))
        assert(f.pr(event.copy(pull_request = pr.copy(head = wrong)), Nil) == uncertain)
        assert(f.pr(event.copy(pull_request = pr.copy(base = wrong)), Nil) == uncertain)
        f.git("mv", "core.scala", "openspec/specs/x/old.md")
        assert(f.pr(f.merge(), Nil).slices == linux.slices)
    }

    "include the SignalR peers for a change of a SignalR input and for the label" in GitFixture
      .use { f =>
        f.write("docs/readme.md", "text")
        assert(f.pr(f.merge(), Nil).slices == linux.slices)
        assert(f.pr(f.merge(), List("ci:signalr")).slices == Set(Linux, Signalr))
        f.write("modules/signalr-client/src/Client.scala", "client")
        assert(f.pr(f.merge(), Nil).slices == Set(Linux, Signalr))
        assert(f.pr(f.merge(), List("ci:js")).slices == Set(Linux, Js, Signalr))
        assert(
          f.pr(f.merge(), List("ci:signalr-macos")).slices == Set(Linux, Signalr, SignalrMacos)
        )
      }

    "name the paths that are SignalR inputs" in {
      List(
        "signalr-peers/dotnet/Hub/Program.cs",
        "signalr-peers/js/client.mjs",
        "browser-tests/package.json",
        "modules/signalr/src/main/scala/Wire.scala",
        "modules/signalr-server/src/main/scala/Server.scala",
        "modules/signalr-compat/src/main/scala/Matrix.scala",
        "modules/hubs/src/main/scala/Hub.scala",
        // The signal runs of the suite read the exit code of a host that a signal stopped.
        "modules/hosting/src/main/scala/moonrockz/lander/hosting/ServicePlan.scala",
        "modules/hosting/.jvm/src/main/scala/moonrockz/lander/hosting/ProcessSignals.scala",
        "signalr-peers/js/hold.mjs",
        "mise-tasks/check/signalr",
        "project/OpenSsl.scala"
      ).foreach(path => assert(Policy.signalrInput(path), path))
      List(
        "modules/core/src/main/scala/Core.scala",
        "modules/hosting-tck/src/main/scala/Contract.scala",
        "modules/logging/src/Logger.scala",
        "build.sbt",
        "docs/signalr-peers/readme.md",
        "browser-tests/page.spec.mjs",
        "website/docs/journeys/signalr.md"
      ).foreach(path => assert(!Policy.signalrInput(path), path))
    }

    "include browser inputs on additions, moves, deletion and live opt-in" in GitFixture.use { f =>
      val name = "modules/logging/src/Logger.scala"
      f.write("docs/readme.md", "text")
      assert(f.pr(f.merge(), Nil).slices == linux.slices)
      assert(f.pr(f.merge(), List("ci:browser")).slices == withBrowser.slices)
      f.write(name, "log")
      assert(f.pr(f.merge(), List("ci:js")).slices == Set(Linux, Js, Browser))
      val prior = f.git("rev-parse", "HEAD")
      f.git("mv", name, "docs/old")
      val head = f.merge()
      val changed = f.git(
        "commit-tree",
        f.git("write-tree"),
        "-m",
        "rename",
        "-p",
        prior,
        "-p",
        head.pull_request.head.flatMap(_.sha).get
      )
      f.git("update-ref", "HEAD", changed)
      val pr = head.pull_request.copy(base = Some(Wire.Revision(Some(prior), None)))
      assert(f.pr(head.copy(pull_request = pr), Nil).slices == withBrowser.slices)
      assert(Policy.select("workflow_dispatch", Nil, "browser") == Result.succeed(withBrowser))
    }

    "hashes raw entries and preserves earlier code changes under spec edits" in GitFixture.use {
      f =>
        f.write("core.scala", "changed")
        val event = f.merge()
        val first = f.pr(event, Nil)
        val blob = f.git("rev-parse", "HEAD:core.scala")
        val bytes = s"100644 blob $blob\tcore.scala\u0000".getBytes(UTF_8)
        val expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        assert(first == linux.copy(suffix = Some("7-" + expected)))
        val fork = event.pull_request.head.map(_.copy(repo = Some(Wire.Repo(Some("fork/repo")))))
        assert(
          f.pr(event.copy(pull_request = event.pull_request.copy(head = fork)), Nil) == linux
        )
        f.write("openspec/specs/x/spec.md", "new rule")
        assert(f.pr(f.merge(), Nil) == first)
        f.write("openspec/port.yaml", "pin")
        val second = f.pr(f.merge(), Nil)
        assert(second.suffix != first.suffix)
        f.write("core.scala", "again")
        assert(f.pr(f.merge(), Nil).suffix != second.suffix)
    }
  }

  "Git output limits count raw bytes before requirements filtering" in {
    val block = Array.fill[Byte](32768)(1)
    block(block.length - 1) = 0
    def read(extra: Int): Int =
      val chunks = List.fill(2048)(new java.io.ByteArrayInputStream(block)) :+
        new java.io.ByteArrayInputStream(new Array[Byte](extra))
      import scala.jdk.CollectionConverters.*
      val in = new java.io.SequenceInputStream(java.util.Collections.enumeration(chunks.asJava))
      var count = 0
      Checkout.entries(in)(_ => count += 1)
      count
    assert(read(0) == 2048)
    assert(scala.util.Try(read(1)).failed.toOption.exists(_.getMessage.contains("64 MiB")))
  }

  "ci-ok retains only successful new passes when a selected job fails" in {
    val states = Map(
      "linux" -> "cached",
      "macos" -> "run",
      "windows" -> "skip",
      "js" -> "skip",
      "native" -> "run",
      "windows-native" -> "skip",
      "tck" -> "skip",
      "browser" -> "skip",
      "signalr" -> "skip",
      "signalr-macos" -> "skip",
      "signalr-windows" -> "skip"
    )
    val jobs = states.map((s, d) => s -> (if d == "run" then "success" else "skipped")) ++
      List("scope", "lint", "docs").map(_ -> "success")
    assert(Policy.evaluate(states, jobs, true) == Verdict(List("macos", "native"), Nil))
    List("cancelled", "skipped", "failure").foreach { result =>
      assert(
        Policy.evaluate(states, jobs.updated("macos", result), true) ==
          Verdict(List("native"), List(s"macos: $result (scope: run)"))
      )
    }
    List("linux", "windows").foreach { s =>
      assert(Policy.evaluate(states, jobs.updated(s, "success"), true).failures.nonEmpty)
    }
    assert(Policy.evaluate(states, jobs, false).failures.nonEmpty)
    assert(Policy.evaluate(Map.empty, jobs, true).failures.size == Slice.values.length)
  }
end ScopeTest
