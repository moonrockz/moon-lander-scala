package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.file.{Files, Path}
import moonrockz.lander.signalr.HubValue
import moonrockz.lander.signalr.compat.*

/** The rules of the compatibility suite that need no peer (`R145` to `R150`). The pairs themselves
  * run against real peers in `mise run check:signalr`.
  */
final class SignalRCompatibilitySteps extends ScalaDsl with EN:
  private val aspnet10: Pair = Pair.OurClientWith(OurClient.Jvm, DotNet.V10)
  private val dotnet10Client: Pair =
    Pair.OurServerWith(OurServer.Jvm, Partner.DotNetClient(DotNet.V10))
  private val dotnet11Client: Pair =
    Pair.OurServerWith(OurServer.Jvm, Partner.DotNetClient(DotNet.V11))
  private val official10: Pair =
    Pair.OurServerWith(OurServer.Jvm, Partner.OfficialJs(DotNet.V10, JsHost.Node))
  private val ours: Pair = Pair.Ours(OurServer.Jvm, OurClient.Jvm)

  /** One judged run: the pair, what its client was asked for, and the verdict. */
  final private case class Judged(pair: Pair, asked: Vector[Scenario], verdict: Verdict):
    def report: Vector[String] = Judge.report(pair, asked, verdict)

  private var judged = Vector.empty[Judged]
  private var silentReport = Vector.empty[String]
  private var silentVerdict = Option.empty[Verdict]
  private var pinCheck = Option.empty[Either[PinFault, SdkVersion]]
  private var sampleText = Option.empty[String]

  private def runtime(text: String): ReportLine =
    ReportLine.Runtime(RuntimeVersion.parse(text).getOrElse(sys.error(text)))

  /** The line in which the partner of `pair` names its own version: a .NET program its runtime, and
    * the official JavaScript client its package.
    */
  private def ownVersion(pair: Pair): Vector[ReportLine] =
    pair.partnerVersion.toVector.map { version =>
      val own = RuntimeVersion.parse(s"${version.major}.0.1").getOrElse(sys.error("version"))
      if pair.officialJsClient then ReportLine.Package(own) else ReportLine.Runtime(own)
    }

  private def judge(
      pair: Pair,
      asked: Vector[Scenario],
      server: Vector[ReportLine],
      client: Vector[ReportLine]
  ): Judged =
    Judged(pair, asked, Judge.verdict(pair, asked, server, client))

  /** A run of `pair` in which the client passes each scenario but `without`, and says `failed`. */
  private def runOf(
      pair: Pair,
      without: Set[Scenario] = Set.empty,
      failed: Vector[ReportLine] = Vector.empty
  ): Judged =
    val asked = Support.expected(pair)
    val results = asked.filterNot(without).map(ReportLine.Passed(_)) ++ failed
    pair match
      case Pair.OurClientWith(_, _) => judge(pair, asked, ownVersion(pair), results)
      case _ => judge(pair, asked, Vector.empty, ownVersion(pair) ++ results)

  // ---- j33.scenarios ----------------------------------------------------------------------------

  When("the suite lists its pairs and its scenarios") { () =>
    judged = Pair.all.map(pair => runOf(pair))
  }

  Then("thirty pairs can run, and each of them runs at least one scenario of the one list") { () =>
    assert(Pair.all.length == 30, s"${Pair.all.length} pairs can run")
    assert(Pair.all.map(_.name).distinct.length == 30)
    assert(Pair.all.forall(pair => Support.expected(pair).nonEmpty))
    assert(Pair.all.forall(pair => Support.expected(pair).forall(Scenario.values.contains)))
    assert(Scenario.values.map(_.id.text).distinct.length == Scenario.values.length)
  }

  Then(
    "our client does not run regular cancel with the ASP.NET Core .NET 10 hub, and the report says that .NET 10 does not support it"
  ) { () =>
    assert(!Support.expected(aspnet10).contains(Scenario.RegularCancel))
    assert(!Support.expected(dotnet10Client).contains(Scenario.RegularCancel))
    assert(
      Support
        .expected(Pair.OurClientWith(OurClient.Jvm, DotNet.V11))
        .contains(Scenario.RegularCancel)
    )
    val report =
      judged.find(_.pair == aspnet10).map(_.report).getOrElse(sys.error("no run of the pair"))
    assert(
      report.exists(line => line.contains("regular-cancel") && line.contains(".NET 10")),
      report.toString
    )
  }

  // ---- j33.browser and j33.silent ----------------------------------------------------------------

  Then(
    "the page of Chromium runs seventeen scenarios, and its report says that the hub with the short client timeout has another origin than the page"
  ) { () =>
    val page = Pair.OursInChromium(OurServer.Jvm)
    assert(Support.expected(page).length == 17, Support.expected(page).toString)
    val report =
      judged.find(_.pair == page).map(_.report).getOrElse(sys.error("no run of the pair"))
    assert(report.headOption.contains("pass ours-chromium: 17 scenarios"), report.toString)
    assert(
      List("keep-alive-timeout", "close-reconnect").forall(name =>
        report.exists(line => line.contains(name) && line.contains("another origin than the page"))
      ),
      report.toString
    )
  }

  When(
    "the Scala.js client in Bun ends with no result for the cancel check of a silent run"
  ) { () =>
    val asked = Asked.of(Run.Silent(OurClient.Js(JsHost.Bun)))
    val lines = asked.checks.filterNot(_ == SilentCheck.QuietCancel).map(ReportLine.Passed(_))
    val verdict = Judge.verdict(asked, Vector.empty, lines)
    silentVerdict = Some(verdict)
    silentReport = Judge.report(asked, verdict)
  }

  Then("the silent run fails, and its report names the client and the check") { () =>
    assert(silentVerdict.exists(_.failures.nonEmpty), silentVerdict.toString)
    assert(
      silentReport == Vector("FAIL silent-bun: silent-quiet-cancel: the silent check did not run"),
      silentReport.toString
    )
    assert(Judge.exitCode(silentVerdict.toVector) != 0)
  }

  Then("the suite has four silent runs, each with the three silent checks") { () =>
    assert(
      Run.silent.map(_.name) == Vector("silent-jvm", "silent-native", "silent-node", "silent-bun")
    )
    assert(Run.silent.forall(_.expected == SilentCheck.values.toVector))
  }

  When(
    "a pair runs no scenario, a client ends with no result for the group scenario, and the group scenario fails for the .NET 11 client"
  ) { () =>
    judged = Vector(
      judge(ours, Vector.empty, Vector.empty, Vector.empty),
      runOf(ours, without = Set(Scenario.Group)),
      runOf(
        dotnet11Client,
        without = Set(Scenario.Group),
        failed = Vector(ReportLine.parse("fail group: the note did not arrive"))
      )
    )
  }

  Then(
    "each run fails, and its report names the pair, the scenario, and the reason that the client gave"
  ) { () =>
    assert(
      judged.map(_.verdict.failures) == Vector(
        Vector(Failure.NoScenario),
        Vector(Failure.NoResult(Scenario.Group)),
        Vector(Failure.ScenarioFailed(Scenario.Group, "the note did not arrive"))
      )
    )
    assert(judged(0).report == Vector("FAIL ours-jvm: the pair ran no scenario"))
    assert(judged(1).report == Vector("FAIL ours-jvm: group: the scenario did not run"))
    assert(judged(2).report == Vector("FAIL dotnet11-client: group: the note did not arrive"))
  }

  Then("the task ends with a nonzero exit code") { () =>
    assert(judged.forall(run => Judge.exitCode(Vector(run.verdict)) != 0))
    // One failed pair fails the task, whatever the others did, and so does a run of no pair.
    assert(Judge.exitCode(Pair.all.map(pair => runOf(pair).verdict) :+ judged(2).verdict) != 0)
    assert(Judge.exitCode(Vector.empty) != 0)
  }

  // ---- j33.task ---------------------------------------------------------------------------------

  When("every expected scenario of every pair passes") { () =>
    judged = Pair.all.map(pair => runOf(pair))
  }

  Then(
    "the task ends with the exit code 0, and lists each scenario that a pair did not run with the reason"
  ) { () =>
    assert(Judge.exitCode(judged.map(_.verdict)) == 0)
    judged.foreach { run =>
      val skipped = Support.skipped(run.pair)
      assert(run.verdict == Verdict.Passed(skipped))
      assert(run.report.head == s"pass ${run.pair.name}: ${run.asked.length} scenarios")
      assert(run.report.tail.length == skipped.length)
      skipped.foreach { case (scenario, reason) =>
        assert(
          run.report.exists(line => line.contains(scenario.id.text) && line.contains(reason.text))
        )
      }
    }
    // Each scenario of the list is run or named by every pair.
    assert(
      judged.forall(run =>
        run.asked.length + Support.skipped(run.pair).length == Scenario.values.length
      )
    )
  }

  // ---- j33.peers --------------------------------------------------------------------------------

  When("the net10.0 client reports the runtime 11.0.1") { () =>
    val asked = Support.expected(dotnet10Client)
    judged = Vector(
      judge(
        dotnet10Client,
        asked,
        Vector.empty,
        runtime("11.0.1") +: asked.map(ReportLine.Passed(_))
      )
    )
  }

  Then("the run fails, and its report names the pair and the runtime") { () =>
    val found = RuntimeVersion.parse("11.0.1").getOrElse(sys.error("version"))
    assert(
      judged.map(_.verdict.failures) == Vector(Vector(Failure.WrongRuntime(DotNet.V10, found)))
    )
    assert(
      judged.head.report == Vector(
        "FAIL dotnet10-client: a .NET 10 program ran on the runtime 11.0.1"
      )
    )
    assert(Judge.exitCode(judged.map(_.verdict)) != 0)
    // A .NET program that does not say its runtime is no proof either.
    val silent = judge(
      dotnet10Client,
      judged.head.asked,
      Vector.empty,
      judged.head.asked.map(ReportLine.Passed(_))
    )
    assert(silent.verdict.failures == Vector(Failure.NoRuntime(DotNet.V10)))
  }

  When("the official client 10 in Node.js reports the package 11.0.0") { () =>
    val asked = Support.expected(official10)
    val found = RuntimeVersion.parse("11.0.0").getOrElse(sys.error("version"))
    judged = Vector(
      judge(
        official10,
        asked,
        Vector.empty,
        ReportLine.Package(found) +: asked.map(ReportLine.Passed(_))
      )
    )
  }

  Then("the run fails, and its report names the pair and the package") { () =>
    val found = RuntimeVersion.parse("11.0.0").getOrElse(sys.error("version"))
    assert(
      judged.map(_.verdict.failures) == Vector(Vector(Failure.WrongPackage(DotNet.V10, found)))
    )
    assert(
      judged.head.report == Vector(
        "FAIL official10-node: the official JavaScript client 10 loaded the package 11.0.0"
      )
    )
    assert(Judge.exitCode(judged.map(_.verdict)) != 0)
    // A client that does not say its package is no proof either.
    val asked = Support.expected(official10)
    val silent = judge(official10, asked, Vector.empty, asked.map(ReportLine.Passed(_)))
    assert(silent.verdict.failures == Vector(Failure.NoPackage(DotNet.V10)))
  }

  // ---- j33.payloads -----------------------------------------------------------------------------

  When("the sample record is written as JSON and read back") { () =>
    sampleText = Sample.codec.encode(Sample.standard).toEither.toOption.map(_.toJsonText)
  }

  Then(
    "the text is the one that the .NET fixture writes, and the record that was read equals the sample"
  ) { () =>
    val fixtureText =
      """{"userName":"ana é 😀","priority":2,"data":"AAH+/w==","sentAt":"2026-12-01T10:15:00.1234567Z",""" +
        """"total":9007199254740991,"grid":[[1,2],[],[-3]]}"""
    def value(text: String): HubValue = HubValue.parseJson(text).getOrElse(sys.error(text))
    val text = sampleText.getOrElse(sys.error("The sample has no wire form."))
    assert(value(text) == value(fixtureText))
    assert(Sample.codec.decode(value(text)).toEither == Right(Sample.standard))
    assert(Sample.codec.decode(value(fixtureText)).toEither == Right(Sample.standard))
  }

  // ---- j33.pins ---------------------------------------------------------------------------------

  When("global.json names another SDK than the mise pin") { () =>
    pinCheck = Some(
      Pins.check(
        GlobalJson("""{"sdk": {"version": "11.0.102", "rollForward": "disable"}}"""),
        MiseConfig("[tools]\ndotnet = [\"11.0.101\", \"10.0.405\"]\n")
      )
    )
  }

  Then("the pin check fails and names both versions") { () =>
    val text =
      pinCheck.flatMap(_.left.toOption).map(_.text).getOrElse(sys.error("The pin check passed."))
    assert(text.contains("11.0.102") && text.contains("11.0.101"), text)
  }

  Then("global.json and the mise pin of this repository name the same SDK") { () =>
    val root = Path.of(sys.props(Layout.RootProperty))
    val here = Pins.check(
      GlobalJson(Files.readString(root.resolve(Pins.GlobalJsonPath))),
      MiseConfig(Files.readString(root.resolve(Pins.MiseConfigPath)))
    )
    assert(here.isRight, here.left.toOption.map(_.text).getOrElse(""))
  }

  // ---- j34.signal -------------------------------------------------------------------------------
  // The rules of the signal leg that need no process. The runs themselves send a signal to a real
  // server in `mise run check:signalr` on Linux, macOS and Windows.

  private var signalRuns = Vector.empty[Run]
  private var signalReport = Vector.empty[String]
  private var signalVerdict = Option.empty[Verdict]
  private var suiteResults = Vector.empty[SuiteResult]
  private val passedRun: Verdict = Verdict.Passed(Vector.empty)
  private var signalPlans = Vector.empty[SignalPlan]
  private val noSignals = "the suite sends signals on Linux, macOS and Windows only"
  private val signalLayout = Layout(Path.of("repo"), "a.jar", Path.of("jdk", "bin", "java"))

  /** The plan or the reason of each signal run of `runs` on `host` under `rule`. */
  private def plansOn(
      host: SuiteHost,
      rule: RequiredRuns,
      runs: Vector[Run]
  ): Vector[Either[NotRun | NativeNotRun, SignalPlan]] =
    runs.map(Asked.of(_)).collect { case signal: Asked.Signal => SignalPlan.of(host, rule, signal) }

  private def listedOn(host: SuiteHost, rule: RequiredRuns, asked: Asked.Listed): SuiteResult =
    ClientPlan.of(host, rule, asked) match
      case Left(notRun) => SuiteResult.NativeDidNotRun(notRun)
      case Right(plan) => SuiteResult.Ran(plan.asked, passedRun)

  /** Every run of `runs` that ran passed, and each signal run as `host` gives it under `rule`. */
  private def suiteOn(host: SuiteHost, rule: RequiredRuns, runs: Vector[Run]): Vector[SuiteResult] =
    runs.map(Asked.of(_)).map {
      case signal: Asked.Signal =>
        SignalPlan.of(host, rule, signal) match
          case Left(notRun: NotRun) => SuiteResult.SignalNotRun(notRun)
          case Left(notRun: NativeNotRun) => SuiteResult.NativeDidNotRun(notRun)
          case Right(plan) => SuiteResult.Ran(plan.asked, passedRun)
      case pair: Asked.OfPair => listedOn(host, rule, pair)
      case silent: Asked.Silent => listedOn(host, rule, silent)
    }

  /** The names of the runs with a side that is the Scala Native program. */
  private val nativeNames: Vector[String] =
    Run.all.map(Asked.of(_)).filter(NativeRun.of(_).nonEmpty).map(_.run.name)

  /** The signal runs whose server is another program than the one of Scala Native. */
  private val otherSignals: Vector[Run] =
    Run.signals.filterNot(run => nativeNames.contains(run.name))

  /** The lines of the report that name a run of the Scala Native program. */
  private def nativeLines: Vector[String] =
    suiteResults
      .flatMap(Judge.reportOf(_))
      .filter(line => nativeNames.exists(name => line.contains(s" $name: ")))

  When("the suite lists its signal runs") { () =>
    signalRuns = Run.signals
  }

  Then(
    "it has SIGINT and SIGTERM for the hub program of this port on the JVM and on Scala Native and for each of the two ASP.NET Core hubs, eight runs in all"
  ) { () =>
    assert(
      signalRuns.map(_.name) == Vector(
        "signal-int-ours",
        "signal-term-ours",
        "signal-int-native-hub",
        "signal-term-native-hub",
        "signal-int-aspnet10",
        "signal-term-aspnet10",
        "signal-int-aspnet11",
        "signal-term-aspnet11"
      )
    )
    assert(signalRuns.forall(run => Run.named(run.name).contains(run)))
  }

  Then(
    "a run against our program asks for a reconnect after a close, and a run against ASP.NET Core for a reconnect after a lost connection"
  ) { () =>
    signalRuns.foreach {
      case run @ Run.Signal(SignalServer.Ours(_), _) =>
        assert(run.expected == Vector(SignalCheck.Connected, SignalCheck.ReconnectAfterClose))
      case run @ Run.Signal(SignalServer.AspNet(_), _) =>
        assert(run.expected == Vector(SignalCheck.Connected, SignalCheck.ReconnectAfterLoss))
      case other => sys.error(s"${other.name} is no signal run")
    }
  }

  When(
    "the client of the SIGTERM run against our program reports a reconnect after a lost connection"
  ) { () =>
    val asked = Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Terminate)
    val lines = Vector(
      "package 11.0.0",
      "pass signal-connected",
      "pass signal-reconnect-after-loss"
    ).map(ReportLine.parse)
    val verdict = Judge.verdict(asked, Vector.empty, lines)
    signalVerdict = Some(verdict)
    signalReport = Judge.report(asked, verdict)
  }

  Then(
    "the signal run fails, and its report names the check that the client did not pass and the one that it reported"
  ) { () =>
    assert(
      signalVerdict.map(_.failures) == Some(
        Vector(
          Failure.NoResult(SignalCheck.ReconnectAfterClose),
          Failure.NotExpected(SignalCheck.ReconnectAfterLoss)
        )
      ),
      signalVerdict.toString
    )
    assert(
      signalReport == Vector(
        "FAIL signal-term-ours: signal-reconnect-after-close: the client did not report this",
        "FAIL signal-term-ours: signal-reconnect-after-loss: the server of this run gives another result"
      ),
      signalReport.toString
    )
  }

  When("the suite runs on FreeBSD with every pair and every silent run passed") { () =>
    suiteResults = suiteOn(SuiteHost.named("FreeBSD"), RequiredRuns.WhereSupported, Run.all)
  }

  Then(
    "it lists each of the eight signal runs as not run with the reason, and its summary counts no signal run as passed"
  ) { () =>
    val lines = suiteResults.flatMap(Judge.reportOf(_))
    assert(
      lines.filter(_.endsWith(noSignals)) ==
        otherSignals.map(run => s"not run ${run.name}: $noSignals"),
      lines.toString
    )
    assert(lines.count(_.startsWith("not run signal-")) == Run.signals.length, lines.toString)
    assert(!lines.exists(line => line.startsWith("pass signal-")), lines.toString)
    assert(
      Judge.summaryOf(suiteResults) ==
        "16 of 16 pairs passed, 3 of 3 silent runs passed, 6 signal runs not run, " +
        "17 native runs not run"
    )
  }

  Then(
    "the task ends with the exit code 0, and with a nonzero exit code when only signal runs were asked for"
  ) { () =>
    val free = RequiredRuns.WhereSupported
    assert(Judge.exitOf(suiteResults) == 0)
    val only = suiteOn(SuiteHost.named("FreeBSD"), free, Run.signals.take(1))
    assert(Judge.exitOf(only) != 0)
    // On Linux the same request runs, so the rule is about the system and not about the run.
    assert(Judge.exitOf(suiteOn(SuiteHost.named("Linux"), free, Run.signals.take(1))) == 0)
  }

  When("the suite runs with --require-runs linux on a runner that reads macOS") { () =>
    val (required, rule) = Runner.parse(Vector(Runner.RequireRuns, "linux")) match
      case Right(Runner.Request.Runs(asked, signalRuns)) =>
        assert(signalRuns == RequiredRuns.Required(SuiteSystem.Linux))
        (asked.map(_.run), signalRuns)
      case other => sys.error(s"Unexpected request: $other")
    suiteResults = suiteOn(SuiteHost.named("Mac OS X"), rule, required)
  }

  Then(
    "the task ends with a nonzero exit code, and its report names each signal run as a failure with both systems"
  ) { () =>
    assert(Judge.exitOf(suiteResults) != 0)
    val lines = suiteResults.flatMap(Judge.reportOf(_))
    assert(
      Run.signals.forall(run => lines.exists(_.startsWith(s"FAIL ${run.name}: "))),
      lines.toString
    )
    // The runs of the Scala Native program fail too, and a scenario of R614 judges them.
    assert(
      lines.filter(line => line.startsWith("FAIL ") && !nativeLines.contains(line)) ==
        otherSignals.map(run =>
          s"FAIL ${run.name}: the signal run did not run: " +
            "the task read Linux, and the runner read macOS"
        ),
      lines.toString
    )
  }

  // ---- j35.signal -------------------------------------------------------------------------------

  When("the suite plans its signal runs on macOS") { () =>
    val plans = plansOn(SuiteHost.named("Mac OS X"), RequiredRuns.WhereSupported, otherSignals)
    assert(plans.forall(_.isRight), plans.toString)
    signalPlans = plans.flatMap(_.toOption)
  }

  Then(
    "each of the six runs with a server that is not the Scala Native program sends its signal with kill to a server that Perl started with default signals"
  ) { () =>
    assert(signalPlans.map(_.asked.run) == otherSignals)
    signalPlans.foreach { plan =>
      // `RunnerTest` has the command of `kill` for this way.
      assert(plan.way == SignalWay.Kill(plan.asked.signal), plan.toString)
      val server = Launches.ofSignal(plan, signalLayout).server.command
      assert(server.take(4) == Vector("perl", "-e", Launches.DefaultSignals, "--"), server.toString)
    }
  }

  When(
    "the suite runs on Windows with --require-runs windows and every run that ran passed"
  ) { () =>
    val rule = RequiredRuns.Required(SuiteSystem.Windows)
    val windows = SuiteHost.named("Windows 11")
    suiteResults = suiteOn(windows, rule, Run.all)
    signalPlans = plansOn(windows, rule, Run.signals).flatMap(_.toOption)
  }

  Then(
    "the three interrupt runs send Ctrl+C through the console program that hosts their server"
  ) { () =>
    assert(
      signalPlans.map(_.asked.run.name) ==
        Vector("signal-int-ours", "signal-int-aspnet10", "signal-int-aspnet11")
    )
    signalPlans.foreach { plan =>
      // `RunnerTest` has the command of the sender for this way.
      assert(plan.way == SignalWay.Console(ConsoleEvent.CtrlC), plan.toString)
      val console = Launches.ofSignal(plan, signalLayout).server.command.take(3)
      assert(console.head == "dotnet" && console(1).endsWith("ConsoleEvents.dll"), console.toString)
      assert(console(2) == "host", console.toString)
    }
  }

  Then(
    "it lists the three terminate runs of the other servers as not run with the reason, counts three signal runs as passed, and the task ends with the exit code 0"
  ) { () =>
    val lines = suiteResults.flatMap(Judge.reportOf(_))
    assert(
      lines.filter(line => line.startsWith("not run signal-") && !nativeLines.contains(line)) ==
        Vector("signal-term-ours", "signal-term-aspnet10", "signal-term-aspnet11").map(name =>
          s"not run $name: the suite has no way to send the event of SIGTERM on Windows"
        ),
      lines.toString
    )
    assert(
      Judge.summaryOf(suiteResults) ==
        "16 of 16 pairs passed, 3 of 3 silent runs passed, 3 of 3 signal runs passed, " +
        "3 signal runs not run, 17 native runs not run"
    )
    assert(Judge.exitOf(suiteResults) == 0)
  }

  // ---- j36.report -------------------------------------------------------------------------------

  Then(
    "it lists the fourteen pairs, the silent run and the two signal runs of the Scala Native program as not run with the reason"
  ) { () =>
    val lines = nativeLines
    assert(
      lines == nativeNames.map(name =>
        s"not run $name: Kyo has no network backend for Scala Native on this system"
      ),
      lines.toString
    )
  }

  Then(
    "its summary counts sixteen pairs and three silent runs as passed, and the task ends with the exit code 0"
  ) { () =>
    val summary = Judge.summaryOf(suiteResults)
    assert(
      summary.startsWith("16 of 16 pairs passed, 3 of 3 silent runs passed, ") &&
        summary.endsWith(", 17 native runs not run"),
      summary
    )
    assert(Judge.exitOf(suiteResults) == 0)
  }

  When("the suite runs on macOS with --require-runs macos and every run that ran passed") { () =>
    suiteResults = suiteOn(
      SuiteHost.named("Mac OS X"),
      RequiredRuns.Required(SuiteSystem.MacOs),
      Run.all
    )
  }

  Then(
    "it lists the fourteen pairs, the silent run and the two signal runs of the Scala Native program as not run with the Kyo issue that blocks them"
  ) { () =>
    val lines = nativeLines
    assert(
      lines == nativeNames.map(name =>
        s"not run $name: Kyo opens no connection from Scala Native on macOS yet (getkyo/kyo#2283)"
      ),
      lines.toString
    )
  }

  When("the suite runs with --require-runs linux on a runner that reads Windows") { () =>
    suiteResults = suiteOn(
      SuiteHost.named("Windows 11"),
      RequiredRuns.Required(SuiteSystem.Linux),
      Run.all
    )
  }

  Then(
    "its report names each run of the Scala Native program as a failure with both systems, and the task ends with a nonzero exit code"
  ) { () =>
    val lines = nativeLines
    assert(
      lines == nativeNames.map(name =>
        s"FAIL $name: the native run did not run: the task read Linux, and the runner read Windows"
      ),
      lines.toString
    )
    assert(Judge.exitOf(suiteResults) != 0)
  }
end SignalRCompatibilitySteps
