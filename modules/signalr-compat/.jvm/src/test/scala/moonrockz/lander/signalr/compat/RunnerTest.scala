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
          child <- Child.start(
            Vector(java, parentFile.toString, java, waitingFile.toString),
            directory,
            Map.empty
          )
          below <- lineWith(child, "child ")
          up <- lineWith(child, "up")
          quiet <- child.next(200.millis)
        yield
          val belowPid =
            below.map(_.drop(6).toLong).getOrElse(sys.error("The parent named no child."))
          (child.pid, belowPid, up.isDefined, quiet, alive(child.pid) && alive(belowPid))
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
        child <- Child.start(Vector(java, "-version"), directory, Map.empty)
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
    val ours = Launches.server(Pair.Ours(OurClient.Jvm), layout)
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
      Launches.clientArguments(Pair.Ours(OurClient.Jvm), ready, key, scenarios) == Vector(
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
      Launches.client(Pair.OurServerWith(Partner.DotNetClient(DotNet.V11)), layout, arguments)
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
    assert(dotnet.map(_.command) == Right(Vector("dotnet", assembly.toString, "a", "b")))
    val official = Launches.client(
      Pair.OurServerWith(Partner.OfficialJs(DotNet.V10, JsHost.Bun)),
      layout,
      arguments
    )
    assert(official.map(_.command) == Right(Vector("bun", "client.mjs", "signalr-10", "a", "b")))
    assert(official.map(_.directory) == Right(Path.of("repo", "signalr-peers", "js")))
    val ours = Launches.client(Pair.OurClientWith(OurClient.Jvm, DotNet.V10), layout, arguments)
    assert(
      ours.map(_.command.drop(1)) == Right(
        Vector("moonrockz.lander.signalr.compat.ClientProgram", "a", "b")
      )
    )
    assert(Launches.client(Pair.Ours(OurClient.Js(JsHost.Node)), layout, arguments).isLeft)
  }

  "R149 the arguments name pairs and scenarios, and no pair means each pair that can run" in {
    assert(Runner.parse(Vector.empty) == Right(Runner.Request.Pairs(Pair.runnable, None)))
    assert(
      Runner.parse(Vector("--pair", "ours-jvm", "--scenario", "invoke", "--pair", "ours-jvm")) ==
        Right(Runner.Request.Pairs(Vector(Pair.Ours(OurClient.Jvm)), Some(Vector(Scenario.Invoke))))
    )
    assert(Runner.parse(Vector("--pins")) == Right(Runner.Request.Pins))
    assert(Runner.parse(Vector("--pins", "--pair", "ours-jvm")).isLeft)
    assert(Runner.parse(Vector("--scenario", "invoke", "--pins")).isLeft)
    assert(Runner.parse(Vector("--pair", "ours-node")).isLeft)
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
      same <- Runner.pins(there)
    yield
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
    assert(ClientProgram.parse(good).map(_._2) == Right(Vector(Scenario.Invoke)))
    assert(ClientProgram.parse(good.updated(2, "net9")).isLeft)
    assert(ClientProgram.parse(good.updated(3, "Run 1")).isLeft)
    assert(ClientProgram.parse(good.updated(4, "nothing")).isLeft)
    assert(ClientProgram.parse(good.take(3)).isLeft)
  }
end RunnerTest
