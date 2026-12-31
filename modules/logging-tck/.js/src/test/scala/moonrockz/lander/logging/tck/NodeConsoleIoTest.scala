package moonrockz.lander.logging.tck

import kyo.*
import moonrockz.lander.logging.*
import scala.scalajs.js as sjs

/** The console scenarios of the TCK on the Node.js adapter. Its two streams are real streams of
  * Node.js that lead to files, or to the input of a program that ended.
  */
class NodeConsoleIoTest extends ConsoleIoContract with NodeRealFiles:
  import sjs.Dynamic.literal

  private val fs = NodeRealFiles.fs

  /** Start `action` and wait for `event` of the emitter that it gives. The listener is there before
    * Node.js can send an event.
    */
  private def after(event: String)(action: => sjs.Dynamic): sjs.Dynamic < Async =
    Promise.init[Unit, Any].map { seen =>
      Sync
        .defer {
          val listener: sjs.Function1[sjs.Any, Unit] = _ =>
            import AllowUnsafe.embrace.danger
            seen.unsafe.completeDiscard(Result.succeed(()))
          val emitter = action
          val _ = emitter.once(event, listener)
          emitter
        }
        .map(emitter => seen.get.andThen(emitter))
    }

  private def stream(path: String): sjs.Dynamic < (Async & Scope) =
    Scope.acquireRelease(Sync.defer(fs.createWriteStream(path)))(open =>
      after("close")(open.end()).unit
    )

  def captured(use: ConsoleIo => Unit < (Async & Scope)): Captured < (Async & Scope) =
    emptyDirectory.map { directory =>
      val paths = List("out", "err").map(name => s"${directory.value}/$name")
      // The streams close before the test reads the files and before their scope deletes them.
      Scope
        .run(Kyo.foreach(paths)(stream).map { streams =>
          use(
            NodeConsole
              .consoleIo(literal(stdout = streams(0), stderr = streams(1), env = literal()))
          )
        })
        .andThen {
          val texts = paths.map(fs.readFileSync(_, "utf8").asInstanceOf[String])
          Captured(texts(0), texts(1))
        }
    }

  def unread[A](use: ConsoleIo => A < (Async & Scope)): A < (Async & Scope) =
    after("close") {
      sjs.Dynamic.global
        .require("node:child_process")
        .spawn(
          sjs.Dynamic.global.process.execPath,
          sjs.Array("-e", "0"),
          literal(stdio = sjs.Array("pipe", "ignore", "ignore"), windowsHide = true)
        )
    }.map(program => use(NodeConsole.consoleIo(literal(stderr = program.stdin, env = literal()))))

  "a run that fails closes both streams" in
    ConsoleIoContract
      .afterFailure(this)
      .map(writes => assert(writes.size == 2 && writes.forall(_.isFailure), writes.toString))
end NodeConsoleIoTest
