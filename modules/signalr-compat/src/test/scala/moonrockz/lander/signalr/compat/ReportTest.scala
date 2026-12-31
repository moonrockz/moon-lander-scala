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

  "R149 a scenario that failed one time failed, before or after a pass, and a result for a scenario that was not asked for fails the pair" in {
    val failure = ReportLine.Failed(Scenario.Invoke, "first")
    val pass = ReportLine.Passed(Scenario.Invoke)
    val expected = Vector(Failure.ScenarioFailed(Scenario.Invoke, "first"))
    assert(Judge.scenarios(invoke, Vector(failure, pass)) == expected)
    assert(Judge.scenarios(invoke, Vector(pass, failure)) == expected)
    assert(
      Judge.scenarios(invoke, Vector(failure, ReportLine.Failed(Scenario.Invoke, "second"))) ==
        expected
    )
    assert(Judge.scenarios(Vector.empty, passed) == Vector(Failure.NotExpected(Scenario.Invoke)))
    assert(
      Judge.scenarios(Vector.empty, Vector(failure)) ==
        Vector(Failure.NotExpected(Scenario.Invoke))
    )
  }

  "R147 an official JavaScript client that loaded a package of another major version, or that names none, fails the pair" in {
    val official10 = Pair.OurServerWith(Partner.OfficialJs(DotNet.V10, JsHost.Node))
    def withPackage(text: String): Vector[ReportLine] = ReportLine.Package(version(text)) +: passed
    assert(Judge.verdict(official10, invoke, Vector.empty, withPackage("10.0.11")).failures.isEmpty)
    val wrong = Judge.verdict(official10, invoke, Vector.empty, withPackage("11.0.0"))
    assert(wrong.failures == Vector(Failure.WrongPackage(DotNet.V10, version("11.0.0"))))
    assert(
      Judge.report(official10, invoke, wrong) == Vector(
        "FAIL official10-node: the official JavaScript client 10 loaded the package 11.0.0"
      )
    )
    assert(
      Judge.verdict(official10, invoke, Vector.empty, passed).failures ==
        Vector(Failure.NoPackage(DotNet.V10))
    )
    // The runtime of a .NET program is no package of the JavaScript client.
    assert(
      Judge
        .verdict(official10, invoke, Vector.empty, ReportLine.Runtime(version("10.0.1")) +: passed)
        .failures == Vector(Failure.NoPackage(DotNet.V10))
    )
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

  "R149 a passed pair reports the number of its scenarios, and a part of them as a part" in {
    val all = Support.expected(ours)
    assert(
      Judge.report(ours, all, Verdict.Passed(Vector.empty)) == Vector("pass ours-jvm: 19 scenarios")
    )
    assert(
      Judge.report(ours, invoke, Verdict.Passed(Vector.empty)) ==
        Vector("pass ours-jvm: 1 of 19 scenarios")
    )
  }

  "R149 the last line counts the pairs that passed, and names the scenarios of a limited run" in {
    val pass = Verdict.Passed(Vector.empty)
    val fail = Verdict.of(ours, Vector(Failure.NoScenario))
    assert(Judge.summary(Vector(pass, fail, pass), None) == "2 of 3 pairs passed")
    assert(
      Judge.summary(Vector(pass), Some(Vector(Scenario.Invoke, Scenario.ServerStop))) ==
        "1 of 1 pairs passed, with only the scenarios invoke, server-stop"
    )
  }

  "R149 a program that did not start, and a pair with no client, say so in the report" in {
    val missing =
      Failure.NotStarted(Side.Client, Program("bun"), "the system cannot find the file")
    assert(
      missing.text == "the client program 'bun' did not start: the system cannot find the file"
    )
    assert(
      Failure.NotStarted(Side.Server, Program("dotnet"), "no").text ==
        "the server program 'dotnet' did not start: no"
    )
  }

  "R149 the exit code of a client is a failure only when it is not 0 and no line names a scenario that failed" in {
    val passed = Vector(ReportLine.Passed(Scenario.Invoke))
    val failed = passed :+ ReportLine.Failed(Scenario.Send, "no answer")
    val said = ClientTail.of("The page threw TypeError.")
    // What a client wrote is one line in a report, whatever it holds.
    assert(ClientTail.of("first\nFAIL x\r\npass y").text == "first FAIL x  pass y")
    assert(Judge.clientExit(passed, 0, said).isEmpty)
    assert(Judge.clientExit(failed, 1, said).isEmpty)
    // The failure holds what the client wrote last, which is where a client says its reason.
    assert(
      Judge.clientExit(passed, 3, said).map(_.text) ==
        Some(
          "the client ended with the exit code 3 and reported no scenario that failed; " +
            "its last lines: The page threw TypeError."
        )
    )
    assert(
      Judge.clientExit(Vector.empty, 2, said) == FaultCode.of(2).map(Failure.ClientExit(_, said))
    )
    // No value says that a process failed with the exit code 0.
    assert(FaultCode.of(0).isEmpty && FaultCode.of(-1).map(_.value) == Some(-1))
    assert(Judge.serverExit(0).isEmpty)
    assert(
      Judge.serverExit(7).map(_.text) ==
        Some("the server ended with the exit code 7 after it was stopped")
    )
  }

  "R158 the report of a silent run names its checks, and the last line counts pairs and silent runs each by itself" in {
    val silent = Run.Silent(OurClient.Js(JsHost.Node))
    val asked = Asked.of(silent)
    val lines = asked.checks.map(ReportLine.Passed(_))
    val passedRun = Judge.verdict(asked, Vector.empty, lines)
    val late = Judge.verdict(
      asked,
      Vector.empty,
      lines.init :+ ReportLine.Failed(SilentCheck.QuietCancel, "the cancel took 4000 milliseconds")
    )
    assert(Judge.report(asked, passedRun) == Vector("pass silent-node: 3 silent checks"))
    assert(
      Judge.report(asked, late) ==
        Vector("FAIL silent-node: silent-quiet-cancel: the cancel took 4000 milliseconds")
    )
    val none = Asked.Silent(OurClient.Js(JsHost.Node), Vector.empty)
    assert(Judge.verdict(none, Vector.empty, Vector.empty).failures == Vector(Failure.NoScenario))
    // A scenario of the list is nothing that a silent run was asked for, and a silent check
    // nothing that a pair was asked for.
    assert(
      Judge.verdict(asked, Vector.empty, lines :+ ReportLine.Passed(Scenario.Invoke)).failures ==
        Vector(Failure.NotExpected(Scenario.Invoke))
    )
    val stray =
      Judge.verdict(ours, invoke, Vector.empty, passed :+ ReportLine.Passed(SilentCheck.MuteStart))
    assert(
      stray.failures.map(_.text) ==
        Vector("silent-mute-start: the run was not asked for this silent check")
    )
    // A part of a silent run says so, as a part of a pair does.
    val part = Asked.Silent(OurClient.Js(JsHost.Node), Vector(SilentCheck.MuteStart))
    assert(
      Judge.report(part, Verdict.Passed(Vector.empty)) ==
        Vector("pass silent-node: 1 of 3 silent checks")
    )
    // What a run asks for goes with its kind.
    assert(Asked.of(Run.OfPair(ours), Some(invoke)) == Asked.OfPair(ours, invoke))
    assert(Asked.of(silent, Some(invoke)) == asked)
    val whole = Asked.of(Run.OfPair(ours))
    val pair = whole -> Verdict.Passed(Vector.empty)
    assert(Judge.summaryOf(Vector(pair)) == "1 of 1 pairs passed")
    assert(
      Judge.summaryOf(Vector(pair, asked -> passedRun, asked -> late)) ==
        "1 of 1 pairs passed, 1 of 2 silent runs passed"
    )
    assert(Judge.summaryOf(Vector(asked -> passedRun)) == "1 of 1 silent runs passed")
    // The last line names the scenarios of a run that was limited, from what was asked.
    val limited = Asked.OfPair(ours, invoke) -> Verdict.Passed(Vector.empty)
    assert(Judge.limitOf(Vector(whole, asked)).isEmpty)
    assert(Judge.limitOf(Vector(limited._1, asked)) == Some(invoke))
    assert(
      Judge.summaryOf(Vector(limited, asked -> passedRun)) ==
        "1 of 1 pairs passed, with only the scenarios invoke, 1 of 1 silent runs passed"
    )
  }
end ReportTest
