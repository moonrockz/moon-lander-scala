package moonrockz.lander.tui

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import kyo.*
import kyo.test.*
import org.jline.terminal.{Attributes, Size}
import org.jline.terminal.impl.DumbTerminal
import org.jline.utils.NonBlocking
import scala.util.Using

class TuiTest extends Test[Async]:
  import Tui.*
  import Mode.*
  import Palette.*

  private val board = Board.start("compile", "test")
  private val view = ProgressView[String]("Build", identity, name => View.line(s"Task $name"))
  private val env = Map("TERM" -> "xterm-256color")

  "JT.watch R3 machine wins over CI and color never forces interaction" in {
    assert(policy(Output.Machine, Color.Always, env + ("CI" -> "true")) == Silent)
    assert(policy(Output.Plain, Color.Always, env) == Plain)
    assert(policy(Output.Auto, Color.Always, env + ("CI" -> "1")) == Plain)
    assert(policy(Output.Auto, Color.Auto, Map("TERM" -> "dumb")) == Plain)
    assert(policy(Output.Auto, Color.Auto, Map.empty) == Plain)
    assert(policy(Output.Auto, Color.Auto, env + ("NO_COLOR" -> "1")) == Interactive(Mono))
    assert(policy(Output.Auto, Color.Never, env) == Interactive(Mono))
    assert(policy(Output.Auto, Color.Auto, env) == Interactive(Colorful))
  }

  "JT.watch R3 unsuccessful terminal detection prints a single summary and never reads" in {
    var summaries = Vector.empty[String]
    val ready = board.update(Update("compile", Status.Done))
    session(ready, view, Interactive(Colorful), None, s => summaries = summaries :+ s.text)(
      Some(Update("test", Status.Failed("error")))
    ).map { end =>
      assert(end.finished)
      assert(summaries == Vector("Build\n[done] compile\n[failed] test - error"))
    }
  }

  "JT.watch R3 silent runs still consume completion without acquiring or printing" in
    session(Board.start("test"), view, Silent, fail("acquire"), _ => fail("output"))(
      Some(Update("test", Status.Done))
    ).map(end => assert(end.finished))

  final private class Fixture(keys: String)(using AssertScope):
    val output = new ByteArrayOutputStream()
    // A plain InputStream makes JLine start a reader thread on the first timed read.
    // Queue the bytes and EOF before the session so that read cannot race thread startup.
    val terminal =
      val bytes = keys.getBytes(UTF_8)
      val input = NonBlocking.nonBlockingPumpInputStream(bytes.length.max(1))
      Using.resource(input.getOutputStream)(_.write(bytes))
      new DumbTerminal(input, output)
    terminal.setSize(new Size(50, 12))
    val cooked = terminal.getAttributes
    cooked.setLocalFlag(Attributes.LocalFlag.ISIG, true)
    terminal.setAttributes(cooked)
    private var restores = 0
    def run(poll: => Option[Update[String]] < Async): Board[String] < Async =
      session(
        board,
        view,
        Interactive(Mono),
        Some(new Device(terminal, () => restores += 1)),
        _ => fail("unexpected summary")
      )(poll)

    def check(): Unit =
      val text = output.toString(UTF_8)
      assert(restores == 1)
      assert(scala.util.Try(terminal.getAttributes).isFailure)
      assert(text.startsWith("\u001b[?1049h") && text.endsWith("\u001b[?1049l"))
      assert(!text.contains("\u001b[0m"))
  end Fixture

  "JT.inspect R2 JT.exit R4 keys select and inspect a task before quitting" in {
    val fixture = new Fixture("j\rq")
    fixture.run(None).map { end =>
      assert(end.selected.key == "test" && end.panel == Panel.Details)
      assert(fixture.output.toString(UTF_8).contains("Task test"))
      fixture.check()
    }
  }

  "JT.exit R4 Ctrl-C and end of input quit before polling" in
    Kyo.foreachDiscard(Vector("\u0003", "\u0004", "")) { keys =>
      val fixture = new Fixture(keys)
      fixture.run(fail("unexpected poll")).map { end =>
        assert(end.entries == board.entries)
        fixture.check()
      }
    }

  "JT.exit R4 restore after an exceptional poll" in {
    val fixture = new Fixture("x")
    Abort.run[Throwable](fixture.run(Sync.defer(throw new IllegalStateException("broken")))).map {
      result =>
        assert(!result.isSuccess)
        fixture.check()
    }
  }

  "JT.exit R4 interruption waits for terminal release" in Scope.run {
    val fixture = new Fixture("x")
    for
      entered <- Fiber.Promise.init[Unit, Any]
      running <- Fiber.init(fixture.run(entered.completeUnitDiscard.andThen(Async.never)))
      _ <- entered.get
      _ = assert(!fixture.terminal.getAttributes.getLocalFlag(Attributes.LocalFlag.ISIG))
      _ <- running.interruptAwait
    yield fixture.check()
  }

  "JA.watch R6 arrow sequences change only the two selected rows" in {
    val fixture = new Fixture("\u001b[Bq")
    fixture.run(None).map { end =>
      val text = fixture.output.toString(UTF_8)
      assert(end.selected.key == "test")
      assert(text.sliding(4).count(_ == "\u001b[2J") == 1)
      assert(text.sliding(5).count(_ == "Build") == 1)
      assert(text.contains("\u001b[3;1H\u001b[2K> [queued] test"))
      fixture.check()
    }
  }

  "JA.focus R8 Tab and reverse Tab match the headless interpreter" in {
    import moonrockz.lander.tui.app.{Action, App, Id, Kit, View as Ui}
    val fixture = new Fixture("\t\u001b[Z\r")
    val program = App[String, String](
      "idle",
      (_, m) => Action.Exit(m),
      _ =>
        Ui.row(
          Kit.button(Id("first"), "First", "first"),
          Kit.button(Id("second"), "Second", "second")
        ),
      _ => true,
      _ => View.empty
    )
    drive(
      program,
      Interactive(Mono),
      Some(new Device(fixture.terminal, () => ())),
      _ => fail("summary")
    )(fail("unexpected poll")).map { end =>
      assert(end == "first")
      assert(fixture.output.toString(UTF_8).contains("> [ Second ]"))
    }
  }
  "JW.act R21 decode navigation and consume an unsupported sequence as one key" in {
    import moonrockz.lander.tui.app.{Action, App, Control, Key, View as Ui}
    val fixture =
      new Fixture(
        "\u001b[H\u001bOF\u001b[5~\u001b[6~\u001b[3~\u001b[1;5C\u001b[20~\u001b[20;2~\u001bO20~z\u001b[4~\u0015\u0003"
      )
    val program = App[Vector[Key], Key](
      Vector.empty,
      (keys, key) => Action.Continue(keys :+ key),
      _ => Ui.text("keys"),
      _ => true,
      _ => View.empty,
      (_, key) => Some(key)
    )
    drive(
      program,
      Interactive(Mono),
      Some(new Device(fixture.terminal, () => ())),
      _ => fail("summary")
    )(
      fail("poll")
    ).map { keys =>
      assert(
        keys == Vector(
          Key.Home,
          Key.End,
          Key.PageUp,
          Key.PageDown,
          Key.Delete,
          Key.F9,
          Key.Text('z'),
          Key.End,
          Key.Ctrl(Control.U)
        )
      )
    }
  }

  "JLayout.unicode R31 decode printable BMP keys and drop combining, bidi, format and non-BMP input" in {
    import moonrockz.lander.tui.app.{Action, App, Key, View as Ui}
    val input =
      "é東\u0301\u202e\u2028\u200b\u200d\ufeff\ufe0f🚀한\u0003"
    val fixture = new Fixture(input)
    val program = App[Vector[Key], Key](
      Vector.empty,
      (keys, key) => Action.Continue(keys :+ key),
      _ => Ui.text("keys"),
      _ => true,
      _ => View.empty,
      (_, key) => Some(key)
    )
    drive(
      program,
      Interactive(Mono),
      Some(new Device(fixture.terminal, () => ())),
      _ => fail("summary")
    )(fail("poll")).map { keys =>
      assert(keys == Vector(Key.Text('é'), Key.Text('東'), Key.Text('한')))
    }
  }
end TuiTest
