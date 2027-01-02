package moonrockz.lander.hosting

import kyo.{ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must

import scala.scalajs.js as sjs
import scala.scalajs.js.annotation.JSExportTopLevel
import scala.scalajs.js.timers.setTimeout

/** The host of the pinned `console-worker-program`: it runs in a worker whose parent owns the
  * signals, and its command only polls.
  */
object OwnedChild:
  @JSExportTopLevel("runChild", moduleID = "child")
  def runChild(takeSignal: sjs.Function0[Int], send: sjs.Function1[String, Unit]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val probe = new SignalProbe:
      def read: Option[SignalKind] < Sync = Sync.defer {
        takeSignal() match
          case 1 => Some(SignalKind.Interrupt)
          case 2 => Some(SignalKind.Terminate)
          case _ => None
      }
    def say(line: String): Unit < Sync = Sync.defer(send(line))
    val app = must(AppName.parse("child"))
    def service(id: String) = Service[Unit](
      must(ServiceName.parse(id)),
      Map(
        Phase.Stopping -> (ctx =>
          ctx.reason.map(reason => say(s"$id.stopping ${reason.fold("none")(_.toString)}"))
        ),
        Phase.Stop -> (_ => say(s"$id.stop")),
        Phase.Stopped -> (_ => say(s"$id.stopped"))
      )
    )
    val runner = ServicePlan
      .empty[Unit]
      .add(service("a"))
      .flatMap(_.add(service("b")))
      .getOrElse(sys.error("services"))
      .enclosing()
    val reporting = Reporting(finalizeRun =
      selected =>
        say(s"finalizer=begin ${selected.value}")
          .andThen(Async.sleep(50.millis))
          .andThen(say("drained=true"))
          .map(_ => must(ExitCode.from(7)): ExitCode)
    )
    val run = runner
      .run(app, (), SignalSource.External(probe), reporting)(_ => ()) { ctx =>
        Sync.defer {
          val token = ctx.control.token
          send("ready")
          while !token.stopRequestedNow() do ()
        }
      }
      .map(result => send(s"selected=${result.selected.value}"))
    val _ = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run))
  end runChild
end OwnedChild

class ForeignCallbackTest extends Test[Async]:
  "R45 timer callbacks can poll and request without a current task" in {
    val app = must(AppName.parse("child"))
    var trace = List.empty[Boolean]
    ServicePlan
      .empty[Unit]
      .enclosing()
      .run(app, ())(_ => ()) { ctx =>
        Sync.defer {
          val callbacks = ctx.control.callbacks
          val token = ctx.control.token
          def read =
            List(ctx.stopRequestedNow(), callbacks.stopRequested(), token.stopRequestedNow())
          val _ = setTimeout(0) {
            trace = read
            callbacks.requestStop()
            trace = trace ++ read
          }
          Fiber.never.map(_.get)
        }
      }
      .map { result =>
        assert(trace == List(false, false, false, true, true, true))
        assert(result.outcome.reason == StopReason.Requested)
      }
  }

  /** The pinned `launcher.ts`: the process owns SIGINT and SIGTERM, and publishes each one to the
    * worker through shared memory. The worker gives an error for a listener on a signal.
    */
  private val launcher = """
    const {Worker} = require("node:worker_threads");
    const assert = require("node:assert");
    const [path, name] = process.argv.slice(1);
    const child = `
      const {parentPort, workerData} = require("node:worker_threads");
      const flag = new Int32Array(workerData.buffer);
      const originalOn = process.on;
      process.on = function (event, ...rest) {
        if (/^SIG/.test(event)) throw new Error("a competing listener for " + event);
        return originalOn.call(this, event, ...rest);
      };
      require(workerData.path).runChild(
        () => Atomics.exchange(flag, 0, 0),
        line => { parentPort.postMessage(line); });
    `;
    const buffer = new SharedArrayBuffer(4);
    const flag = new Int32Array(buffer);
    const owners = {
      SIGINT: () => Atomics.store(flag, 0, 1),
      SIGTERM: () => Atomics.store(flag, 0, 2)
    };
    for (const [event, listener] of Object.entries(owners)) process.on(event, listener);
    const worker = new Worker(child, {eval: true, workerData: {buffer, path}});
    const timer = setTimeout(() => { throw new Error("worker timeout"); }, 15000);
    worker.on("error", error => { throw error; });
    worker.on("message", line => {
      console.log(line);
      // Windows cannot send a signal to one process, so the listeners get the event itself.
      if (line === "ready")
        process.platform === "win32" ? process.emit(name) : process.kill(process.pid, name);
      if (!line.startsWith("selected=")) return;
      clearTimeout(timer);
      for (const [event, listener] of Object.entries(owners))
        assert.deepStrictEqual(process.listeners(event), [listener]);
      console.log("owner-listeners=intact");
      worker.terminate().then(() => {
        for (const [event, listener] of Object.entries(owners)) process.off(event, listener);
      });
    });
  """

  /** The two signals that the parent of the worker owns. */
  private enum Owned(val event: String, val kind: SignalKind):
    case Interrupt extends Owned("SIGINT", SignalKind.Interrupt)
    case Terminate extends Owned("SIGTERM", SignalKind.Terminate)

  /** The lines of the worker after its parent got `signal`. */
  private def owned(signal: Owned)(using AssertScope): List[String] =
    val path = sjs.Dynamic.global.__dirname.asInstanceOf[String] + "/child.js"
    val result = sjs.Dynamic.global
      .require("node:child_process")
      .spawnSync(
        sjs.Dynamic.global.process.execPath,
        sjs.Array("-e", launcher, path, signal.event),
        sjs.Dynamic.literal(encoding = "utf8", timeout = 25000, windowsHide = true)
      )
    assert(result.status.asInstanceOf[Int] == 0, result.stderr.asInstanceOf[String])
    result.stdout.asInstanceOf[String].linesIterator.toList

  private def stopped(kind: SignalKind): List[String] =
    List(
      "ready",
      s"b.stopping Signal($kind)",
      s"a.stopping Signal($kind)",
      "b.stop",
      "a.stop",
      "b.stopped",
      "a.stopped"
    )

  /** The finalizer gets 0, the code of a stop with no fault, and its own 7 is the final code. */
  private val drained: List[String] = List("finalizer=begin 0", "drained=true", "selected=7")

  "R363 External console reader" - {
    "Synchronous worker cancellation" in Sync.defer {
      val lines = owned(Owned.Interrupt)
      assert(lines.take(7) == stopped(SignalKind.Interrupt), lines.toString)
      // The signal selects 0, which the finalizer gets, and the 7 of the finalizer is the final code.
      assert(lines.drop(7).take(3) == drained, lines.toString)
    }

    "Parent termination signal" in Sync.defer {
      val lines = owned(Owned.Terminate)
      assert(lines.take(7) == stopped(SignalKind.Terminate), lines.toString)
      assert(lines.drop(7).take(3) == drained, lines.toString)
    }

    "External ownership is retained" in Sync.defer {
      // The worker raises an error for each listener that the host would add.
      val lines = owned(Owned.Interrupt)
      assert(lines.last == "owner-listeners=intact", lines.toString)
    }
  }

  "R366 Console finalization with external signals" - {
    "Finalizer after worker stop" in Sync.defer {
      for signal <- Owned.values do
        val kind = signal.kind
        val lines = owned(signal)
        assert(
          lines == stopped(kind) ++ drained :+ "owner-listeners=intact",
          lines.toString
        )
    }
  }
end ForeignCallbackTest
