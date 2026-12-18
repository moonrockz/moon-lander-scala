package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import moonrockz.lander.core.AppName

import scala.scalajs.js as sjs
import scala.scalajs.js.annotation.JSExportTopLevel
import scala.scalajs.js.timers.setTimeout

object OwnedChild:
  @JSExportTopLevel("runChild", moduleID = "child")
  def runChild(readFlag: sjs.Function0[Int], send: sjs.Function1[String, Unit]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val probe = new SignalProbe:
      def read: Option[SignalKind] < Sync = Sync.defer {
        readFlag() match
          case 1 => Some(SignalKind.Interrupt)
          case 2 => Some(SignalKind.Terminate)
          case _ => None
      }
    val app = AppName.parse("child").getOrElse(sys.error("app"))
    val name = ServiceName.parse("one").getOrElse(sys.error("name"))
    val hook: Hook[Unit] = ctx => ctx.reason.map(reason => send(reason.get.toString))
    val runner = ServicePlan
      .empty[Unit]
      .add(Service(name, Map(Phase.Stop -> hook)))
      .getOrElse(sys.error("service"))
      .enclosing()
    val run = runner
      .run(app, (), SignalSource.External(probe))(_ => ()) { ctx =>
        Sync.defer {
          val token = ctx.control.token
          send("ready")
          while !token.stopRequestedNow() do ()
        }
      }
      .map(result => send(result.selected.value.toString))
    val _ = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run))
  end runChild
end OwnedChild

class ForeignCallbackTest extends Test[Async]:
  "R45 timer callbacks can poll and request without a current task" in {
    val app = AppName.parse("child").getOrElse(fail("name"))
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

  "R45 R46 a parent signals a busy Scala.js worker without changing its listeners" in Sync.defer {
    val script = """
      const {Worker} = require("node:worker_threads");
      const child = `
        const {parentPort,workerData} = require("node:worker_threads");
        const flag = new Int32Array(workerData.buffer);
        const kinds = ["SIGINT","SIGTERM"];
        const listener = () => {};
        kinds.forEach(k => process.on(k, listener));
        const initial = kinds.map(k => process.listeners(k));
        function check() {
          kinds.forEach((k,i) => require("node:assert").deepStrictEqual(process.listeners(k),initial[i]));
        }
        const api = require(workerData.path);
        check();
        api.runChild(() => Atomics.load(flag,0), s => {
          check();
          parentPort.postMessage(s);
        });
      `;
      async function exercise(value) {
        const buffer = new SharedArrayBuffer(4);
        const worker = new Worker(child, {eval:true,workerData:{buffer,path:process.argv[1]}});
        const messages = [];
        let timer;
        try {
          await new Promise((resolve,reject) => {
            timer = setTimeout(() => reject(Error("worker timeout " + messages)),10000);
            worker.once("error", reject);
            worker.once("exit", code => reject(Error("premature exit " + code)));
            worker.on("message", s => {
              messages.push(s);
              if (s === "ready") Atomics.store(new Int32Array(buffer),0,value);
              if (messages.length === 3) resolve();
            });
          });
          console.log(messages.join("/"));
        } finally {
          clearTimeout(timer);
          await worker.terminate();
        }
      }
      exercise(1).then(() => exercise(2)).catch(e => {console.error(e);process.exitCode = 1;});
    """
    val node = sjs.Dynamic.global.process.execPath
    val path = sjs.Dynamic.global.__dirname.asInstanceOf[String] + "/child.js"
    val result = sjs.Dynamic.global
      .require("node:child_process")
      .spawnSync(
        node,
        sjs.Array("-e", script, path),
        sjs.Dynamic.literal(encoding = "utf8", timeout = 25000)
      )
    assert(result.status.asInstanceOf[Int] == 0, result.stderr.asInstanceOf[String])
    assert(
      result.stdout
        .asInstanceOf[String]
        .trim == "ready/Signal(Interrupt)/130\nready/Signal(Terminate)/143"
    )
  }
end ForeignCallbackTest
