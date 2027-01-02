package moonrockz.lander.signalr.compat

import kyo.test.*

/** The lines of a fixture program and the verdict of a pair (`R146`, `R147`, `R149`). */
class ReportTest extends Test[Any]:
  private def port(text: String): Port = Port.parse(text).getOrElse(sys.error(text))
  private def version(text: String): RuntimeVersion =
    RuntimeVersion.parse(text).getOrElse(sys.error(text))

  private val ours: Pair = Pair.Ours(OurServer.Jvm, OurClient.Jvm)
  private val dotnet11Client: Pair =
    Pair.OurServerWith(OurServer.Jvm, Partner.DotNetClient(DotNet.V11))
  private val dotnet10Client: Pair =
    Pair.OurServerWith(OurServer.Jvm, Partner.DotNetClient(DotNet.V10))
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
    val official10 = Pair.OurServerWith(OurServer.Jvm, Partner.OfficialJs(DotNet.V10, JsHost.Node))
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
      Failure.NotStarted(
        Side.Client,
        Program("bun"),
        StartReason.of("the system cannot find the file")
      )
    assert(
      missing.text == "the client program 'bun' did not start: the system cannot find the file"
    )
    assert(
      Failure.NotStarted(Side.Server, Program("dotnet"), StartReason.of("no\nFAIL x")).text ==
        "the server program 'dotnet' did not start: no FAIL x"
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
    val pair = SuiteResult.Ran(whole, Verdict.Passed(Vector.empty))
    assert(Judge.summaryOf(Vector(pair)) == "1 of 1 pairs passed")
    assert(
      Judge.summaryOf(
        Vector(pair, SuiteResult.Ran(asked, passedRun), SuiteResult.Ran(asked, late))
      ) ==
        "1 of 1 pairs passed, 1 of 2 silent runs passed"
    )
    assert(
      Judge.summaryOf(Vector(SuiteResult.Ran(asked, passedRun))) == "1 of 1 silent runs passed"
    )
    // The last line names the scenarios of a run that was limited, from what was asked.
    val limited = Asked.OfPair(ours, invoke)
    assert(Judge.limitOf(Vector(whole, asked)).isEmpty)
    assert(Judge.limitOf(Vector(limited, asked)) == Some(invoke))
    assert(
      Judge.summaryOf(
        Vector(
          SuiteResult.Ran(limited, Verdict.Passed(Vector.empty)),
          SuiteResult.Ran(asked, passedRun)
        )
      ) ==
        "1 of 1 pairs passed, with only the scenarios invoke, 1 of 1 silent runs passed"
    )
  }

  private val official11: ReportLine = ReportLine.Package(version("11.0.0"))
  private def runtimeOf(run: Run): Vector[ReportLine] = run match
    case Run.Signal(SignalServer.AspNet(hub), _) =>
      Vector(ReportLine.Runtime(version(s"${hub.major}.0.1")))
    case _ => Vector.empty

  "R159 a signal run passes with the connection and the reconnect of its server; Reconnect for the other cause fails it" in {
    Run.signals.foreach { run =>
      val asked = Asked.of(run)
      val (mine, other) = asked.checks.last match
        case SignalCheck.ReconnectAfterClose =>
          (SignalCheck.ReconnectAfterClose, SignalCheck.ReconnectAfterLoss)
        case _ => (SignalCheck.ReconnectAfterLoss, SignalCheck.ReconnectAfterClose)
      val connected = Vector(official11, ReportLine.Passed(SignalCheck.Connected))
      val good = Judge.verdict(asked, runtimeOf(run), connected :+ ReportLine.Passed(mine))
      assert(good.failures.isEmpty, run.name)
      assert(Judge.report(asked, good) == Vector(s"pass ${run.name}: 2 signal checks"))
      val wrong = Judge.verdict(asked, runtimeOf(run), connected :+ ReportLine.Passed(other))
      assert(wrong.failures == Vector(Failure.NoResult(mine), Failure.NotExpected(other)), run.name)
    }
    val ours = Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Terminate)
    val lost = Judge.verdict(
      ours,
      Vector.empty,
      Vector(
        official11,
        ReportLine.Passed(SignalCheck.Connected),
        ReportLine.Passed(SignalCheck.ReconnectAfterLoss)
      )
    )
    assert(
      Judge.report(ours, lost) == Vector(
        "FAIL signal-term-ours: signal-reconnect-after-close: the client did not report this",
        "FAIL signal-term-ours: signal-reconnect-after-loss: the server of this run gives another result"
      )
    )
  }

  "R159 Client that does not reconnect: the run fails with the check and the reason of the client" in {
    val asked = Asked.Signal(SignalServer.AspNet(DotNet.V10), StopSignal.Interrupt)
    val reason = "the connection closed and no reconnect began: no error"
    val lines = Vector(
      official11,
      ReportLine.Passed(SignalCheck.Connected),
      ReportLine.Failed(SignalCheck.ReconnectAfterClose, reason),
      ReportLine.Failed(SignalCheck.ReconnectAfterLoss, reason)
    )
    val verdict = Judge.verdict(asked, Vector(ReportLine.Runtime(version("10.0.14"))), lines)
    assert(
      Judge.report(asked, verdict) == Vector(
        s"FAIL signal-int-aspnet10: signal-reconnect-after-loss: $reason",
        "FAIL signal-int-aspnet10: signal-reconnect-after-close: the server of this run gives another result"
      )
    )
    // The lines that a program writes for these checks are read back.
    lines.foreach(line => assert(ReportLine.parse(ReportLine.render(line)) == line))
  }

  "R159 each partner of a signal run says what it is" in {
    val asked = Asked.Signal(SignalServer.AspNet(DotNet.V10), StopSignal.Terminate)
    val client = official11 +: asked.checks.map(ReportLine.Passed(_))
    val onEleven = Judge.verdict(asked, Vector(ReportLine.Runtime(version("11.0.0"))), client)
    assert(onEleven.failures == Vector(Failure.WrongRuntime(DotNet.V10, version("11.0.0"))))
    assert(
      Judge.verdict(asked, Vector.empty, client).failures == Vector(Failure.NoRuntime(DotNet.V10))
    )
    val ours = Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Terminate)
    val passes = ours.checks.map(ReportLine.Passed(_))
    assert(
      Judge.verdict(ours, Vector.empty, passes).failures == Vector(Failure.NoPackage(DotNet.V11))
    )
    val old = ReportLine.Package(version("10.0.0"))
    assert(
      Judge.verdict(ours, Vector.empty, old +: passes).failures ==
        Vector(Failure.WrongPackage(DotNet.V11, version("10.0.0")))
    )
  }

  "R159 the failures of the signal steps say which side did not do its part" in {
    val refused = FaultCode.of(1).map(SendFault.Refused(_)).getOrElse(sys.error("fault"))
    assert(
      Failure.SignalIgnored(StopSignal.Terminate).text ==
        "the server did not stop on SIGTERM: it still ran at the time limit"
    )
    assert(
      Failure.SignalNotSent(refused).text ==
        "the signal was not sent: the program that sends it ended with the exit code 1"
    )
    assert(
      Failure
        .SignalNotSent(
          SendFault.NotStarted(Program("kill"), StartReason.of("not found\npass signal-term-ours"))
        )
        .text ==
        "the signal was not sent: the program 'kill' did not start: not found pass signal-term-ours"
    )
    assert(
      Failure.SignalNotSent(SendFault.Slow).text ==
        "the signal was not sent: the program that sends it did not end within its time limit"
    )
    assert(
      Judge.serverExit(143).map(_.text) ==
        Some("the server ended with the exit code 143 after it was stopped")
    )
  }

  private val linux: SuiteHost = SuiteHost.Known(SuiteSystem.Linux)
  private val macOs: SuiteHost = SuiteHost.Known(SuiteSystem.MacOs)
  private val windows: SuiteHost = SuiteHost.Known(SuiteSystem.Windows)

  /** The signal runs whose server is not the Scala Native program. */
  private val signalRuns: Vector[Asked.Signal] =
    Run.signals.map(Asked.of(_)).collect {
      case signal: Asked.Signal if NativeRun.of(signal).isEmpty => signal
    }

  /** The signal runs that start no process on `host` under `rule`. */
  private def notRun(host: SuiteHost, rule: RequiredRuns): Vector[SuiteResult] =
    signalRuns.flatMap(SignalPlan.of(host, rule, _).left.toOption).map {
      case signal: NotRun => SuiteResult.SignalNotRun(signal)
      case native: NativeNotRun => SuiteResult.NativeDidNotRun(native)
    }

  "R159 Host that is not Linux: on a system with no signals of the suite each signal run is not run, and no report counts it as passed" in {
    assert(SuiteHost.named("Linux") == linux)
    assert(SuiteHost.named("Mac OS X") == macOs)
    Vector("Windows 11", "Windows Server 2022").foreach { name =>
      assert(SuiteHost.named(name) == windows, name)
    }
    Vector("linux", "Darwin", "macOS", "FreeBSD", "windows", "").foreach { name =>
      assert(SuiteHost.named(name) == SuiteHost.Other, name)
    }
    // Linux and macOS run each signal run.
    assert(notRun(linux, RequiredRuns.WhereSupported).isEmpty)
    assert(notRun(macOs, RequiredRuns.WhereSupported).isEmpty)
    val missing = notRun(SuiteHost.Other, RequiredRuns.WhereSupported)
    assert(missing.length == 6)
    assert(
      missing.flatMap(Judge.reportOf(_)) ==
        signalRuns
          .map(_.run)
          .map(run =>
            s"not run ${run.name}: the suite sends signals on Linux, macOS and Windows only"
          )
    )
    val passed = Verdict.Passed(Vector.empty)
    val pair = Asked.of(Run.OfPair(ours))
    val silent = Asked.of(Run.Silent(OurClient.Jvm))
    val rest = Vector(SuiteResult.Ran(pair, passed), SuiteResult.Ran(silent, passed))
    assert(
      Judge.summaryOf(rest ++ missing) ==
        "1 of 1 pairs passed, 1 of 1 silent runs passed, 6 signal runs not run"
    )
    assert(Judge.exitOf(rest ++ missing) == 0)
    assert(Judge.summaryOf(missing.take(1)) == "1 signal run not run")
  }

  "R159 Only signal runs on a host that is not Linux: the task fails, because no run ran" in {
    val missing = notRun(SuiteHost.Other, RequiredRuns.WhereSupported)
    assert(Judge.summaryOf(missing) == "6 signal runs not run")
    assert(Judge.exitOf(missing) == 1)
    assert(Judge.exitOf(missing.take(1)) == 1)
    assert(Judge.exitOf(Vector.empty) == 1)
  }

  "R159 Signal runs that are required: a runner that reads another system than the task fails each signal run and names both systems" in {
    val passed = Verdict.Passed(Vector.empty)
    val pair = SuiteResult.Ran(Asked.of(Run.OfPair(ours)), passed)
    val refused = notRun(macOs, RequiredRuns.Required(SuiteSystem.Linux))
    assert(refused.length == 6)
    assert(
      refused.flatMap(Judge.reportOf(_)) ==
        signalRuns
          .map(_.run)
          .map(run =>
            s"FAIL ${run.name}: the signal run did not run: " +
              "the task read Linux, and the runner read macOS"
          )
    )
    assert(Judge.exitOf(pair +: refused) == 1)
    assert(Judge.exitOf(pair +: refused.take(1)) == 1)
    // The last line says that they failed, as the exit code does.
    assert(Judge.summaryOf(pair +: refused) == "1 of 1 pairs passed, 6 signal runs failed")
    assert(Judge.summaryOf(pair +: refused.take(1)) == "1 of 1 pairs passed, 1 signal run failed")
    // A runner that knows no way at all is refused the same way, and not listed as not run.
    val unknown = notRun(SuiteHost.Other, RequiredRuns.Required(SuiteSystem.Windows))
    assert(
      unknown.flatMap(Judge.reportOf(_)).take(1) == Vector(
        "FAIL signal-int-ours: the signal run did not run: the task read Windows, " +
          "and the runner read a system that the suite does not know"
      )
    )
    assert(Judge.exitOf(pair +: unknown) == 1)
    // A runner that reads the system of the task runs what that system runs.
    assert(notRun(linux, RequiredRuns.Required(SuiteSystem.Linux)).isEmpty)
    assert(notRun(macOs, RequiredRuns.Required(SuiteSystem.MacOs)).isEmpty)
    val signal = signalRuns.head
    val ran = SuiteResult.Ran(signal, passed)
    val failed = SuiteResult.Ran(signal, Verdict.of(signal.run, Vector(Failure.NoScenario)))
    assert(Judge.exitOf(Vector(pair, ran)) == 0)
    assert(Judge.exitOf(Vector(pair, failed)) == 1)
    assert(
      Judge.summaryOf(Vector(pair, ran, failed)) == "1 of 1 pairs passed, 1 of 2 signal runs passed"
    )
    assert(Judge.reportOf(ran) == Vector("pass signal-int-ours: 2 signal checks"))
  }

  "R169 Terminate runs on Windows: the three are not run with the reason, the three interrupt runs run, and the task passes" in {
    val passed = Verdict.Passed(Vector.empty)
    Vector(RequiredRuns.WhereSupported, RequiredRuns.Required(SuiteSystem.Windows)).foreach {
      rule =>
        val plans = signalRuns.flatMap(SignalPlan.of(windows, rule, _).toOption)
        assert(
          plans.map(_.asked.run.name) ==
            Vector("signal-int-ours", "signal-int-aspnet10", "signal-int-aspnet11")
        )
        val missing = notRun(windows, rule)
        assert(
          missing.flatMap(Judge.reportOf(_)) ==
            Vector("signal-term-ours", "signal-term-aspnet10", "signal-term-aspnet11").map(name =>
              s"not run $name: the suite has no way to send the event of SIGTERM on Windows"
            )
        )
        val results =
          SuiteResult.Ran(Asked.of(Run.OfPair(ours)), passed) +:
            (plans.map(plan => SuiteResult.Ran(plan.asked, passed)) ++ missing)
        assert(
          Judge.summaryOf(results) ==
            "1 of 1 pairs passed, 3 of 3 signal runs passed, 3 signal runs not run"
        )
        assert(Judge.exitOf(results) == 0)
    }
  }

  "R169 Only a terminate run on Windows: the task fails, because no run ran" in {
    val missing = notRun(windows, RequiredRuns.Required(SuiteSystem.Windows))
    assert(missing.length == 3)
    assert(Judge.exitOf(missing.take(1)) == 1)
    assert(Judge.exitOf(missing) == 1)
  }

  /** The seventeen runs with a side that is the Scala Native program: a law names them. */
  private val nativeRuns: Vector[Asked] =
    Run.all.map(Asked.of(_)).filter(NativeRun.of(_).nonEmpty)
  private val nativeNames: Vector[String] = nativeRuns.map(_.run.name)

  /** The runs of the Scala Native program that start no process on `host` under `rule`. */
  private def nativeNotRun(host: SuiteHost, rule: RequiredRuns): Vector[SuiteResult] =
    nativeRuns.flatMap(NativeNotRun.of(host, rule, _)).map(SuiteResult.NativeDidNotRun(_))

  "R614 Windows: the runs of the Scala Native program are not run with the reason, no count holds them as passed, and the task passes" in {
    val passed = SuiteResult.Ran(Asked.of(Run.OfPair(ours)), Verdict.Passed(Vector.empty))
    Vector(RequiredRuns.WhereSupported, RequiredRuns.Required(SuiteSystem.Windows)).foreach {
      rule =>
        val missing = nativeNotRun(windows, rule)
        assert(
          missing.flatMap(Judge.reportOf(_)) ==
            nativeNames.map(name =>
              s"not run $name: Kyo has no network backend for Scala Native on this system"
            )
        )
        assert(Judge.summaryOf(passed +: missing) == "1 of 1 pairs passed, 17 native runs not run")
        assert(Judge.exitOf(passed +: missing) == 0)
    }
  }

  "R614 macOS: the runs of the Scala Native program are not run with the Kyo issue as the reason, no count holds them as passed, and the task passes" in {
    val passed = SuiteResult.Ran(Asked.of(Run.OfPair(ours)), Verdict.Passed(Vector.empty))
    Vector(RequiredRuns.WhereSupported, RequiredRuns.Required(SuiteSystem.MacOs)).foreach { rule =>
      val missing = nativeNotRun(macOs, rule)
      assert(
        missing.flatMap(Judge.reportOf(_)) ==
          nativeNames.map(name =>
            s"not run $name: Kyo opens no connection from Scala Native on macOS yet (getkyo/kyo#2283)"
          )
      )
      assert(Judge.summaryOf(passed +: missing) == "1 of 1 pairs passed, 17 native runs not run")
      assert(Judge.exitOf(passed +: missing) == 0)
      assert(Judge.exitOf(missing) == 1)
    }
  }

  "R614 Only a native pair on Windows: the task fails, because no run ran" in {
    val missing = nativeNotRun(windows, RequiredRuns.WhereSupported).take(1)
    assert(Judge.summaryOf(missing) == "1 native run not run")
    assert(Judge.exitOf(missing) == 1)
  }

  "R614 Required system that the runner does not read: each run of the Scala Native program fails and names both systems" in {
    val passed = SuiteResult.Ran(Asked.of(Run.OfPair(ours)), Verdict.Passed(Vector.empty))
    val refused = nativeNotRun(windows, RequiredRuns.Required(SuiteSystem.Linux))
    assert(
      refused.flatMap(Judge.reportOf(_)) ==
        nativeNames.map(name =>
          s"FAIL $name: the native run did not run: the task read Linux, and the runner read Windows"
        )
    )
    assert(Judge.summaryOf(passed +: refused) == "1 of 1 pairs passed, 17 native runs failed")
    assert(Judge.exitOf(passed +: refused) == 1)
    assert(Judge.exitOf(passed +: refused.take(1)) == 1)
    // The two kinds of runs that need their system are counted by themselves.
    val both = refused ++ notRun(windows, RequiredRuns.Required(SuiteSystem.Linux))
    assert(
      Judge.summaryOf(passed +: both) ==
        "1 of 1 pairs passed, 6 signal runs failed, 17 native runs failed"
    )
    Vector(RequiredRuns.WhereSupported, RequiredRuns.Required(SuiteSystem.Linux)).foreach { rule =>
      assert(nativeNotRun(linux, rule).isEmpty)
    }
  }
end ReportTest
