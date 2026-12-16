package moonrockz.ci

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.HexFormat
import kyo.{Json, Result}
import kyo.test.*
import Slice.*

class ScopeTest extends Test[Any]:
  private val linux = Selection(Set(Linux))
  private val all = Selection(Slice.values.toSet)

  "select" - {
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
      List("full,typo", "full,", "js,,macos").foreach { input =>
        assert(Policy.select("workflow_dispatch", Nil, input).isFailure)
      }
      List("push", "merge_group").foreach { event =>
        assert(Policy.select(event, List("ci:full"), "full") == Result.succeed(linux))
      }
    }

    "uses live labels before checking the diff and fails on API errors" in GitFixture.use { f =>
      val event = f.merge()
      val stale =
        Json.encode(event).replace("\"base\":", "\"labels\":[{\"name\":\"ci:macos\"}],\"base\":")
      def select(payload: String, labels: Result[CiError, List[String]]) =
        Ci.select("pull_request", payload, f.repo, "", f.checkout, (_, _) => labels)
      assert(select(stale, Result.succeed(Nil)) == Result.succeed(linux))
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
        assert(f.pr(event.copy(pull_request = pr.copy(head = None)), Nil) == linux)
        val wrong = Some(Wire.Revision(Some("2" * 40), None))
        assert(f.pr(event.copy(pull_request = pr.copy(head = wrong)), Nil) == linux)
        assert(f.pr(event.copy(pull_request = pr.copy(base = wrong)), Nil) == linux)
        f.git("mv", "core.scala", "openspec/specs/x/old.md")
        assert(f.pr(f.merge(), Nil).slices == linux.slices)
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
        assert(f.pr(event.copy(pull_request = event.pull_request.copy(head = fork)), Nil) == linux)
        f.write("openspec/specs/x/spec.md", "new rule")
        assert(f.pr(f.merge(), Nil) == first)
        f.write("openspec/port.yaml", "pin")
        val second = f.pr(f.merge(), Nil)
        assert(second.suffix != first.suffix)
        f.write("core.scala", "again")
        assert(f.pr(f.merge(), Nil).suffix != second.suffix)
    }
  }

  "ci-ok retains only successful new passes when a selected job fails" in {
    val states = Map(
      "linux" -> "cached",
      "macos" -> "run",
      "windows" -> "skip",
      "js" -> "skip",
      "native" -> "run",
      "tck" -> "skip"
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
    assert(Policy.evaluate(Map.empty, jobs, true).failures.size == 6)
  }
end ScopeTest
