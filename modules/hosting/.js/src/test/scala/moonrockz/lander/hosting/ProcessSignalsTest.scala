package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

import scala.scalajs.js as sjs
import scala.scalajs.js.annotation.JSExportTopLevel

/** A process of its own that owns its signals. The script of the test sends them. */
object SignalledChild:
  private type Write = sjs.Function1[String, Unit]
  private type End = sjs.Function1[Int, Unit]

  private def run(write: Write, end: End)(stopB: Unit < Async): Unit =
    import kyo.AllowUnsafe.embrace.danger
    def hook(service: String, phase: Phase, work: Unit < Async = ()): (Phase, Hook[Unit]) =
      phase -> (ctx =>
        ctx.reason.map { reason =>
          val why = reason.fold("")(r => s" $r")
          Sync.defer(write(s"$service.$phase$why")).andThen(work)
        }
      )
    def service(id: String, stop: Unit < Async) = Service[Unit](
      must(ServiceName.parse(id)),
      Map(
        hook(id, Phase.Start),
        hook(id, Phase.Stopping),
        hook(id, Phase.Stop, stop),
        hook(id, Phase.Stopped)
      )
    )
    val plan = ServicePlan
      .empty[Unit]
      .add(service("a", ()))
      .flatMap(_.add(service("b", stopB)))
      .getOrElse(sys.error("services"))
    val result = plan
      .enclosing()
      .run(must(AppName.parse("child")), (), SignalSource.Installed(ProcessSignals.platform))(_ =>
        ()
      )(_ => Sync.defer(write("command")).andThen(Fiber.never.map(_.get)))
    val _ = Sync.Unsafe.evalOrThrow(
      Fiber.initUnscoped(result.map(r => Sync.defer(end(r.selected.value))))
    )
  end run

  @JSExportTopLevel("runSignalled", moduleID = "child")
  def runSignalled(write: Write, end: End): Unit = run(write, end)(())

  /** Its stop never ends, so only a second signal ends the process in time. */
  @JSExportTopLevel("runHanging", moduleID = "child")
  def runHanging(write: Write, end: End): Unit = run(write, end)(Fiber.never.map(_.get))
end SignalledChild

