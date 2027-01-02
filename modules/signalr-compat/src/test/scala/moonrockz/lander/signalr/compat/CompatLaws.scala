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

  "R146 the matrix has these nineteen pairs, and each has a name of its own" in {
    assert(Pair.all.length == 19)
    assert(Pair.all.map(_.name).distinct.length == 19)
    assert(
      Pair.all.map(_.name) == Vector(
        "ours-jvm",
        "ours-native",
        "ours-node",
        "ours-bun",
        "ours-chromium",
        "dotnet10-client",
        "dotnet11-client",
        "official10-node",
        "official10-bun",
        "official11-node",
        "official11-bun",
        "aspnet10-jvm",
        "aspnet10-native",
        "aspnet10-node",
        "aspnet10-bun",
        "aspnet11-jvm",
        "aspnet11-native",
        "aspnet11-node",
        "aspnet11-bun"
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

  "R145 a regular cancel is skipped with a .NET 10 side and with the official JavaScript client, a stop of the server needs our server, and the hub with the short timeout a client outside a page" -
    forAll(genPair, genScenario) { (pair, scenario) =>
      val support = Support.of(pair, scenario)
      scenario.needs match
        case Needs.RegularCancel =>
          val tenth = pair.partnerVersion.contains(DotNet.V10)
          assert((support == Support.Runs) == (!tenth && !pair.officialJsClient))
        case Needs.OurServer => assert((support == Support.Runs) == pair.ourServer)
        case Needs.ShortHub => assert((support == Support.Runs) == (pair != Pair.OursInChromium))
        case Needs.Baseline => assert(support == Support.Runs)
    }

  "R145 the page of Chromium runs seventeen scenarios, and does not run the two of the hub with the short timeout, with the reason" in {
    assert(Support.expected(Pair.OursInChromium).length == 17)
    assert(
      Support.skipped(Pair.OursInChromium) == Vector(
        Scenario.KeepAliveTimeout -> SkipReason.OtherOrigin,
        Scenario.CloseReconnect -> SkipReason.OtherOrigin
      )
    )
    assert(
      SkipReason.OtherOrigin.text ==
        "the hub with the short client timeout has another origin than the page"
    )
    assert(Pair.all.filterNot(_ == Pair.OursInChromium).forall(_.reachesShortHub))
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

  "R158 the silent leg has three checks and four runs, and no check or run shares a name with another" in {
    assert(
      SilentCheck.values.toVector.map(_.id.text) ==
        Vector("silent-mute-start", "silent-quiet-timeout", "silent-quiet-cancel")
    )
    val ids = (Scenario.values.toVector ++ SilentCheck.values.toVector).map(_.id.text)
    assert(ids.distinct.length == ids.length)
    assert(
      Run.silent.map(_.name) == Vector("silent-jvm", "silent-native", "silent-node", "silent-bun")
    )
    assert(Run.all.length == 29 && Run.all.map(_.name).distinct.length == 29)
    assert(Run.pairs.map(_.name) == Pair.all.map(_.name))
    assert(Run.all.forall(run => Run.named(run.name) == Some(run)))
    assert(Run.named("silent-chromium").isEmpty)
  }

  "R159 Runs of the signal leg: two signals for each of three servers, and no check or run shares a name with another" in {
    assert(
      SignalCheck.values.toVector.map(_.id.text) ==
        Vector("signal-connected", "signal-reconnect-after-close", "signal-reconnect-after-loss")
    )
    val checks: Vector[RunCheck] =
      Scenario.values.toVector ++ SilentCheck.values.toVector ++ SignalCheck.values.toVector
    assert(checks.map(_.id.text).distinct.length == checks.length)
    assert(checks.forall(check => RunCheck.named(check.id.text) == Some(check)))
    assert(
      Run.signals.map(_.name) == Vector(
        "signal-int-ours",
        "signal-term-ours",
        "signal-int-aspnet10",
        "signal-term-aspnet10",
        "signal-int-aspnet11",
        "signal-term-aspnet11"
      )
    )
    assert(Run.all == Run.pairs ++ Run.silent ++ Run.signals)
  }

  "R159 a signal run asks for the connection and for the reconnect of its server, and no other run asks for a signal check" in {
    val servers = SignalServer.Ours +: DotNet.values.toVector.map(SignalServer.AspNet(_))
    for
      server <- servers
      signal <- StopSignal.values.toVector
    do
      val run = Run.Signal(server, signal)
      val reconnect = server match
        case SignalServer.Ours => SignalCheck.ReconnectAfterClose
        case SignalServer.AspNet(_) => SignalCheck.ReconnectAfterLoss
      assert(run.expected == Vector(SignalCheck.Connected, reconnect))
      assert(run.skipped.isEmpty && Run.signals.contains(run))
      // A scenario of the list limits no signal run.
      assert(Asked.of(run, Some(Vector(Scenario.Invoke))) == Asked.Signal(server, signal))
      assert(Asked.of(run).run == run && Asked.of(run).checks == run.expected)
    val ofSignal: Set[RunCheck] = SignalCheck.values.toSet
    assert((Run.pairs ++ Run.silent).forall(_.expected.forall(check => !ofSignal.contains(check))))
  }

  "R169 each system, rule and signal run has one plan or one reason, and both name the run that was asked for" in {
    val hosts = SuiteHost.Other +: SuiteSystem.values.toVector.map(SuiteHost.Known(_))
    val rules =
      RequiredRuns.WhereSupported +: SuiteSystem.values.toVector.map(RequiredRuns.Required(_))
    val runs = Run.signals.map(Asked.of(_)).collect { case signal: Asked.Signal => signal }
    assert(runs.length == 6)
    for
      host <- hosts
      rule <- rules
      asked <- runs
    do
      val clue = s"$host $rule ${asked.run.name}"
      val mismatch = rule match
        case RequiredRuns.WhereSupported => false
        case RequiredRuns.Required(system) => host != SuiteHost.Known(system)
      SignalPlan.of(host, rule, asked) match
        case Right(plan) =>
          assert(!mismatch && plan.asked == asked, clue)
          // The way belongs to the system, and to the signal of this run.
          (host, plan.way) match
            case (
                  SuiteHost.Known(SuiteSystem.Linux | SuiteSystem.MacOs),
                  SignalWay.Kill(signal)
                ) =>
              assert(signal == asked.signal, clue)
            case (SuiteHost.Known(SuiteSystem.Windows), SignalWay.Console(event)) =>
              assert(event == ConsoleEvent.CtrlC && asked.signal == StopSignal.Interrupt, clue)
            case other => fail(s"$clue has the way $other")
        case Left(notRun) =>
          assert(notRun.asked == asked, clue)
          notRun match
            case NotRun.OtherSystem(_, expected, found) =>
              assert(mismatch && rule == RequiredRuns.Required(expected) && found == host, clue)
            case NotRun.UnknownSystem(_) =>
              assert(!mismatch && host == SuiteHost.Other, clue)
            case NotRun.NoTerminateOnWindows(_) =>
              assert(!mismatch && host == SuiteHost.Known(SuiteSystem.Windows), clue)
              assert(asked.signal == StopSignal.Terminate, clue)
      end match
    end for
    // The words of the argument read back, and no other word names a system.
    SuiteSystem.values.foreach(system => assert(SuiteSystem.named(system.word) == Some(system)))
    assert(Vector("Linux", "darwin", "win", "").forall(SuiteSystem.named(_).isEmpty))
  }

  "R614 only the runs of the Scala Native client depend on the system, and each has one plan or one reason" in {
    val hosts = SuiteHost.Other +: SuiteSystem.values.toVector.map(SuiteHost.Known(_))
    val rules =
      RequiredRuns.WhereSupported +: SuiteSystem.values.toVector.map(RequiredRuns.Required(_))
    val listed: Vector[Asked.Listed] = (Run.pairs ++ Run.silent).map(Asked.of(_)).collect {
      case pair: Asked.OfPair => pair
      case silent: Asked.Silent => silent
    }
    val native = listed.filter(NativeRun.of(_).nonEmpty)
    assert(listed.length == 23)
    assert(
      native.map(_.run.name) ==
        Vector("ours-native", "aspnet10-native", "aspnet11-native", "silent-native")
    )
    for
      host <- hosts
      rule <- rules
      asked <- listed
    do
      val clue = s"$host $rule ${asked.run.name}"
      val mismatch = rule match
        case RequiredRuns.WhereSupported => false
        case RequiredRuns.Required(system) => host != SuiteHost.Known(system)
      val runs = host == SuiteHost.Known(SuiteSystem.Linux)
      val onMacOs = host == SuiteHost.Known(SuiteSystem.MacOs)
      ClientPlan.of(host, rule, asked) match
        case Right(plan) =>
          assert(plan.asked == asked, clue)
          assert(!native.contains(asked) || (runs && !mismatch), clue)
        case Left(notRun) =>
          assert(native.contains(asked) && notRun.asked == asked, clue)
          notRun match
            case NativeNotRun.OtherSystem(_, expected, found) =>
              assert(mismatch && rule == RequiredRuns.Required(expected) && found == host, clue)
            case NativeNotRun.NoBackend(_) => assert(!mismatch && !runs && !onMacOs, clue)
            case NativeNotRun.BlockedByKyo(_) => assert(!mismatch && onMacOs, clue)
    end for
  }

  "R158 a silent run asks for the three checks and skips nothing, and a pair asks for no silent check" in {
    assert(Run.silent.forall(_.expected == SilentCheck.values.toVector))
    assert(Run.silent.forall(_.skipped.isEmpty))
    val silent: Set[RunCheck] = SilentCheck.values.toSet
    assert(Run.pairs.forall(run => run.expected.forall(check => !silent.contains(check))))
  }

  "R158 a result line of a silent check reads back as the same line" in {
    SilentCheck.values.foreach { check =>
      val passed = ReportLine.Passed(check)
      val failed = ReportLine.Failed(check, "the start ended after 9 seconds")
      assert(ReportLine.parse(ReportLine.render(passed)) == passed)
      assert(ReportLine.parse(ReportLine.render(failed)) == failed)
    }
    assert(RunCheck.named("silent-quiet-cancel") == Some(SilentCheck.QuietCancel))
    assert(RunCheck.named("invoke") == Some(Scenario.Invoke))
    assert(RunCheck.named("silent").isEmpty)
  }

  "R158 a silent check ended at its timeout when it took two seconds at least and six at most" in {
    import kyo.*
    assert(!Driver.endedAtTimeout(1999.millis) && Driver.endedAtTimeout(2000.millis))
    assert(Driver.endedAtTimeout(6000.millis) && !Driver.endedAtTimeout(6001.millis))
    assert(!Driver.endedAtTimeout(Duration.Zero))
  }
end CompatLaws
