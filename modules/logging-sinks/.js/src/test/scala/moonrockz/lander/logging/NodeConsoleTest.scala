package moonrockz.lander.logging

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.Stream as Target
import scala.scalajs.js as sjs

/** The rules of the Node.js console for values that stand for `process`. */
class NodeConsoleTest extends Test[Async]:
  import sjs.Dynamic.literal

  private def console(process: sjs.Any): ConsoleIo = NodeConsole.consoleIo(process)

  "R607 a stream is a color terminal, a plain terminal, redirected or unknown" in {
    val colors: sjs.Function0[Boolean] = () => true
    val none: sjs.Function0[Boolean] = () => false
    def kind(stream: sjs.Dynamic): TerminalCapability =
      val on: sjs.Function2[String, sjs.Any, Unit] = (_, _) => ()
      stream.on = on
      console(literal(stderr = stream)).terminal(Target.Stderr)
    assert(kind(literal(isTTY = true, hasColors = colors)) == TerminalCapability.ColorTerminal)
    assert(kind(literal(isTTY = true, hasColors = none)) == TerminalCapability.PlainTerminal)
    assert(kind(literal(isTTY = true)) == TerminalCapability.Unknown)
    assert(kind(literal(isTTY = false)) == TerminalCapability.Redirected)
    assert(kind(literal()) == TerminalCapability.Redirected)
    assert(kind(literal(isTTY = "yes")) == TerminalCapability.Unknown)
  }

  "R607 the hint comes from the environment of the process" in {
    assert(console(literal(env = literal(NO_COLOR = "1"))).hint == ColorHint.Refused)
    assert(console(literal(env = literal(TERM = "dumb"))).hint == ColorHint.Refused)
    assert(
      console(literal(env = literal(NO_COLOR = "", TERM = "xterm"))).hint == ColorHint.Permitted
    )
    assert(console(literal()).hint == ColorHint.Permitted)
  }

  "R607 a runtime without process streams has an unknown terminal and a failed write" in
    Kyo
      .foreach(
        List[sjs.Any](sjs.undefined, null, literal(), literal(stdout = null, stderr = null))
      ) { process =>
        val absent = console(process)
        absent.write(Target.Stdout, "text").map { result =>
          assert(result == Result.fail(NodeConsole.unavailable))
          assert(absent.terminal(Target.Stdout) == TerminalCapability.Unknown)
          assert(absent.hint == ColorHint.Permitted)
        }
      }
      .unit

  "R607 a write completes with the callback, and a failure has the text of Node.js" in {
    var listeners = 0
    val on: sjs.Function2[String, sjs.Any, Unit] =
      (event, _) => if event == "error" then listeners += 1
    def stream(write: sjs.Function3[String, String, sjs.Function1[sjs.Any, Unit], Boolean]) =
      console(literal(stdout = literal(on = on, write = write)))
    var held = Option.empty[sjs.Function1[sjs.Any, Unit]]
    val waiting = stream { (_, _, done) => held = Some(done); false }
    val failing = stream { (_, _, done) => done(new sjs.Error("write EPIPE")); false }
    val raising = stream((_, _, _) => throw sjs.JavaScriptException(new sjs.TypeError("closed")))
    for
      fiber <- Fiber.initUnscoped(waiting.write(Target.Stdout, "text"))
      _ <- Async.sleep(20.millis)
      early <- fiber.done
      _ <- Sync.defer(held.foreach(_(null)))
      late <- fiber.get
      failed <- failing.write(Target.Stdout, "text")
      _ <- failing.write(Target.Stdout, "text")
      raised <- raising.write(Target.Stdout, "text")
    yield
      assert(!early && late == Result.succeed(()))
      assert(failed == Result.fail("Error: write EPIPE"))
      assert(raised == Result.fail("TypeError: closed"))
      // One listener for each stream, whatever the number of its writes.
      assert(listeners == 3)
    end for
  }

  "R607 this process has the two streams" in
    Kyo
      .foreach(List(Target.Stdout, Target.Stderr)) { stream =>
        NodeConsole.consoleIo.write(stream, "").map(result => assert(result.isSuccess))
      }
      .unit
end NodeConsoleTest
