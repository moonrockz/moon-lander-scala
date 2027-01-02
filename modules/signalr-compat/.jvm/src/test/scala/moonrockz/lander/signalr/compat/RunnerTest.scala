package moonrockz.lander.signalr.compat

import java.nio.file.{Files, Path}
import kyo.*
import kyo.test.*

/** The runner without a peer: the processes it starts and ends, the command of each side, and its
  * arguments (`R146`, `R147`, `R149`). The cases run one after another, because each one starts a
  * JVM.
  */
class RunnerTest extends Test[Async]:
  override def config: RunConfig = super.config.sequential

  private val java: String = Path.of(sys.props("java.home"), "bin", "java").toString

  /** A program that says `up` and then waits for ten minutes. */
  private val waiting: String =
    """public class Waiting {
      |  public static void main(String[] args) throws Exception {
      |    System.out.println("up");
      |    System.out.flush();
      |    Thread.sleep(600000);
      |  }
      |}
      |""".stripMargin

  /** A program that starts `Waiting` as a process of its own, says its process ID, and waits. */
  private val parent: String =
    """public class Parent {
      |  public static void main(String[] args) throws Exception {
      |    Process child = new ProcessBuilder(args[0], args[1]).inheritIO().start();
      |    System.out.println("child " + child.pid());
      |    System.out.flush();
      |    Thread.sleep(600000);
      |  }
      |}
      |""".stripMargin

  private val noEnv: Map[String, String] = Map.empty

  /** A program that plays one side of a pair. As `hub <code>` it says a log line and that it
    * listens, waits for the end of its input, and ends with `code`. As `broken-hub` it ends before
    * it listens. As `client` it says each further argument as a line. As `client-exit <code>` it
    * does the same and ends with `code`. As `hang` it says nothing.
    *
    * The sides of a signal run "send" a signal with a file, so the cases run on each system. As
    * `signal-hub <stop file> <code> [line]` it says `line`, listens, and ends with `code` when the
    * file is there. As `holder <stop file> <code> <line>…` it says its package and that it is
    * connected, waits for the file, says each line, and ends with `code`. As `send <stop file>` it
    * makes the file.
    */
  private val fixture: String =
    """public class Fixture {
      |  public static void main(String[] args) throws Exception {
      |    switch (args[0]) {
      |      case "hub":
      |        System.out.println("starting");
      |        System.out.println("ready 5000 5001");
      |        System.out.flush();
      |        while (System.in.read() >= 0) { }
      |        System.exit(Integer.parseInt(args[1]));
      |        break;
      |      case "broken-hub":
      |        System.out.println("no port for me");
      |        System.out.flush();
      |        System.exit(3);
      |        break;
      |      case "client":
      |        for (int i = 1; i < args.length; i++) System.out.println(args[i]);
      |        System.out.flush();
      |        break;
      |      case "client-exit":
      |        for (int i = 2; i < args.length; i++) System.out.println(args[i]);
      |        System.out.flush();
      |        System.exit(Integer.parseInt(args[1]));
      |        break;
      |      case "client-fault":
      |        System.out.println(args[2]);
      |        System.out.flush();
      |        System.err.println(args[3]);
      |        System.err.flush();
      |        System.exit(Integer.parseInt(args[1]));
      |        break;
      |      case "signal-hub": {
      |        if (args.length > 3) System.out.println(args[3]);
      |        System.out.println("ready 5000 5001");
      |        System.out.flush();
      |        java.io.File stop = new java.io.File(args[1]);
      |        while (!stop.exists()) Thread.sleep(20);
      |        System.exit(Integer.parseInt(args[2]));
      |        break;
      |      }
      |      case "holder": {
      |        System.out.println("package 11.0.0");
      |        System.out.println("pass signal-connected");
      |        System.out.flush();
      |        java.io.File stop = new java.io.File(args[1]);
      |        while (!stop.exists()) Thread.sleep(20);
      |        for (int i = 3; i < args.length; i++) System.out.println(args[i]);
      |        System.out.flush();
      |        System.exit(Integer.parseInt(args[2]));
      |        break;
      |      }
      |      case "send":
      |        new java.io.File(args[1]).createNewFile();
      |        break;
      |      default:
      |        Thread.sleep(600000);
      |    }
      |  }
      |}
      |""".stripMargin

  /** The launch of `Fixture` with `arguments`. */
  private def playing(arguments: String*): Launch =
    val directory = Files.createTempDirectory("signalr-compat-fixture")
    val file = Files.writeString(directory.resolve("Fixture.java"), fixture)
    directory.toFile.deleteOnExit()
    file.toFile.deleteOnExit()
    Launch(Program(java), file.toString +: arguments.toVector, directory, noEnv)

  private val ourPair: Pair = Pair.Ours(OurServer.Jvm, OurClient.Jvm)
  private val quick: RunLimits = RunLimits(60.seconds, 60.seconds, 30.seconds)

  /** The failures of a run of `ourPair` that asks for `asked` with these two processes. */
  private def failuresOf(
      server: Launch,
      client: Launch,
      asked: Vector[Scenario] = Vector(Scenario.Invoke),
      limits: RunLimits = quick
  ): Vector[Failure] < Async =
    Runner
      .run(new Asked.OfPair(ourPair, asked), PairLaunch(server, _ => client), limits)
      .map(_.failures)

  "R149 a pair whose server listens and whose client passes its scenario passes, and a client with no result fails it" in {
    for
      passed <- failuresOf(playing("hub", "0"), playing("client", "pass invoke"))
      silent <- failuresOf(playing("hub", "0"), playing("client", "hello"))
    yield
      assert(passed.isEmpty)
      assert(silent == Vector(Failure.NoResult(Scenario.Invoke)))
  }

  "R149 a client that does not end within its time limit fails the pair, and so does a server that does not listen in time" in {
    for
      lateClient <- failuresOf(
        playing("hub", "0"),
        playing("hang"),
        limits = quick.copy(clientRun = 2.seconds)
      )
      lateServer <- failuresOf(
        playing("hang"),
        playing("client", "pass invoke"),
        limits = quick.copy(serverStart = 2.seconds)
      )
    yield
      assert(
        lateClient == Vector(Failure.TimedOut(Step.ClientRun), Failure.NoResult(Scenario.Invoke))
      )
      assert(lateServer == Vector(Failure.TimedOut(Step.ServerStart)))
  }

  "R149 a server that ends before it listens fails the pair with the end of its output" in
    failuresOf(playing("broken-hub"), playing("client", "pass invoke")).map {
      case Vector(Failure.ServerNotReady(detail)) => assert(detail.contains("no port for me"))
      case other => fail(s"The run gave $other")
    }

  "R149 a server that ends with another exit code than 0 after the scenario that stops it fails the pair" in {
    val stop = Vector(Scenario.ServerStop)
    for
      clean <- failuresOf(playing("hub", "0"), playing("client", "pass server-stop"), stop)
      broken <- failuresOf(playing("hub", "7"), playing("client", "pass server-stop"), stop)
    yield
      assert(clean.isEmpty)
      assert(broken == Judge.serverExit(7).toVector && broken.nonEmpty)
  }

  "R149 a client that ends with another exit code than 0 fails the pair, also when each of its lines is a pass" in {
    for
      crashed <- failuresOf(
        playing("hub", "0"),
        playing("client-fault", "3", "pass invoke", "The page threw TypeError.")
      )
      // A client that says which scenario failed ends with another code by design.
      said <- failuresOf(
        playing("hub", "0"),
        playing("client-exit", "1", "fail invoke: no answer")
      )
    yield
      // The failure holds what the client wrote last, which is where a client says its reason.
      val shown = crashed match
        case Vector(Failure.ClientExit(code, said)) => Some((code.value, said.text))
        case _ => None
      assert(
        // The reason of a client that ends with a fault is on its standard error.
        shown.exists((code, said) => code == 3 && said.contains("The page threw TypeError.")),
        crashed.toString
      )
      assert(said == Vector(Failure.ScenarioFailed(Scenario.Invoke, "no answer")))
  }

  "R149 a program that the system cannot start fails its pair and names the side and the program" in {
    val missing =
      Launch(Program("no-such-program-of-the-suite"), Vector.empty, Path.of("."), noEnv)
    def named(failures: Vector[Failure]): Vector[(Side, Program)] =
      failures.collect { case Failure.NotStarted(side, program, _) => side -> program }
    for
      server <- failuresOf(missing, playing("client", "pass invoke"))
      client <- failuresOf(playing("hub", "0"), missing)
    yield
      assert(server.length == 1 && client.length == 1)
      assert(named(server) == Vector(Side.Server -> missing.program))
      assert(named(client) == Vector(Side.Client -> missing.program))
  }

  private def sources: (Path, Path, Path) =
    val directory = Files.createTempDirectory("signalr-compat-child")
    val waitingFile = Files.writeString(directory.resolve("Waiting.java"), waiting)
    val parentFile = Files.writeString(directory.resolve("Parent.java"), parent)
    directory.toFile.deleteOnExit()
    waitingFile.toFile.deleteOnExit()
    parentFile.toFile.deleteOnExit()
    (directory, waitingFile, parentFile)

  private def alive(pid: Long): Boolean =
    val handle = ProcessHandle.of(pid)
    handle.isPresent && handle.get.isAlive

  /** Read lines until one starts with `prefix`, within a minute for each line. */
  private def lineWith(child: Child, prefix: String): Maybe[String] < Sync =
    child.next(60.seconds).map {
      case Present(Output.Line(text)) if text.startsWith(prefix) => Present(text)
      case Present(Output.Line(_)) => lineWith(child, prefix)
      case _ => Absent
    }

  "R149 a process that never answers is ended with its scope, and so is the process that it started" in {
    val (directory, waitingFile, parentFile) = sources
    Scope
      .run {
        for
          started <- Child.start(
            Launch(
              Program(java),
              Vector(parentFile.toString, java, waitingFile.toString),
              directory,
              noEnv
            )
          )
          child = started.getOrElse(sys.error("The parent did not start."))
          below <- lineWith(child, "child ")
          up <- lineWith(child, "up")
          quiet <- child.next(200.millis)
        yield
          val belowPid =
            below.map(_.drop(6).toLong).getOrElse(sys.error("The parent named no child."))
          (
            child.pid.number,
            belowPid,
            up.isDefined,
            quiet,
            alive(child.pid.number) && alive(belowPid)
          )
      }
      .map { case (pid, belowPid, up, quiet, during) =>
        assert(up)
        assert(quiet.isEmpty)
        assert(during)
        assert(!alive(pid))
        assert(!alive(belowPid))
      }
  }

  "R149 a process that ends gives the end of its output and its exit code" in {
    val (directory, _, _) = sources
    Scope.run {
      for
        started <- Child.start(Launch(Program(java), Vector("-version"), directory, noEnv))
        child = started.getOrElse(sys.error("java did not start."))
        code <- child.exitCode(60.seconds)
        last <- child.next(10.seconds)
        tail <- child.tail
      yield
        assert(code == Present(0))
        assert(last == Present(Output.End))
        assert(tail != "it wrote nothing")
    }
  }

  private val layout: Layout = Layout(Path.of("repo"), "a.jar", Path.of("jdk", "bin", "java"))
  private def port(text: String): Port = Port.parse(text).getOrElse(sys.error(text))
  private val ready: ReportLine.Ready = ReportLine.Ready(port("5000"), port("5001"))
  private val key: RunKey = RunKey.parse("run-1").getOrElse(sys.error("key"))

  "R147 our programs get their class path in the environment, and a .NET program its roll forward rule" in {
    val ours = Launches.server(Pair.Ours(OurServer.Jvm, OurClient.Jvm), layout)
    assert(
      ours.command == Vector(layout.java.toString, "moonrockz.lander.signalr.compat.HubProgram")
    )
    assert(ours.environment == Map("CLASSPATH" -> "a.jar"))
    val hub = Launches.server(Pair.OurClientWith(OurClient.Jvm, DotNet.V10), layout)
    val assembly =
      Path.of("repo", "signalr-peers", "dotnet", "Hub", "bin", "Release", "net10.0", "Hub.dll")
    assert(hub.command == Vector("dotnet", assembly.toString))
    assert(hub.environment.get("DOTNET_ROLL_FORWARD") == Some("LatestPatch"))
    assert(hub.directory == Path.of("repo", "signalr-peers", "dotnet"))
  }

  "R146 each client gets the two hub URLs, the peer, the run key and the scenarios, in that order" in {
    val scenarios = Vector(Scenario.Invoke)
    assert(
      Launches
        .clientArguments(Pair.Ours(OurServer.Jvm, OurClient.Jvm), ready, key, scenarios) == Vector(
        "http://127.0.0.1:5000/scenarios",
        "http://127.0.0.1:5001/scenarios",
        "moon-lander",
        "run-1",
        "invoke"
      )
    )
    assert(
      Launches
        .clientArguments(Pair.OurClientWith(OurClient.Jvm, DotNet.V11), ready, key, scenarios)
        .take(3) ==
        Vector("http://127.0.0.1:5000/scenarios", "http://127.0.0.1:5001/short", "net11")
    )
  }

  "R147 the client of a pair is our program, the .NET client of its version, or the official client in its runtime" in {
    val arguments = Vector("a", "b")
    val dotnet =
      Launches.client(
        Pair.OurServerWith(OurServer.Jvm, Partner.DotNetClient(DotNet.V11)),
        layout,
        arguments,
        60.seconds
      )
    val assembly = Path.of(
      "repo",
      "signalr-peers",
      "dotnet",
      "Client",
      "bin",
      "Release",
      "net11.0",
      "Client.dll"
    )
    assert(dotnet.command == Vector("dotnet", assembly.toString, "a", "b"))
    val official = Launches.client(
      Pair.OurServerWith(OurServer.Jvm, Partner.OfficialJs(DotNet.V10, JsHost.Bun)),
      layout,
      arguments,
      60.seconds
    )
    assert(official.command == Vector("bun", "client.mjs", "signalr-10", "a", "b"))
    assert(official.directory == Path.of("repo", "signalr-peers", "js"))
    val ours =
      Launches.client(Pair.OurClientWith(OurClient.Jvm, DotNet.V10), layout, arguments, 60.seconds)
    assert(
      ours.command.drop(1) == Vector("moonrockz.lander.signalr.compat.ClientProgram", "a", "b")
    )
    // The client of Scala.js is one linked script, the same file for Node.js and for Bun.
    val linked = Path.of("repo", "signalr-peers", "scala-js", "linked", "main.js").toString
    val inNode =
      Launches.client(
        Pair.Ours(OurServer.Jvm, OurClient.Js(JsHost.Node)),
        layout,
        arguments,
        60.seconds
      )
    val inBun =
      Launches.client(
        Pair.OurClientWith(OurClient.Js(JsHost.Bun), DotNet.V11),
        layout,
        arguments,
        60.seconds
      )
    assert(inNode.command == Vector("node", linked, "a", "b"))
    assert(inBun.command == Vector("bun", linked, "a", "b"))
    // The page of Chromium gets the limit of its run less a margin, and the hub program serves
    // the same linked script beside the hub.
    val inPage = Launches.client(Pair.OursInChromium(OurServer.Jvm), layout, arguments, 60.seconds)
    assert(inPage.command == Vector("node", "chromium.mjs", "55000", "a", "b"))
    assert(inPage.directory == Path.of("repo", "signalr-peers", "js"))
    assert(
      Launches
        .client(Pair.OursInChromium(OurServer.Jvm), layout, arguments, 1.seconds)
        .command
        .drop(2)
        .head ==
        "5000"
    )
    assert(
      Launches.server(Pair.OursInChromium(OurServer.Jvm), layout).command.takeRight(2) == Vector(
        "--page",
        linked
      )
    )
    assert(
      !Launches.server(Pair.Ours(OurServer.Jvm, OurClient.Jvm), layout).command.contains("--page")
    )
  }

  "R149 the limit of a client grows with the scenarios that it is asked for" in {
    val one = Runner.limits(Vector(Scenario.Invoke))
    val two = Runner.limits(Vector(Scenario.Invoke, Scenario.Send))
    assert(one.clientRun == Runner.ClientStartLimit + Driver.ScenarioLimit)
    assert(two.clientRun == one.clientRun + Driver.ScenarioLimit)
    assert(one.serverStart == Runner.ServerStartLimit && one.serverStop == Runner.ServerStopLimit)
  }

  "R149 R158 the arguments name pairs, silent runs and scenarios, and no name means each pair and each silent run" in {
    val jvm = Run.OfPair(Pair.Ours(OurServer.Jvm, OurClient.Jvm))
    val silentNode = Run.Silent(OurClient.Js(JsHost.Node))
    assert(Runner.parse(Vector.empty) == Right(Runner.Request.Runs(Run.all.map(Asked.of(_)))))
    assert(
      Runner.parse(Vector("--pair", "ours-jvm", "--scenario", "invoke", "--pair", "ours-jvm")) ==
        Right(
          Runner.Request.Runs(
            Vector(Asked.OfPair(Pair.Ours(OurServer.Jvm, OurClient.Jvm), Vector(Scenario.Invoke)))
          )
        )
    )
    // A scenario is of the list of the pairs: it limits each pair, and no silent run takes one.
    assert(
      Runner.parse(Vector("--scenario", "invoke")) ==
        Right(
          Runner.Request.Runs(Pair.all.map(Asked.OfPair(_, Vector(Scenario.Invoke))))
        )
    )
    assert(
      Runner.parse(Vector("--pair", "silent-node", "--pair", "ours-jvm")) ==
        Right(Runner.Request.Runs(Vector(Asked.of(silentNode), Asked.of(jvm))))
    )
    assert(Runner.parse(Vector("--pair", "silent-node", "--scenario", "invoke")).isLeft)
    assert(Runner.parse(Vector("--pair", "silent-chromium")).isLeft)
    // A signal run is named as a pair is, and it takes no scenario of the list either.
    val term = Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Terminate)
    assert(
      Runner.parse(Vector("--pair", "signal-term-ours")) ==
        Right(Runner.Request.Runs(Vector(term), RequiredRuns.WhereSupported))
    )
    assert(Runner.parse(Vector("--pair", "signal-term-ours", "--scenario", "invoke")).isLeft)
    assert(Runner.parse(Vector("--pair", "signal-quit-ours")).isLeft)
    SuiteSystem.values.foreach { system =>
      val required = RequiredRuns.Required(system)
      assert(
        Runner.parse(Vector("--require-runs", system.word)) ==
          Right(Runner.Request.Runs(Run.all.map(Asked.of(_)), required))
      )
      assert(
        Runner.parse(Vector("--pair", "signal-term-ours", "--require-runs", system.word)) ==
          Right(Runner.Request.Runs(Vector(term), required))
      )
      // The task adds the system to the arguments of its caller, and the pins start no run.
      assert(
        Runner.parse(Vector("--require-runs", system.word, "--pins")) ==
          Right(Runner.Request.Pins)
      )
      assert(
        Runner.parse(Vector("--pins", "--require-runs", system.word)) ==
          Right(Runner.Request.Pins)
      )
    }
    // The argument takes a system that the suite knows, and nothing else.
    assert(
      Runner.parse(Vector("--require-runs")) ==
        Left("The argument --require-runs takes one of linux, macos, windows.")
    )
    assert(
      Runner.parse(Vector("--require-runs", "freebsd")) ==
        Left("The system 'freebsd' of --require-runs is not one of linux, macos, windows.")
    )
    assert(Runner.parse(Vector("--require-runs", "--pair", "ours-jvm")).isLeft)
    assert(Runner.parse(Vector("--pins", "--require-runs")).isLeft)
    assert(Runner.parse(Vector("--pins", "--require-runs", "freebsd")).isLeft)
    assert(Runner.parse(Vector("--pins")) == Right(Runner.Request.Pins))
    assert(Runner.parse(Vector("--pins", "--pair", "ours-jvm")).isLeft)
    assert(Runner.parse(Vector("--scenario", "invoke", "--pins")).isLeft)
    assert(
      Runner.parse(Vector("--pair", "ours-node")) ==
        Right(
          Runner.Request
            .Runs(Vector(Asked.of(Run.OfPair(Pair.Ours(OurServer.Jvm, OurClient.Js(JsHost.Node))))))
        )
    )
    assert(Runner.parse(Vector("--pair", "nothing")).isLeft)
    assert(Runner.parse(Vector("--scenario", "nothing")).isLeft)
    assert(Runner.parse(Vector("--pair")).isLeft)
    assert(Runner.parse(Vector("--fast")).isLeft)
  }

  "R150 the runner reads the SDK of global.json and of the mise pins, and a missing file names no version" in {
    val directory = Files.createTempDirectory("signalr-compat-pins")
    val there = Layout(directory, "a.jar", Path.of("java"))
    def write(path: Path, text: String): Unit =
      Files.createDirectories(path.getParent)
      val _ = Files.writeString(path, text)
    for
      nothing <- Runner.pins(there)
      _ <- Sync.defer(write(there.globalJson, """{"sdk": {"version": "11.0.102"}}"""))
      noPin <- Runner.pins(there)
      _ <- Sync.defer(write(there.miseConfig, "[tools]\ndotnet = [\"11.0.101\", \"10.0.405\"]\n"))
      drift <- Runner.pins(there)
      _ <- Sync.defer(write(there.globalJson, """{"sdk": {"version": "11.0.101"}}"""))
      noBrowser <- Runner.pins(there)
      peers = directory.resolve(Pins.PeersPackagePath)
      browserTests = directory.resolve(Pins.BrowserTestsPackagePath)
      _ <- Sync.defer(write(peers, """{"dependencies": {"playwright": "1.66.0"}}"""))
      _ <- Sync.defer(
        write(browserTests, """{"devDependencies": {"@playwright/test": "1.67.0"}}""")
      )
      otherBrowser <- Runner.pins(there)
      _ <- Sync.defer(
        write(browserTests, """{"devDependencies": {"@playwright/test": "1.66.0"}}""")
      )
      same <- Runner.pins(there)
    yield
      assert(noBrowser == Left(PinFault.NoPlaywrightPin(Pins.PeersPackagePath)))
      assert(
        otherBrowser.left
          .map(_.text)
          .left
          .exists(text => text.contains("1.66.0") && text.contains("1.67.0"))
      )
      assert(nothing == Left(PinFault.NoGlobalJsonSdk))
      assert(noPin == Left(PinFault.NoMisePin))
      assert(
        drift.left
          .map(_.text)
          .left
          .exists(text => text.contains("11.0.102") && text.contains("11.0.101"))
      )
      assert(same.map(_.text) == Right("11.0.101"))
    end for
  }

  "R149 a client program reads its arguments, and says what is wrong with them" in {
    val good = Vector(
      "http://127.0.0.1:5000/scenarios",
      "http://127.0.0.1:5001/short",
      "net10",
      "run-1",
      "invoke"
    )
    val scenarios = ClientArguments.parse(good).map {
      case ClientTask.Scenarios(_, asked) => asked
      case ClientTask.Silent(_, _, _) => Vector.empty
    }
    assert(scenarios == Right(Vector(Scenario.Invoke)))
    assert(ClientArguments.parse(good.updated(2, "net9")).isLeft)
    assert(ClientArguments.parse(good.updated(3, "Run 1")).isLeft)
    assert(ClientArguments.parse(good.updated(4, "nothing")).isLeft)
    assert(ClientArguments.parse(good.take(3)).isLeft)
  }

  "R158 a client program reads the arguments of a silent run, with the checks of the silent leg only" in {
    val silent = Vector(
      "silent",
      "http://127.0.0.1:6000/silent",
      "http://127.0.0.1:6001/silent",
      "silent-mute-start",
      "silent-quiet-cancel"
    )
    val checks = ClientArguments.parse(silent).map {
      case ClientTask.Silent(mute, quiet, asked) =>
        (mute.url.effectivePort, quiet.url.effectivePort, asked)
      case ClientTask.Scenarios(_, _) => (0, 0, Vector.empty)
    }
    assert(checks == Right((6000, 6001, Vector(SilentCheck.MuteStart, SilentCheck.QuietCancel))))
    // A scenario of the list is no silent check, and a URL must be one.
    assert(ClientArguments.parse(silent :+ "invoke").isLeft)
    assert(ClientArguments.parse(silent.updated(1, "nowhere")).isLeft)
    assert(ClientArguments.parse(Vector("silent")).isLeft)
  }

  "R158 a silent run starts the silent server and a client of this port with the silent arguments" in {
    val key = RunKey.parse("run-1").getOrElse(sys.error("run key"))
    val ready = ReportLine.parse("ready 6000 6001") match
      case line: ReportLine.Ready => line
      case other => sys.error(s"$other is no ready line")
    val checks = Vector(SilentCheck.MuteStart, SilentCheck.QuietTimeout)
    val linked = Path.of("repo", "signalr-peers", "scala-js", "linked", "main.js").toString
    val arguments = Vector(
      "silent",
      "http://127.0.0.1:6000/silent",
      "http://127.0.0.1:6001/silent",
      "silent-mute-start",
      "silent-quiet-timeout"
    )
    val inBun =
      Launches.of(
        planOf(new Asked.Silent(OurClient.Js(JsHost.Bun), checks)),
        layout,
        key,
        60.seconds
      )
    val onJvm =
      Launches.of(planOf(new Asked.Silent(OurClient.Jvm, checks)), layout, key, 60.seconds)
    assert(inBun.server.command.last == "moonrockz.lander.signalr.compat.SilentProgram")
    assert(inBun.client(ready).command == Vector("bun", linked) ++ arguments)
    assert(
      onJvm.client(ready).command.drop(1) ==
        "moonrockz.lander.signalr.compat.ClientProgram" +: arguments
    )
  }

  "R158 a silent run whose client gives no result for a check fails, and the report names the client and the check" in {
    val asked = new Asked.Silent(OurClient.Js(JsHost.Bun), SilentCheck.values.toVector)
    val client = playing("client", "pass silent-mute-start", "pass silent-quiet-timeout")
    Runner.run(asked, PairLaunch(playing("hub", "0"), _ => client), quick).map { verdict =>
      assert(verdict.failures == Vector(Failure.NoResult(SilentCheck.QuietCancel)))
      assert(
        Judge.report(asked, verdict) ==
          Vector("FAIL silent-bun: silent-quiet-cancel: the silent check did not run")
      )
    }
  }

  "R614 each run of the Scala Native program fails when that program is missing, and names it" in {
    val root = Files.createTempDirectory("signalr-compat-no-program")
    root.toFile.deleteOnExit()
    val empty = layout.copy(root = root)
    val missing = Program(empty.nativeProgram.toString)
    val asked = Run.all.map(Asked.of(_)).filter(NativeRun.of(_).nonEmpty)
    assert(asked.length == 17)

    /** `launch`, and a fixture program in the place of each other program than the missing one. */
    def only(launch: Launch, other: Launch): Launch =
      if launch.program == missing then launch else other
    Kyo
      .foreach(Chunk.from(asked)) {
        case run: Asked.Listed =>
          val launch = Launches.of(planOf(run), empty, key, 60.seconds)
          val server = only(launch.server, playing("hub", "0"))
          Runner.run(
            run,
            PairLaunch(server, ready => only(launch.client(ready), playing("client"))),
            quick
          )
        case run: Asked.Signal =>
          val server = Launches.signalServer(run.server, SignalWay.Kill(run.signal), empty)
          assert(server.arguments.takeRight(2) == Vector(missing.name, "signal-hub"))
          // Perl starts the program of this run, so the fixture starts it without Perl here.
          val direct = Launches.native(empty, NativeRole.SignalHub, Vector.empty)
          Runner.run(
            run,
            SignalLaunch(direct, _ => playing("client"), _ => playing("client")),
            signalQuick
          )
      }
      .map(_.zip(asked).foreach { (verdict, run) =>
        val named = verdict.failures.collect { case Failure.NotStarted(side, program, _) =>
          side -> program
        }
        val side = run match
          case listed: Asked.OfPair if listed.pair.ourServer.contains(OurServer.Native) =>
            Side.Server
          case _: Asked.Signal => Side.Server
          case _ => Side.Client
        assert(named == Vector(side -> missing), verdict.toString)
      })
  }

  "R614 a signal run whose Scala Native program is missing names it, where Perl starts it" in {
    val empty = layout.copy(root = Path.of("no-such-directory").toAbsolutePath)
    val run = new Asked.Signal(SignalServer.Ours(OurServer.Native), StopSignal.Terminate)
    val server = Launches
      .signalServer(run.server, SignalWay.Kill(run.signal), empty)
      .copy(directory = Path.of("").toAbsolutePath)
    if !posix then assert(server.program == Program("perl"))
    else
      Runner
        .run(run, SignalLaunch(server, _ => playing("client"), _ => playing("client")), signalQuick)
        .map { verdict =>
          val told = verdict.failures.collect { case Failure.ServerNotReady(detail) => detail }
          assert(told.exists(_.contains(empty.nativeProgram.toString)), verdict.toString)
        }
  }

  private val ourTerm = new Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Terminate)
  private val afterClose = "pass signal-reconnect-after-close"
  private val signalQuick: SignalLimits =
    SignalLimits(
      serverStart = 60.seconds,
      connect = 60.seconds,
      send = 30.seconds,
      afterSignal = 30.seconds,
      serverStop = 30.seconds
    )

  /** The verdict of a signal run with fixture programs, and whether the signal was sent. The sender
    * makes the file that `hub` and `client` get, and a side that gets `elsewhere` never sees it.
    */
  private def signalled(
      asked: Asked.Signal,
      limits: SignalLimits = signalQuick
  )(
      hub: (Path, Path) => Launch,
      client: (Path, Path) => Launch,
      send: Path => Launch = stop => playing("send", stop.toString)
  ): (Vector[Failure], Boolean) < Async =
    val directory = Files.createTempDirectory("signalr-compat-signal")
    directory.toFile.deleteOnExit()
    val stop = directory.resolve("stop")
    // The file is registered after its directory, so the exit deletes it first.
    stop.toFile.deleteOnExit()
    val elsewhere = directory.resolve("never")
    Runner
      .run(
        asked,
        SignalLaunch(hub(stop, elsewhere), _ => client(stop, elsewhere), _ => send(stop)),
        limits
      )
      .map(verdict => (verdict.failures, Files.exists(stop)))
  end signalled

  private def stoppingHub(code: Int, line: String*): (Path, Path) => Launch =
    (stop, _) => playing((Vector("signal-hub", stop.toString, code.toString) ++ line)*)
  private def holder(code: Int, lines: String*): (Path, Path) => Launch =
    (stop, _) => playing((Vector("holder", stop.toString, code.toString) ++ lines)*)

  "R159 a signal run passes when the client reconnects as its server makes it and the server ends with 0" in {
    val aspnet = new Asked.Signal(SignalServer.AspNet(DotNet.V10), StopSignal.Interrupt)
    for
      ours <- signalled(ourTerm)(stoppingHub(0), holder(0, afterClose))
      reference <- signalled(aspnet)(
        stoppingHub(0, "runtime 10.0.14"),
        holder(0, "pass signal-reconnect-after-loss")
      )
      // The hub of another runtime than the run names fails it, as in a pair.
      other <- signalled(aspnet)(
        stoppingHub(0, "runtime 11.0.0"),
        holder(0, "pass signal-reconnect-after-loss")
      )
    yield
      assert(ours == (Vector.empty, true))
      assert(reference == (Vector.empty, true))
      assert(other._1.map(_.text) == Vector("a .NET 10 program ran on the runtime 11.0.0"))
    end for
  }

  "R159 Server that ends with another code: the run fails and names the exit code" in
    signalled(ourTerm)(stoppingHub(143), holder(0, afterClose)).map { (failures, sent) =>
      assert(sent)
      assert(
        failures.map(_.text) ==
          Vector("the server ended with the exit code 143 after it was stopped")
      )
    }

  "R159 Server that ignores the signal: the run fails and says that the server still ran" in {
    val brief = signalQuick.copy(afterSignal = 3.seconds)
    for
      // The client holds its connection, because the server does nothing. This server ends when
      // its input ends, as a hub program does: the runner has to keep that input open, or the
      // server would end and hide that it ignored the signal.
      ignored <- signalled(ourTerm, brief)(
        (_, _) => playing("hub", "0"),
        (_, elsewhere) => playing("holder", elsewhere.toString, "0", afterClose)
      )
      // The server ended, and the client did not see it: the client did not do its part.
      unseen <- signalled(ourTerm, brief)(
        stoppingHub(0),
        (_, elsewhere) => playing("holder", elsewhere.toString, "0", afterClose)
      )
    yield
      assert(ignored == (Vector(Failure.SignalIgnored(StopSignal.Terminate)), true))
      assert(unseen == (Vector(Failure.TimedOut(Step.ClientRun)), true))
    end for
  }

  "R159 a server that drops its client and does not end fails the run, because its input stays open" in
    // The client ends as after a stop. This server ends only when its input ends, as a hub
    // program that reads it in the foreground: a runner that closed the input after the client
    // would see the exit code 0 of a server that the signal did not end.
    signalled(ourTerm, signalQuick.copy(serverStop = 3.seconds))(
      (_, _) => playing("hub", "0"),
      holder(0, afterClose)
    ).map { result =>
      assert(result == (Vector(Failure.TimedOut(Step.ServerStop)), true))
    }

  private val linuxHost: SuiteHost = SuiteHost.Known(SuiteSystem.Linux)
  private val windowsHost: SuiteHost = SuiteHost.Known(SuiteSystem.Windows)

  /** The plan of a run that the system of this test does not matter for. */
  private def planOf(asked: Asked.Listed): ClientPlan =
    ClientPlan.of(linuxHost, RequiredRuns.WhereSupported, asked) match
      case Right(plan) => plan
      case Left(notRun) => sys.error(notRun.text)

  "R614 a run of the Scala Native program starts the linked program where it runs, and no process elsewhere" in {
    val native =
      new Asked.OfPair(Pair.Ours(OurServer.Jvm, OurClient.Native), Vector(Scenario.Invoke))
    def never[A]: A => Verdict < Async = _ => fail("a process of this run started")
    def planned(plan: ClientPlan): Verdict < Async = Verdict.of(plan.asked.run, Vector.empty)
    val launch = Launches.of(planOf(native), layout, key, 60.seconds)
    val linked = Program(layout.nativeProgram.toString)
    assert(launch.client(ready).program == linked)
    assert(
      launch.client(ready).arguments ==
        "client" +: Launches.clientArguments(native.pair, ready, key, native.scenarios)
    )
    val hubs = Vector(
      Pair.Ours(OurServer.Native, OurClient.Jvm) -> Vector("hub"),
      Pair
        .OursInChromium(OurServer.Native) -> Vector("hub", "--page", layout.scalaJsClient.toString)
    )
    hubs.foreach { (pair, arguments) =>
      val hub = Launches.server(pair, layout)
      assert(hub.program == linked && hub.arguments == arguments)
    }
    for
      onLinux <- Runner.result(linuxHost, RequiredRuns.WhereSupported, native)(planned, never)
      onWindows <- Runner.result(windowsHost, RequiredRuns.WhereSupported, native)(never, never)
      refused <- Runner.result(
        windowsHost,
        RequiredRuns.Required(SuiteSystem.Linux),
        native
      )(never, never)
    yield
      assert(onLinux == SuiteResult.Ran(native, Verdict.of(native.run, Vector.empty)))
      assert(Judge.reportOf(onWindows).forall(_.startsWith("not run ours-native: ")))
      assert(Judge.reportOf(refused).forall(_.startsWith("FAIL ours-native: ")))
  }

  "R159 Host that is not Linux: a signal run with no plan starts no process, and each other run still runs" in {
    val pair = new Asked.OfPair(ourPair, Vector(Scenario.Invoke))
    val ourInt = new Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Interrupt)
    val native = new Asked.Signal(SignalServer.Ours(OurServer.Native), StopSignal.Interrupt)
    val free = RequiredRuns.WhereSupported
    def never[A]: A => Verdict < Async = _ => fail("a process of this run started")
    val ran = Verdict.of(pair.run, Vector.empty)
    def planned(plan: SignalPlan): Verdict < Async = Verdict.of(plan.asked.run, Vector.empty)
    for
      skipped <- Runner.result(SuiteHost.Other, free, ourTerm)(never, never)
      elsewhere <- Runner.result(SuiteHost.Other, free, pair)(_ => ran, never)
      onLinux <- Runner.result(linuxHost, free, ourTerm)(never, planned)
      // Windows runs the interrupt and has no way for the terminate signal.
      interrupt <- Runner.result(windowsHost, free, ourInt)(never, planned)
      terminate <- Runner.result(windowsHost, free, ourTerm)(never, never)
      nativeThere <- Runner.result(windowsHost, free, native)(never, never)
      nativeHere <- Runner.result(linuxHost, free, native)(never, planned)
      // A runner that reads another system than the task starts no signal run.
      refused <- Runner.result(
        linuxHost,
        RequiredRuns.Required(SuiteSystem.Windows),
        ourInt
      )(never, never)
    yield
      assert(skipped == SuiteResult.SignalNotRun(NotRun.UnknownSystem(ourTerm)))
      assert(elsewhere == SuiteResult.Ran(pair, ran))
      assert(Judge.reportOf(nativeThere).forall(_.startsWith("not run signal-int-native-hub: ")))
      assert(nativeHere == SuiteResult.Ran(native, Verdict.of(native.run, Vector.empty)))
      assert(onLinux == SuiteResult.Ran(ourTerm, Verdict.of(ourTerm.run, Vector.empty)))
      assert(interrupt == SuiteResult.Ran(ourInt, Verdict.of(ourInt.run, Vector.empty)))
      assert(
        terminate == SuiteResult.SignalNotRun(
          NotRun.NoTerminateOnWindows(SignalServer.Ours(OurServer.Jvm))
        )
      )
      assert(
        refused == SuiteResult.SignalNotRun(
          NotRun.OtherSystem(ourInt, SuiteSystem.Windows, linuxHost)
        )
      )
    end for
  }

  "R159 Client that does not reconnect: the run fails with its reason, and the server still has to end with 0" in {
    val reason = "the connection closed and no reconnect began: no error"
    signalled(ourTerm)(
      stoppingHub(0),
      holder(
        1,
        s"fail signal-reconnect-after-close: $reason",
        s"fail signal-reconnect-after-loss: $reason"
      )
    ).map { (failures, sent) =>
      assert(sent)
      assert(
        failures == Vector(
          Failure.ScenarioFailed(SignalCheck.ReconnectAfterClose, reason),
          Failure.NotExpected(SignalCheck.ReconnectAfterLoss)
        )
      )
    }
  }

  "R159 a client that never holds a connection fails the run, and no signal is sent" in {
    val brief = signalQuick.copy(connect = 3.seconds)
    for
      refused <- signalled(ourTerm)(
        stoppingHub(0),
        (_, _) => playing("client-exit", "1", "package 11.0.0", "fail signal-connected: refused")
      )
      silent <- signalled(ourTerm, brief)(stoppingHub(0), (_, _) => playing("hang"))
    yield
      assert(
        refused == (
          Vector(
            Failure.ScenarioFailed(SignalCheck.Connected, "refused"),
            Failure.NoResult(SignalCheck.ReconnectAfterClose)
          ),
          false
        )
      )
      assert(silent == (Vector(Failure.TimedOut(Step.ClientConnect)), false))
      assert(silent._1.map(_.text) == Vector("the client did not connect within its time limit"))
    end for
  }

  "R159 a signal that is not sent fails the run and says why" in {
    val missing = Program("no-such-program-of-the-suite")
    for
      absent <- signalled(ourTerm)(
        stoppingHub(0),
        holder(0, afterClose),
        _ => Launch(missing, Vector.empty, Path.of("."), noEnv)
      )
      refused <- signalled(ourTerm)(
        stoppingHub(0),
        holder(0, afterClose),
        _ => playing("client-exit", "1")
      )
    yield
      assert(!absent._2 && !refused._2)
      absent._1 match
        case Vector(Failure.SignalNotSent(SendFault.NotStarted(program, _))) =>
          assert(program == missing)
        case other => fail(s"Unexpected failures: $other")
      assert(
        refused._1.map(_.text) ==
          Vector("the signal was not sent: the program that sends it ended with the exit code 1")
      )
    end for
  }

  private def planOf(host: SuiteHost, asked: Asked.Signal): SignalPlan =
    SignalPlan
      .of(host, RequiredRuns.WhereSupported, asked)
      .getOrElse(sys.error(s"${asked.run.name} has no plan on $host"))

  "R159 a signal run starts its server with default signals, the holding client in Node.js, and kill for the process of the server" in {
    val hubDll =
      Path.of("repo", "signalr-peers", "dotnet", "Hub", "bin", "Release", "net10.0", "Hub.dll")
    val aspnetInt = new Asked.Signal(SignalServer.AspNet(DotNet.V10), StopSignal.Interrupt)
    val pid = ProcessId.of(4711L)
    // Linux and macOS have one launch.
    SuiteSystem.values.toVector.filter(_ != SuiteSystem.Windows).foreach { system =>
      val host = SuiteHost.Known(system)
      val reference = Launches.ofSignal(planOf(host, aspnetInt), layout)
      val ours = Launches.ofSignal(planOf(host, ourTerm), layout)
      val perl = Vector("perl", "-e", Launches.DefaultSignals, "--")
      assert(reference.server.command == perl ++ Vector("dotnet", hubDll.toString))
      assert(reference.server.environment.get("DOTNET_ROLL_FORWARD") == Some("LatestPatch"))
      assert(
        ours.server.command ==
          perl ++ Vector(layout.java.toString, "signalrpeers.SignalHubProgram")
      )
      assert(ours.server.environment == Map("CLASSPATH" -> "a.jar"))
      assert(
        ours.client(ready).command ==
          Vector("node", "hold.mjs", "signalr-11", "http://127.0.0.1:5000/scenarios")
      )
      assert(ours.client(ready).directory == layout.js)
      assert(ours.send(pid).command == Vector("kill", "-TERM", "4711"))
      assert(reference.send(pid).command == Vector("kill", "-INT", "4711"))
    }
    assert(Launches.DefaultSignals.contains("$SIG{INT} = $SIG{TERM} = 'DEFAULT'"))
    // The name is the name of a program that exists.
    val loader = getClass.getClassLoader
    assert(Class.forName(Launches.signalHubProgram, false, loader).getName.nonEmpty)
    assert(Runner.signalLimits.afterSignal == 15.seconds)
    assert(Runner.signalLimits.serverStop == Runner.ServerStopLimit)
  }

  "R169 Ctrl+C on Windows: the console program hosts the server and is asked to send the event" in {
    val dotnet = Path.of("repo", "signalr-peers", "dotnet")
    def built(project: String, version: String): String =
      dotnet.resolve(Path.of(project, "bin", "Release", version, s"$project.dll")).toString
    val console = built("ConsoleEvents", "net11.0")
    val ourInt = new Asked.Signal(SignalServer.Ours(OurServer.Jvm), StopSignal.Interrupt)
    val aspnetInt = new Asked.Signal(SignalServer.AspNet(DotNet.V10), StopSignal.Interrupt)
    val ours = Launches.ofSignal(planOf(windowsHost, ourInt), layout)
    val reference = Launches.ofSignal(planOf(windowsHost, aspnetInt), layout)
    assert(
      ours.server.command ==
        Vector("dotnet", console, "host", layout.java.toString, "signalrpeers.SignalHubProgram")
    )
    // The server keeps its own environment and its own directory under the console program.
    assert(ours.server.environment.get("CLASSPATH") == Some("a.jar"))
    assert(ours.server.environment.get("DOTNET_ROLL_FORWARD") == Some("LatestPatch"))
    assert(ours.server.directory == layout.root)
    assert(
      reference.server.command ==
        Vector("dotnet", console, "host", "dotnet", built("Hub", "net10.0"))
    )
    assert(reference.server.directory == dotnet)
    // The process that the runner sees is the console program, and the sender names it.
    val pid = ProcessId.of(4711L)
    assert(ours.send(pid).command == Vector("dotnet", console, "send", "ctrl-c", "4711"))
    assert(reference.send(pid).command == ours.send(pid).command)
    assert(ours.client(ready).command == reference.client(ready).command)
    // Windows has no plan for a terminate run, so no launch can be made for one.
    assert(SignalPlan.of(windowsHost, RequiredRuns.WhereSupported, ourTerm).isLeft)
  }

  private val posix: Boolean = !sys.props.get("os.name").exists(_.startsWith("Windows"))

  if posix then
    "R169 Server whose parent ignores the interrupt: a program that starts through the launch of Linux and macOS ends for SIGINT and for SIGTERM" in {
      // The shell ignores both signals and becomes the command, so the command inherits them as
      // ignored. The program then outlives each signal, and the same program behind the launch
      // does not. It says `ready` when it runs, so no signal comes before the launch is over.
      def underIgnoringParent(launch: Launch): Launch =
        Launch(
          Program("sh"),
          Vector("-c", "trap '' INT TERM; exec \"$@\"", "sh") ++ launch.command,
          launch.directory,
          launch.environment
        )
      val root = Path.of(".").toAbsolutePath
      val sleeping =
        Launch(Program("sh"), Vector("-c", "echo ready; exec sleep 30"), root, noEnv)
      val testLayout = Layout(root, "", Path.of(java))
      def after(signal: StopSignal, launch: Launch): Maybe[Int] < Async =
        Scope.run {
          Child.start(underIgnoringParent(launch)).map {
            case Left(fault) => fail(s"${fault.program} did not start: ${fault.reason}")
            case Right(child) =>
              child.next(10.seconds).map { said =>
                assert(said == Present(Output.Line("ready")), "the program did not start")
                val sender = Launches.signalSender(SignalWay.Kill(signal), child.pid, testLayout)
                Child.start(sender).map {
                  case Left(fault) => fail(s"${fault.program} did not start: ${fault.reason}")
                  case Right(sender) =>
                    sender.exitCode(10.seconds).andThen(child.exitCode(3.seconds))
                }
              }
          }
        }
      for
        ignoredInt <- after(StopSignal.Interrupt, sleeping)
        ignoredTerm <- after(StopSignal.Terminate, sleeping)
        takenInt <- after(StopSignal.Interrupt, Launches.withDefaultSignals(sleeping))
        takenTerm <- after(StopSignal.Terminate, Launches.withDefaultSignals(sleeping))
      yield
        assert(ignoredInt == Absent, "the program ended for a SIGINT that it inherited as ignored")
        assert(
          ignoredTerm == Absent,
          "the program ended for a SIGTERM that it inherited as ignored"
        )
        // 130 and 143 are how the JVM reports a process that SIGINT or SIGTERM ended.
        assert(takenInt == Present(130))
        assert(takenTerm == Present(143))
    }
  end if
end RunnerTest
