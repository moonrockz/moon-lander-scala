package moonrockz.lander.signalr.compat

import kyo.test.*
import kyo.test.prop.*

/** Laws of the pair list, of the scenario list, and of the rules that judge a run (`R145`, `R146`,
  * `R147`, `R149`).
  */
class CompatLaws extends PropertyTest[Any]:
  private val genPair: Gen[Pair] = Gen.oneOf(Pair.all*)
  private val genScenario: Gen[Scenario] = Gen.oneOf(Scenario.values.toSeq*)
  private val genReason: Gen[String] =
    Gen.list(Gen.oneOf("the sum was 6", "a b", ": ", "x")).map(_.take(4).mkString(" "))

  "R146 the matrix has fifteen pairs, nine of them with no Scala.js client, and each has a name of its own" in {
    assert(Pair.all.length == 15)
    assert(Pair.runnable.length == 9)
    assert(Pair.all.map(_.name).distinct.length == 15)
    assert(Pair.runnable.forall(pair => !pair.scalaJsClient))
    assert(
      Pair.runnable.map(_.name) == Vector(
        "ours-jvm",
        "dotnet10-client",
        "dotnet11-client",
        "official10-node",
        "official10-bun",
        "official11-node",
        "official11-bun",
        "aspnet10-jvm",
        "aspnet11-jvm"
      )
    )
  }

  "R145 the scenario list has these nineteen names, in the order of a run, with the stop of the server last" in {
    assert(
      Scenario.values.toVector.map(_.id.text) == Vector(
        "invoke",
        "send",
        "server-stream",
        "upload-stream",
        "stream-cancel",
        "regular-cancel",
        "others",
        "group",
        "others-in-group",
        "user",
        "client-result",
        "payload-round-trip",
        "payload-from-server",
        "invalid-arguments",
        "unknown-method",
        "fragments",
        "keep-alive-timeout",
        "close-reconnect",
        "server-stop"
      )
    )
    assert(Scenario.values.forall(scenario => Scenario.named(scenario.id.text).contains(scenario)))
    assert(Scenario.named("Invoke").isEmpty)
  }

  "R146 a pair is found by its name, and no other text names one" - forAll(genPair) { pair =>
    assert(Pair.named(pair.name) == Some(pair))
    assert(Pair.named(pair.name + "x").isEmpty)
  }

  "R146 every pair runs at least one scenario, and runs or skips each scenario of the list" -
    forAll(genPair) { pair =>
      val expected = Support.expected(pair)
      val skipped = Support.skipped(pair).map(_._1)
      assert(expected.nonEmpty)
      assert((expected ++ skipped).toSet == Scenario.values.toSet)
      assert(expected.intersect(skipped).isEmpty)
    }

  "R145 a scenario that every pair runs is never skipped" - forAll(genPair, genScenario) {
    (pair, scenario) =>
      assert(scenario.needs != Needs.Baseline || Support.of(pair, scenario) == Support.Runs)
  }

  "R145 a regular cancel is skipped with a .NET 10 side and with the official JavaScript client, and a stop of the server needs our server" -
    forAll(genPair, genScenario) { (pair, scenario) =>
      val support = Support.of(pair, scenario)
      scenario.needs match
        case Needs.RegularCancel =>
          val tenth = pair.partnerVersion.contains(DotNet.V10)
          assert((support == Support.Runs) == (!tenth && !pair.officialJsClient))
        case Needs.OurServer => assert((support == Support.Runs) == pair.ourServer)
        case Needs.Baseline => assert(support == Support.Runs)
    }

  "R149 a result line that a program writes reads back as the same line" -
    forAll(genScenario, genReason) { (scenario, reason) =>
      val passed = ReportLine.Passed(scenario)
      val failed = ReportLine.Failed(scenario, reason)
      assert(ReportLine.parse(ReportLine.render(passed)) == passed)
      assert(ReportLine.parse(ReportLine.render(failed)) == failed)
    }

  "R146 a pass after a failure of the same scenario does not take the failure back" -
    forAll(genPair, genReason) { (pair, reason) =>
      val asked = Support.expected(pair)
      val broken = asked.head
      val lines = asked.map(ReportLine.Passed(_)) :+ ReportLine.Failed(broken, reason)
      assert(Judge.scenarios(asked, lines) == Vector(Failure.ScenarioFailed(broken, reason)))
    }

  "R146 a pair whose client reports each asked scenario as passed, and nothing else, passes" -
    forAll(genPair) { pair =>
      val asked = Support.expected(pair)
      val lines = asked.map(ReportLine.Passed(_))
      assert(Judge.scenarios(asked, lines).isEmpty)
    }

  "R146 leaving out the result of one scenario fails that scenario and no other" -
    forAll(genPair) { pair =>
      val asked = Support.expected(pair)
      val missing = asked.head
      val lines = asked.tail.map(ReportLine.Passed(_))
      assert(Judge.scenarios(asked, lines) == Vector(Failure.NoResult(missing)))
    }
end CompatLaws