class ProcessSignalsTest extends Test[Async]:
  // The signals of a process have one owner, so the leaves cannot run at the same time.
  override def config: RunConfig = super.config.sequential

  private val windows = sjs.Dynamic.global.process.platform.asInstanceOf[String] == "win32"

  /** The names of Node.js for the three kinds on the platform of this run. */
  private val names = Map(
    SignalKind.Interrupt -> "SIGINT",
    SignalKind.Terminate -> (if windows then "SIGHUP" else "SIGTERM"),
    SignalKind.Quit -> (if windows then "SIGBREAK" else "SIGQUIT")
  )

  private val script = """
    const [path, entry, ...signals] = process.argv.slice(1);
    const kinds = ["SIGINT", "SIGTERM", "SIGQUIT", "SIGHUP", "SIGBREAK"];
    const own = () => {};
    process.on("SIGINT", own);
    const listeners = () => JSON.stringify(kinds.map(k => process.listeners(k).length));
    const before = listeners();
    const alive = setInterval(() => {}, 1000);
    // Windows cannot send a console event to one process, so Node.js gets the event itself.
    const send = name => setImmediate(() =>
      process.platform === "win32" ? process.emit(name) : process.kill(process.pid, name));
    const marks = {"command": signals[0], "b.Stop": signals[1]};
    require(path)[entry](
      line => {
        console.log(line);
        const next = marks[line.split(" ")[0]];
        if (next) send(next);
      },
      status => {
        clearInterval(alive);
        console.log("listeners " + (listeners() === before && process.listeners("SIGINT")[0] === own));
        process.exitCode = status;
      });
  """

  private def child(entry: Entry, signals: SignalKind*)(using
      AssertScope
  ): (Int, List[String]) =
    val process = sjs.Dynamic.global.process
    val path = sjs.Dynamic.global.__dirname.asInstanceOf[String] + "/child.js"
    val result = sjs.Dynamic.global
      .require("node:child_process")
      .spawnSync(
        process.execPath,
        sjs.Array(Seq("-e", script, path, entry.name) ++ signals.map(names)*),
        sjs.Dynamic.literal(encoding = "utf8", timeout = 25000, windowsHide = true)
      )
    assert(result.stderr.asInstanceOf[String].isEmpty, result.stderr.asInstanceOf[String])
    (
      result.status.asInstanceOf[Int],
      result.stdout.asInstanceOf[String].linesIterator.toList
    )
  end child

  "R364 a signal of the process stops the run, and the listeners of the program stay" in Sync
    .defer {
      for kind <- SignalKind.values do
        val (status, lines) = child(Entry.Signalled, kind)
        val why = s"Signal($kind)"
        assert(status == kind.status, lines.toString)
        assert(
          lines == List(
            "a.Start",
            "b.Start",
            "command",
            s"b.Stopping $why",
            s"a.Stopping $why",
            s"b.Stop $why",
            s"a.Stop $why",
            s"b.Stopped $why",
            s"a.Stopped $why",
            "listeners true"
          )
        )
    }

  "R364 Existing default signal policy: a second signal ends the process with its own code" in Sync
    .defer {
      for (first, second) <- List(
          (SignalKind.Interrupt, SignalKind.Interrupt),
          (SignalKind.Interrupt, SignalKind.Terminate),
          (SignalKind.Terminate, SignalKind.Quit),
          (SignalKind.Quit, SignalKind.Interrupt)
        )
      do
        val (status, lines) = child(Entry.Hanging, first, second)
        val why = s"Signal($first)"
        assert(status == second.status, lines.toString)
        assert(
          lines == List(
            "a.Start",
            "b.Start",
            "command",
            s"b.Stopping $why",
            s"a.Stopping $why",
            s"b.Stop $why"
          )
        )
    }

  /** The two programs of `SignalledChild`. */
  private enum Entry(val name: String):
    case Signalled extends Entry("runSignalled")
    case Hanging extends Entry("runHanging")

  /** A process that a test looks into. */
  final private class FakeProcess(platform: String, refuse: Set[String] = Set.empty):
    var listeners: Vector[(String, sjs.Function0[Unit])] = Vector.empty
    var exits: Vector[Int] = Vector.empty

    /** What the program does for each new listener, before the process has it. */
    var newListener: () => Unit = () => ()
    private def on(name: String, listener: sjs.Function0[Unit]): Unit =
      if refuse(name) then throw sjs.JavaScriptException("refused")
      newListener()
      listeners = listeners :+ (name, listener)
    private def off(name: String, listener: sjs.Function0[Unit]): Unit =
      listeners = listeners.filterNot((n, l) => n == name && (l eq listener))
    val value: sjs.Object = sjs.Dynamic.literal(
      platform = platform,
      on = sjs.Any.fromFunction2(on),
      off = sjs.Any.fromFunction2(off),
      exit = sjs.Any.fromFunction1((status: Int) => exits = exits :+ status)
    )
    val signals: Signals = new ProcessSignals.Adapter(() => value)
    def send(name: String): Unit = listeners.filter(_._1 == name).foreach(_._2())
  end FakeProcess

  "R364 each platform has its three signals, and a release ignores a late one" in
    Kyo
      .foreachDiscard(
        List(
          "linux" -> List("SIGINT", "SIGTERM", "SIGQUIT"),
          "win32" -> List("SIGINT", "SIGHUP", "SIGBREAK")
        )
      ) { (platform, events) =>
        Kyo.foreachDiscard(events.zip(SignalKind.values)) { (event, kind) =>
          val process = new FakeProcess(platform)
          var seen = Vector.empty[SignalKind]
          for
            late <- Scope.run {
              process.signals.install(k => Sync.defer { seen = seen :+ k }).map { installed =>
                val added = process.listeners
                assert(installed && added.map(_._1) == events)
                process.send(event)
                assert(seen == Vector(kind) && process.exits.isEmpty)
                process.send(event)
                assert(seen == Vector(kind) && process.exits == Vector(kind.status))
                added
              }
            }
            _ <- Sync.defer(late.foreach(_._2()))
          yield assert(
            process.listeners.isEmpty && seen == Vector(kind) && process.exits.size == 1
          )
          end for
        }
      }

  "R364 the signals have one owner, and a refused listener gives back the others" in {
    val process = new FakeProcess("linux")
    val other = new FakeProcess("linux")
    val refusing = new FakeProcess("linux", Set("SIGQUIT"))
    for
      denied <- Scope.run(refusing.signals.install(_ => ()))
      pair <- Scope.run {
        for
          first <- process.signals.install(_ => ())
          second <- Scope.run(other.signals.install(_ => ()))
        yield (first, second)
      }
      again <- Scope.run(process.signals.install(_ => ()))
    yield assert(
      !denied && refusing.listeners.isEmpty && other.listeners.isEmpty && pair == (
        true,
        false
      ) && again &&
        process.listeners.isEmpty
    )
    end for
  }

  "R364 a signal in the middle of the installation leaves no listener behind" in {
    val process = new FakeProcess("linux")
    var seen = Vector.empty[SignalKind]
    // The program sends SIGINT as soon as the process has the first listener.
    process.newListener = () => if process.listeners.sizeIs == 1 then process.send("SIGINT")
    for answer <- Scope.run(
        process.signals
          .install(kind => Sync.defer { seen = seen :+ kind })
          .map(installed => (installed, process.listeners.size))
      )
    yield assert(
      answer == (true, 3) && seen == Vector(SignalKind.Interrupt) &&
        process.exits.isEmpty && process.listeners.isEmpty
    )
  }

  "R364 a runtime with no process refuses the signals" in
    Kyo
      .foreach(List[sjs.Any](sjs.undefined, null, sjs.Dynamic.literal()))(value =>
        Scope.run(new ProcessSignals.Adapter(() => value).install(_ => ()))
      )
      .map(answers => assert(answers.forall(!_)))
end ProcessSignalsTest
