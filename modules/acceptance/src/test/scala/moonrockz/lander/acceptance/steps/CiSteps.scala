package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import moonrockz.ci.*
import moonrockz.ci.Slice.*

final class CiSteps extends ScalaDsl with EN:
  private val linuxOnly = List("linux")
  private val both = List("linux", "macos")
  private val labels = List("ci:macos")
  private var markers = Set.empty[(String, String)]
  private var jobs = Map.empty[Slice, Decision]
  private var key = ""
  private var last = Verdict(Nil, Nil)

  // The same checked-out tree and event are used on every retry. Only live labels and hits change.
  // Lazy so non-CI Cucumber scenarios do not spawn throwaway git repositories on construction.
  private lazy val selections: (Selection, Selection) = GitFixture.use { git =>
    git.write("core.scala", "changed")
    val event = git.merge()
    (git.pr(event, Nil), git.pr(event, labels))
  }
  private def initial: Selection = selections._1
  private def expanded: Selection = selections._2

  private def schedule(selection: Selection): Unit =
    key = selection.suffix.getOrElse(sys.error("Expected same-repository PR key"))
    val hits = Policy.slices.filter(s => markers.contains(key -> s.name)).toSet
    jobs = Policy.plan(selection, hits)

  private def complete(
      succeeded: List[String],
      cancelled: List[String] = Nil,
      missing: Option[String] = None
  ): Unit =
    val validations = List("scope", "lint", "docs").filterNot(missing.contains).map(_ -> "success")
    val outcomes = Policy.slices.map { slice =>
      val name = slice.name
      name -> (if succeeded.contains(name) then "success"
               else if cancelled.contains(name) then "cancelled"
               else "skipped")
    }
    last = Policy.evaluate(
      jobs.map((s, d) => s.name -> d.name),
      (validations ++ outcomes).toMap,
      key.nonEmpty
    )
    markers ++= last.passed.map(key -> _)
  end complete

  Given("Linux has a pass for this code") { () =>
    schedule(initial)
    complete(linuxOnly)
    assert(last == Verdict(linuxOnly, Nil))
  }
  Given("Linux passed and macOS was cancelled") { () =>
    schedule(expanded)
    complete(linuxOnly, List("macos"))
  }
  Given("Linux and macOS have passes for this code") { () =>
    schedule(expanded)
    complete(both)
    assert(last == Verdict(both, Nil))
  }
  Then("the gate failed and saved only Linux") { () =>
    assert(last.failures.nonEmpty && last.passed == linuxOnly)
  }
  When("I add the macOS label and rerun the original event")(() => schedule(expanded))
  When("I rerun the unchanged pull request")(() => schedule(expanded))
  Then("only macOS runs and Linux reuses its pass") { () =>
    assert(
      jobs.filter(_._2 != Decision.Skip) == Map(Linux -> Decision.Cached, Macos -> Decision.Run)
    )
  }
  Then("a successful macOS job completes the gate") { () =>
    complete(List("macos"))
    assert(last == Verdict(List("macos"), Nil))
  }
  Then("no code job runs and no new passes are saved") { () =>
    assert(
      jobs.filter(_._2 != Decision.Skip) == Map(Linux -> Decision.Cached, Macos -> Decision.Cached)
    )
    complete(Nil)
    assert(last == Verdict(Nil, Nil))
  }
  Then("every validation is still required") { () =>
    List("scope", "lint", "docs").foreach { name =>
      complete(Nil, missing = Some(name))
      assert(last.failures == List(name + " must succeed"))
    }
  }
end CiSteps
