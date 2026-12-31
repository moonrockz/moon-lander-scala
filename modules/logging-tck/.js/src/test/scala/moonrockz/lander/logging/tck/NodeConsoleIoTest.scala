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

  def captured(use: ConsoleIo => Unit < (Async & Scope)): Captured < (Async & Scope) =
    emptyDirectory.map { directory =>
      val paths = List("out", "err").map(name => s"${directory.value}/$name")
      val streams = paths.map(fs.createWriteStream(_))
      val process = literal(stdout = streams(0), stderr = streams(1), env = literal())
      use(NodeConsole.consoleIo(process))
        .andThen(Kyo.foreachDiscard(streams)(stream => after("close")(stream.end()).unit))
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
end NodeConsoleIoTest
