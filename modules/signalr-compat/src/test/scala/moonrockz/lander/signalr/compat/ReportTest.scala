package moonrockz.lander.signalr.compat

import kyo.test.*

/** The lines of a fixture program and the verdict of a pair (`R146`, `R147`, `R149`). */
class ReportTest extends Test[Any]:
  private def port(text: String): Port = Port.parse(text).getOrElse(sys.error(text))
  private def version(text: String): RuntimeVersion =
    RuntimeVersion.parse(text).getOrElse(sys.error(text))

  private val ours: Pair = Pair.Ours(OurClient.Jvm)
  private val dotnet11Client: Pair = Pair.OurServerWith(Partner.DotNetClient(DotNet.V11))
  private val dotnet10Client: Pair = Pair.OurServerWith(Partner.DotNetClient(DotNet.V10))
  private val aspnet10: Pair = Pair.OurClientWith(OurClient.Jvm, DotNet.V10)
  private val invoke: Vector[Scenario] = Vector(Scenario.Invoke)
  private val passed: Vector[ReportLine] = Vector(ReportLine.Passed(Scenario.Invoke))

  "R149 a port is a number from 1 to 65535 in its plain decimal form" in {
    assert(Port.parse("5000").map(_.number) == Some(5000))
    assert(Port.parse("65535").isDefined)
    assert(Port.parse("0").isEmpty)
    assert(Port.parse("65536").isEmpty)
    assert(Port.parse("-1").isEmpty)
    assert(Port.parse("0080").isEmpty)
    assert(Port.parse("80 ").isEmpty)
    assert(Port.parse("").isEmpty)
  }

  "R147 a runtime version has three numeric parts" in {
    assert(version("10.0.16").major == 10)
    assert(version("11.0.1").text == "11.0.1")
    assert(RuntimeVersion.parse("10.0").isEmpty)
    assert(RuntimeVersion.parse("10.0.1.2").isEmpty)
    assert(RuntimeVersion.parse("10.0.x").isEmpty)
    assert(RuntimeVersion.parse("10..1").isEmpty)
    assert(RuntimeVersion.parse("pass invoke").isEmpty)
  }

  "R149 each kind of line is read, and any other text is no result" in {
    assert(ReportLine.parse("ready 5000 5001") == ReportLine.Ready(port("5000"), port("5001")))
    assert(ReportLine.parse("runtime 10.0.16") == ReportLine.Runtime(version("10.0.16")))
    assert(ReportLine.parse("pass invoke") == ReportLine.Passed(Scenario.Invoke))
    assert(ReportLine.parse("pass invoke\r") == ReportLine.Passed(Scenario.Invoke))
    assert(
      ReportLine.parse("fail invoke: add(2, 3) gave 6") ==
        ReportLine.Failed(Scenario.Invoke, "add(2, 3) gave 6")
    )
    assert(ReportLine.parse("pass nothing") == ReportLine.Other("pass nothing"))
    assert(ReportLine.parse("fail invoke") == ReportLine.Other("fail invoke"))
    assert(ReportLine.parse("ready 5000") == ReportLine.Other("ready 5000"))
    assert(ReportLine.parse("ready 5000 0") == ReportLine.Other("ready 5000 0"))
    assert(ReportLine.parse("runtime ten") == ReportLine.Other("runtime ten"))
    assert(ReportLine.parse("info: listening") == ReportLine.Other("info: listening"))
    assert(ReportLine.parse("") == ReportLine.Other(""))
  }

  "R149 a reason with a line break is written as one line" in {
    val line = ReportLine.render(ReportLine.Failed(Scenario.Invoke, "first\npass invoke"))
    assert(line == "fail invoke: first pass invoke")
  }

  "R146 a pair whose client reports its scenario as passed passes" in
    assert(Judge.verdict(ours, invoke, Vector.empty, passed) == Verdict.Passed(Vector.empty))

  "R146 a pair that was asked for no scenario fails and says so" in {
    val verdict = Judge.verdict(ours, Vector.empty, Vector.empty, Vector.empty)
    assert(verdict.failures == Vector(Failure.NoScenario))
    assert(
      Judge.report(ours, Vector.empty, verdict) == Vector("FAIL ours-jvm: the pair ran no scenario")
    )
  }

  "R146 a client that ends with no result for a scenario fails the pair and names the scenario" in {
    val verdict = Judge.verdict(ours, invoke, Vector.empty, Vector(ReportLine.Other("crashed")))
    assert(verdict.failures == Vector(Failure.NoResult(Scenario.Invoke)))
    assert(
      Judge.report(ours, invoke, verdict) ==
        Vector("FAIL ours-jvm: invoke: the scenario did not run")
    )
  }

  "R149 a failed scenario fails the pair with the name of the pair, the scenario and the reason of the client" in {
    val lines = Vector(ReportLine.Failed(Scenario.Invoke, "add(2, 3) gave 6"))
    val verdict = Judge.verdict(
      dotnet11Client,
      invoke,
      Vector.empty,
      ReportLine.Runtime(version("11.0.1")) +: lines
    )
    assert(
      Judge.report(dotnet11Client, invoke, verdict) ==
        Vector("FAIL dotnet11-client: invoke: add(2, 3) gave 6")
    )
    assert(Judge.exitCode(Vector(verdict)) == 1)
  }

  "R149 the first result of a scenario counts, and a result for a scenario that was not asked for fails the pair" in {
    val twice =
      Vector(ReportLine.Failed(Scenario.Invoke, "first"), ReportLine.Passed(Scenario.Invoke))
    assert(
      Judge.scenarios(invoke, twice) == Vector(Failure.ScenarioFailed(Scenario.Invoke, "first"))
    )
    assert(Judge.scenarios(Vector.empty, passed) == Vector(Failure.NotExpected(Scenario.Invoke)))
  }

  "R147 a .NET client that runs on a runtime of another major version fails the pair" in {
    val lines = ReportLine.Runtime(version("11.0.1")) +: passed
    val verdict = Judge.verdict(dotnet10Client, invoke, Vector.empty, lines)
    assert(verdict.failures == Vector(Failure.WrongRuntime(DotNet.V10, version("11.0.1"))))
    assert(
      Judge.report(dotnet10Client, invoke, verdict) ==
        Vector("FAIL dotnet10-client: a .NET 10 program ran on the runtime 11.0.1")
    )
  }

  "R147 a .NET program that does not report its runtime fails the pair, and the runtime of a hub is read from the lines of the server" in {
    assert(
      Judge.verdict(dotnet10Client, invoke, Vector.empty, passed).failures ==
        Vector(Failure.NoRuntime(DotNet.V10))
    )
    val serverLines = Vector(ReportLine.Runtime(version("10.0.16")))
    assert(Judge.verdict(aspnet10, invoke, serverLines, passed).failures.isEmpty)
    assert(
      Judge.verdict(aspnet10, invoke, Vector.empty, passed).failures ==
        Vector(Failure.NoRuntime(DotNet.V10))
    )
  }

  "R149 the exit code is 0 only when there is a pair and every pair passed" in {
    val pass = Verdict.Passed(Vector.empty)
    val fail = Verdict.of(ours, Vector(Failure.NoScenario))
    assert(Judge.exitCode(Vector(pass, pass)) == 0)
    assert(Judge.exitCode(Vector(pass, fail)) == 1)
    assert(Judge.exitCode(Vector.empty) == 1)
  }

  "R149 a passed pair reports the number of its scenarios" in
    assert(
      Judge.report(ours, invoke, Verdict.Passed(Vector.empty)) == Vector(
        "pass ours-jvm: 1 scenarios"
      )
    )
end ReportTest
