package moonrockz.lander.tui

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import kyo.*
import kyo.test.*
import org.jline.terminal.{Attributes, Size}
import org.jline.terminal.impl.DumbTerminal
import org.jline.utils.NonBlocking
import scala.compiletime.testing.typeChecks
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
    import moonrockz.lander.tui.app.{Action, App, ChordKey, Control, Key, View as Ui}
    val fixture =
      new Fixture(
        "\u001b[H\u001bOF\u001b[5~\u001b[6~\u001b[3~\u001b[1;5C\u001b[20~\u001b[20;2~\u001bO20~z\u001b[999~\u001b[4~\u0015\u0003"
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
          Key.ctrl(ChordKey.Right),
          Key.F9,
          Key.shift(ChordKey.F9),
          Key.Text('z'),
          Key.End,
          Key.Ctrl(Control.U)
        )
      )
    }
  }

  "JLayout.unicode R31 JInteract.keys R37 decode printable BMP and non-BMP keys while dropping hazards" in {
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
      val rocket = Key.text("🚀").getOrElse(fail("rocket"))
      assert(keys == Vector(Key.Text('é'), Key.Text('東'), rocket, Key.Text('한')))
    }
  }

  "JInteract.workspace R42 MouseTracking.All coalesces 100 motion events, routes clicks/paste and tears down LIFO" in {
    import moonrockz.lander.tui.app.{Action, App, Id, Input, Kit}
    val motionFlood = (1 to 100).map(i => s"\u001b[<35;${(i % 40) + 1};3M").mkString
    // Click "Open" button at (col=2, row=0 -> 1-based 3;1), paste "東京🚀\n" into input, flood 100 moves, Ctrl+C
    val seq =
      "\u001b[<0;3;1M\u001b[<0;3;1m" + "\u001b[200~東京🚀\n\u001b[201~" + motionFlood + "\u0003"
    val fixture = new Fixture(seq)
    enum St:
      case Closed
      case Editing(draft: Input)
    enum Msg:
      case Open
      case Edit(draft: Input)
      case Done
    val program = App[St, Msg](
      St.Closed,
      (s, m) =>
        m match
          case Msg.Open => Action.Continue(St.Editing(Input("")))
          case Msg.Edit(d) => Action.Continue(St.Editing(d))
          case Msg.Done => Action.Exit(s)
      ,
      {
        case St.Closed => Kit.button(Id("open"), "Open", Msg.Open)
        case St.Editing(d) => Kit.input(Id("draft"), d)(Msg.Edit.apply, _ => Msg.Done, Msg.Done)
      },
      _ => true,
      _ => View.empty
    )
    var restores = 0
    drive(
      program,
      Interactive(Mono),
      Some(new Device(fixture.terminal, () => restores += 1)),
      _ => fail("summary"),
      MouseTracking.All
    )(fail("poll")).map { end =>
      val out = fixture.output.toString(UTF_8)
      assert(end == St.Editing(Input("東京🚀")))
      assert(restores == 1)
      assert(
        out.startsWith(
          "\u001b[?1049h\u001b[?2004h\u001b[?1000h\u001b[?1002h\u001b[?1003h\u001b[?1006h"
        )
      )
      assert(
        out.endsWith(
          "\u001b[?1006l\u001b[?1003l\u001b[?1002l\u001b[?1000l\u001b[?2004l\u001b[?1049l"
        )
      )
    }
  }

  "JInteract.workspace R42 MouseTracking.Buttons enables/disables button tracking without any-event motion" in {
    import moonrockz.lander.tui.app.{Action, App, View as Ui}
    val fixture = new Fixture("\u0003")
    val program = App[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ => Ui.text("ok"),
      _ => true,
      _ => View.empty
    )
    var restores = 0
    drive(
      program,
      Interactive(Mono),
      Some(new Device(fixture.terminal, () => restores += 1)),
      _ => fail("summary"),
      MouseTracking.Buttons
    )(fail("poll")).map { _ =>
      val out = fixture.output.toString(UTF_8)
      assert(restores == 1)
      assert(out.startsWith("\u001b[?1049h\u001b[?2004h\u001b[?1000h\u001b[?1002h\u001b[?1006h"))
      assert(!out.contains("\u001b[?1003h") && !out.contains("\u001b[?1003l"))
      assert(out.endsWith("\u001b[?1006l\u001b[?1002l\u001b[?1000l\u001b[?2004l\u001b[?1049l"))
    }
  }

  "JInteract.workspace R42 MouseTracking.All tears down LIFO on exception and fiber interruption" in {
    import moonrockz.lander.tui.app.{Action, App, View as Ui}
    val program = App[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ => Ui.text("ok"),
      _ => false,
      _ => View.empty
    )
    val exFixture = new Fixture("x")
    var exRestores = 0
    val onException = Abort
      .run[Throwable](
        drive(
          program,
          Interactive(Mono),
          Some(new Device(exFixture.terminal, () => exRestores += 1)),
          _ => fail("summary"),
          MouseTracking.All
        )(Sync.defer(throw new IllegalStateException("boom")))
      )
      .map { res =>
        val out = exFixture.output.toString(UTF_8)
        assert(!res.isSuccess && exRestores == 1)
        assert(
          out.endsWith(
            "\u001b[?1006l\u001b[?1003l\u001b[?1002l\u001b[?1000l\u001b[?2004l\u001b[?1049l"
          )
        )
      }
    val intFixture = new Fixture("x")
    var intRestores = 0
    val onInterrupt = Scope.run {
      for
        entered <- Fiber.Promise.init[Unit, Any]
        running <- Fiber.init(
          drive(
            program,
            Interactive(Mono),
            Some(new Device(intFixture.terminal, () => intRestores += 1)),
            _ => fail("summary"),
            MouseTracking.All
          )(entered.completeUnitDiscard.andThen(Async.never))
        )
        _ <- entered.get
        _ <- running.interruptAwait
      yield
        val out = intFixture.output.toString(UTF_8)
        assert(intRestores == 1)
        assert(
          out.endsWith(
            "\u001b[?1006l\u001b[?1003l\u001b[?1002l\u001b[?1000l\u001b[?2004l\u001b[?1049l"
          )
        )
    }
    onException.andThen(onInterrupt)
  }

  "JInteract.workspace R42 failed enter through Tui.drive emits zero disable sequences and close is idempotent" in {
    import moonrockz.lander.tui.app.{Action, App, View as Ui}
    val out = new ByteArrayOutputStream()
    val input = NonBlocking.nonBlockingPumpInputStream(1)
    val failingTerminal = new DumbTerminal(input, out):
      override def enterRawMode(): Attributes = throw new IllegalStateException("raw mode denied")
    var restores = 0
    val program = App[Unit, Unit](
      (),
      (_, _) => Action.Continue(()),
      _ => Ui.text("ok"),
      _ => true,
      _ => View.empty
    )
    Abort
      .run[Throwable](
        drive(
          program,
          Interactive(Mono),
          Some(new Device(failingTerminal, () => restores += 1)),
          _ => fail("summary"),
          MouseTracking.All
        )(fail("poll"))
      )
      .map { result =>
        assert(!result.isSuccess)
        assert(restores == 1)
        assert(out.toString(UTF_8).isEmpty)

        // Direct Screen.close idempotence & opaque ModeFrames type safety
        val out2 = new ByteArrayOutputStream()
        val term2 = new DumbTerminal(NonBlocking.nonBlockingPumpInputStream(1), out2):
          override def enterRawMode(): Attributes = throw new IllegalStateException("denied")
        var restores2 = 0
        val screen = new Screen(new Device(term2, () => restores2 += 1), Mono, MouseTracking.All)
        assert(screen.state == ScreenState.Acquired)
        assert(scala.util.Try(screen.enter()).isFailure)
        assert(screen.state == ScreenState.Acquired)
        screen.close()
        screen.close()
        assert(screen.state == ScreenState.Closed)
        assert(restores2 == 1 && out2.toString(UTF_8).isEmpty)
        assert(!typeChecks("""val e: Tui.Screen.ModeFrames.EnableModes = "raw""""))
        assert(!typeChecks("""val d: Tui.Screen.ModeFrames.DisableModes = "raw""""))
      }
  }

  "JInteract.workspace R42 open input stream with no buffered characters never blocks background polling or mouse motion" in {
    import moonrockz.lander.tui.app.{Action, App, Id, Key, Kit}
    val out = new ByteArrayOutputStream()
    val pump = NonBlocking.nonBlockingPumpInputStream(1024)
    val terminal = new DumbTerminal(pump, out)
    terminal.setSize(new Size(40, 8))
    var restores = 0
    var polls = 0

    enum Msg:
      case Tick
      case Quit

    final case class State(ticks: Int = 0)

    val program = App[State, Msg](
      State(),
      (s, m) =>
        m match
          case Msg.Tick =>
            val next = s.copy(ticks = s.ticks + 1)
            if next.ticks >= 4 then Action.Exit(next) else Action.Continue(next)
          case Msg.Quit => Action.Exit(s)
      ,
      s => Kit.button(Id("btn"), s"Ticks: ${s.ticks}", Msg.Quit),
      s => s.ticks >= 4,
      _ => View.empty,
      (_, k) => Option.when(k == Key.Text('q'))(Msg.Quit)
    )

    Sync.acquireReleaseWith(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close())) { writer =>
      drive(
        program,
        Interactive(Mono),
        Some(new Device(terminal, () => restores += 1)),
        _ => fail("summary"),
        MouseTracking.All
      )(Sync.defer {
        polls += 1
        if polls == 2 then
          // Write a single mouse Move while keeping the input stream OPEN with no trailing byte.
          writer.write("\u001b[<35;3;1M".getBytes(UTF_8))
          writer.flush()
        Some(Msg.Tick)
      }).map { end =>
        assert(end.ticks == 4)
        assert(polls == 4)
        assert(restores == 1)
        assert(out.toString(UTF_8).contains("Ticks: 3"))
      }
    }
  }

  "JInteract.paste R38 R42 oversized paste over maxPasteDrainChars retains framing through Tui.drive without firing quit" in {
    import moonrockz.lander.tui.app.{Action, App, Id, Input, Key, Kit}
    val over = "a" * TerminalInput.maxPasteDrainChars
    val seq = s"\u001b[200~${over}q\u001b[201~x\u0003"
    val fixture = new Fixture(seq)
    enum Msg:
      case Edit(draft: Input)
      case Quit
    val program = App[(Input, Boolean), Msg](
      (Input(""), false),
      (s, m) =>
        m match
          case Msg.Edit(d) => Action.Continue((d, s._2))
          case Msg.Quit => Action.Exit((s._1, true))
      ,
      s => Kit.input(Id("draft"), s._1)(Msg.Edit.apply, _ => Msg.Quit, Msg.Quit),
      _ => true,
      _ => View.empty,
      (_, k) => Option.when(k == Key.Text('q'))(Msg.Quit)
    )
    drive(
      program,
      Interactive(Mono),
      Some(new Device(fixture.terminal, () => ())),
      _ => fail("summary"),
      MouseTracking.All
    )(fail("poll")).map { case (draft, quitTriggered) =>
      assert(!quitTriggered)
      assert(draft.text.length == TerminalInput.maxPasteChars + 1)
      assert(draft.text.endsWith("ax"))
    }
  }

  "JKit.settings R47 idle-initial animating app ticks interactively and terminates immediately in Plain, Silent and non-TTY Auto" in {
    import moonrockz.lander.tui.app.{
      Action,
      App,
      Key,
      Kit,
      PositiveTicks,
      SpinnerFrame,
      ToastLifetime,
      ToastStack,
      View as Ui
    }
    enum Phase:
      case Idle
      case Spinning(frame: SpinnerFrame, left: PositiveTicks)

    final case class AnimState(
        phase: Phase = Phase.Idle,
        toasts: ToastStack = ToastStack.empty(),
        completed: Int = 0
    ):
      def animating: Boolean = phase != Phase.Idle || toasts.hasExpiring

    enum AnimMsg:
      case Start, Tick, Quit

    val program = App[AnimState, AnimMsg](
      AnimState(),
      (s, m) =>
        m match
          case AnimMsg.Start =>
            val (ts, _) = s.toasts.push(
              Severity.Info,
              "Running",
              "",
              ToastLifetime.Expires(PositiveTicks.parse(2).getOrElse(PositiveTicks.one))
            )
            Action.Continue(
              s.copy(
                phase = Phase
                  .Spinning(SpinnerFrame.zero, PositiveTicks.parse(2).getOrElse(PositiveTicks.one)),
                toasts = ts
              )
            )
          case AnimMsg.Tick =>
            val nextToasts = s.toasts.tick
            s.phase match
              case Phase.Idle => Action.Continue(s.copy(toasts = nextToasts))
              case Phase.Spinning(frame, rem) =>
                rem.decrement match
                  case Some(left) =>
                    Action.Continue(
                      s.copy(phase = Phase.Spinning(frame.next, left), toasts = nextToasts)
                    )
                  case None =>
                    Action.Continue(
                      s.copy(phase = Phase.Idle, toasts = nextToasts, completed = s.completed + 1)
                    )
          case AnimMsg.Quit => Action.Exit(s)
      ,
      s =>
        val line = s.phase match
          case Phase.Idle => Ui.text(s"Done: ${s.completed}")
          case Phase.Spinning(frame, _) => Kit.spinner(frame, "Working")
        line.withToasts(s.toasts)
      ,
      s => !s.animating,
      s => View.line(s"Summary completed=${s.completed}"),
      (_, k) =>
        k match
          case Key.Text('s') => Some(AnimMsg.Start)
          case Key.Text('q') => Some(AnimMsg.Quit)
          case _ => None
    )

    // 1. Plain terminates immediately without polling
    var plainSummaries = Vector.empty[String]
    val checkPlain =
      drive(program, Plain, fail("acquire"), v => plainSummaries = plainSummaries :+ v.text)(
        fail("unexpected poll")
      ).map { end =>
        assert(end.completed == 0 && plainSummaries == Vector("Summary completed=0"))
      }

    // 2. Silent (--machine) terminates immediately with zero output and zero polling
    val checkSilent = drive(program, Silent, fail("acquire"), _ => fail("unexpected summary"))(
      fail("unexpected poll")
    ).map(end => assert(end.completed == 0))

    // 3. Non-TTY Interactive (acquire = None) falls back to batch and terminates immediately
    var nonTtySummaries = Vector.empty[String]
    val checkNonTty = drive(
      program,
      Interactive(Mono),
      None,
      v => nonTtySummaries = nonTtySummaries :+ v.text,
      MouseTracking.All
    )(fail("unexpected poll")).map { end =>
      assert(end.completed == 0 && nonTtySummaries == Vector("Summary completed=0"))
    }

    // 4. Interactive DumbTerminal starts idle, receives 's', polls Tick until animation & toast complete, then quits on 'q'
    val checkInteractive = Sync
      .defer {
        val out = new ByteArrayOutputStream()
        val pump = NonBlocking.nonBlockingPumpInputStream(256)
        val terminal = new DumbTerminal(pump, out)
        terminal.setSize(new Size(40, 8))
        (out, pump, terminal)
      }
      .flatMap { case (out, pump, terminal) =>
        var restores = 0
        var ticksDelivered = 0
        Sync.acquireReleaseWith(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close())) {
          writer =>
            writer.write("s".getBytes(UTF_8))
            writer.flush()
            drive(
              program,
              Interactive(Mono),
              Some(new Device(terminal, () => restores += 1)),
              _ => fail("summary"),
              MouseTracking.All
            )(Sync.defer {
              ticksDelivered += 1
              if ticksDelivered == 2 then
                writer.write("q".getBytes(UTF_8))
                writer.flush()
              Some(AnimMsg.Tick)
            }).map { end =>
              assert(end.completed == 1 && !end.animating && end.toasts.isEmpty)
              assert(ticksDelivered == 2 && restores == 1)
              assert(out.toString(UTF_8).contains("Done: 1"))
            }
        }
      }

    checkPlain.andThen(checkSilent).andThen(checkNonTty).andThen(checkInteractive)
  }

  "JEdit.clipboard R51 Action.Copy emits OSC 52 before quit/interrupt teardown in Interactive and never in Plain or Silent" in {
    import moonrockz.lander.tui.app.{View as Ui, *}
    enum Msg:
      case Copy, Quit

    val payload = ClipboardText.fromRaw("東京 🚀\nline 2")
    val expectedFrame = Osc52.encodeCopy(ClipboardWrite(payload, ClipboardTarget.System)).raw
    val program = App[Int, Msg](
      0,
      (s, m) =>
        m match
          case Msg.Copy => Action.Copy(s + 1, payload, ClipboardTarget.System)
          case Msg.Quit => Action.Exit(s)
      ,
      s => Ui.text(s"Copies: $s"),
      s => s >= 1,
      s => View.line(s"Summary copies=$s"),
      (_, k) =>
        k match
          case Key.Text('c') => Some(Msg.Copy)
          case Key.Text('q') => Some(Msg.Quit)
          case _ => None
    )

    // 1. Plain & Silent emit ZERO OSC 52 bytes even when poll triggers Action.Copy
    var plainOut = ""
    val checkPlain =
      drive(program, Plain, fail("acquire"), v => plainOut = v.text)(Some(Msg.Copy)).map { end =>
        assert(end == 1 && plainOut == "Summary copies=1" && !plainOut.contains("\u001b]52;"))
      }
    val checkSilent =
      drive(program, Silent, fail("acquire"), _ => fail("silent summary"))(Some(Msg.Copy)).map {
        end =>
          assert(end == 1)
      }

    // 2. Interactive: [c, q] and [c, Ctrl+C] both flush OSC 52 BEFORE teardown disable sequences
    def runInteractive(keys: String) =
      Sync
        .defer {
          val out = new ByteArrayOutputStream()
          val pump = NonBlocking.nonBlockingPumpInputStream(64)
          val terminal = new DumbTerminal(pump, out)
          terminal.setSize(new Size(40, 6))
          (out, pump, terminal)
        }
        .flatMap { case (out, pump, terminal) =>
          var restores = 0
          Sync.acquireReleaseWith(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close())) {
            writer =>
              writer.write(keys.getBytes(UTF_8))
              writer.flush()
              drive(
                program,
                Interactive(Mono),
                Some(new Device(terminal, () => restores += 1)),
                _ => fail("summary"),
                MouseTracking.All
              )(None).map { end =>
                val rendered = out.toString(UTF_8)
                val oscIdx = rendered.indexOf(expectedFrame)
                val tearIdx = rendered.indexOf(Screen.disableSequences(MouseTracking.All).raw)
                assert(end == 1 && restores == 1)
                assert(oscIdx >= 0 && tearIdx > oscIdx, s"oscIdx=$oscIdx tearIdx=$tearIdx")
              }
          }
        }

    // 3. Screen.writeOsc52 is a no-op outside ScreenState.Entered (before enter and after close)
    val checkGuard = Sync.defer {
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(16)
      val terminal = new DumbTerminal(pump, out)
      val screen = new Screen(new Device(terminal, () => ()), Mono, MouseTracking.Off)
      val oscFrame = Osc52.encodeCopy(ClipboardWrite(payload, ClipboardTarget.System))
      screen.writeOsc52(oscFrame)
      assert(out.size() == 0, "writeOsc52 must be a no-op in ScreenState.Acquired")
      screen.close()
      screen.writeOsc52(oscFrame)
      assert(out.size() == 0, "writeOsc52 must be a no-op in ScreenState.Closed")
      succeed
    }

    checkPlain
      .andThen(checkSilent)
      .andThen(checkGuard)
      .andThen(runInteractive("cq"))
      .andThen(runInteractive("c\u0003"))
  }

  "JScale.diff R55 Screen.drawCells frames Repaint and multi-patch with DEC 2026, omits it for 1 patch, orders BCE reset and saves wire bytes" in {
    import moonrockz.lander.tui.app.{CellDamage, CellSpanPatch, Snapshot, TailErase}

    def captureDraw(palette: Palette)(fn: Screen => Unit): String =
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(16)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(101, 10))
      val screen = new Screen(new Device(terminal, () => ()), palette, MouseTracking.Off)
      try fn(screen)
      finally screen.close()
      out.toString(UTF_8)

    val size = Viewport(Columns(100), Rows(4))
    val baseLine = Line.styled("a" * 50, Style.bold.fg(Ink.Cyan)) ++ Line.styled(
      "b" * 50,
      Style.default.fg(Ink.Green)
    )
    val editedLine =
      Line.styled("a" * 49 + "X", Style.bold.fg(Ink.Cyan)) ++ Line.styled(
        "b" * 50,
        Style.default.fg(Ink.Green)
      )
    val snap1 = Snapshot(size, View(Vector(baseLine, Line.plain("row1"))))
    val snap2 = Snapshot(size, View(Vector(editedLine, Line.plain("row1"))))
    val snap3 = Snapshot(size, View(Vector(editedLine, Line.plain("row2"))))

    // 1. Repaint wraps in DEC Mode 2026
    val repaintOut = captureDraw(Colorful)(_.drawCells(snap1.diffCells(None)))
    assert(repaintOut.startsWith("\u001b[?2026h\u001b[2J"))
    assert(repaintOut.endsWith("\u001b[?2026l"))

    // 2. Empty patches emit zero bytes
    val emptyOut = captureDraw(Colorful)(_.drawCells(snap1.diffCells(Some(snap1))))
    assert(emptyOut.isEmpty)

    // 3. Single-patch edit omits DEC Mode 2026 and emits strictly fewer bytes than whole-row Screen.draw
    val singleDamage = snap2.diffCells(Some(snap1))
    val singleCellOut = captureDraw(Colorful)(_.drawCells(singleDamage))
    val wholeRowOut = captureDraw(Colorful)(_.draw(snap2.diff(Some(snap1))))
    assert(!singleCellOut.contains("\u001b[?2026h") && !singleCellOut.contains("\u001b[?2026l"))
    assert(
      singleCellOut.length < wholeRowOut.length,
      s"cell=${singleCellOut.length} row=${wholeRowOut.length}"
    )

    // 4. Multi-patch update wraps in DEC Mode 2026
    val multiDamage = snap3.diffCells(Some(snap1))
    val multiOut = captureDraw(Colorful)(_.drawCells(multiDamage))
    assert(multiOut.startsWith("\u001b[?2026h") && multiOut.endsWith("\u001b[?2026l"))

    // 5. BCE safety: ClearToEol always emits \u001b[0m before \u001b[K
    val bcePatch = CellDamage.Patches(
      Vector(
        CellSpanPatch(
          Rows(0),
          Columns(0),
          Vector(
            TextRun(PrintableCells.sanitize("hi"), Tone.Normal, Some(Style.default.bg(Ink.Blue)))
          ),
          TailErase.ClearToEol
        )
      )
    )
    val bceOut = captureDraw(Colorful)(_.drawCells(bcePatch))
    val resetIdx = bceOut.indexOf("\u001b[0m")
    val eraseIdx = bceOut.indexOf("\u001b[K")
    assert(resetIdx >= 0 && eraseIdx == resetIdx + 4, s"bceOut=${bceOut.replace("\u001b", "ESC")}")
    succeed
  }

  "JScale.events R56 TickInterval checks bounds and cannot be exchanged with raw Duration" in {
    assert(TickInterval.parse(Duration.Zero).isEmpty)
    assert(TickInterval.parse((-5).millis).isEmpty)
    assert(TickInterval.parse(Duration.Infinity).isEmpty)
    assert(TickInterval.parse(1.millis).map(_.duration).contains(1.millis))
    assert(TickInterval.parse(50.millis).map(_.duration).contains(50.millis))
    assert(!typeChecks("""val bad: TickInterval = 50.millis"""))
    succeed
  }

  "JScale.events R56 Tui.runEventDriven Plain and Silent check finished before reading channel and exit cleanly on close" in {
    import moonrockz.lander.tui.app.{Action, App, View as Ui}

    // 1. Idle-initial app with OPEN empty channel exits immediately without blocking
    val idleApp = App[Int, Int](
      0,
      (s, m) => Action.Continue(s + m),
      s => Ui.text(s"v=$s"),
      _ => true,
      s => View.line(s"Idle=$s")
    )
    val checkIdle = Scope.run {
      for
        ch <- Channel.init[Int](4)
        plainSummary = Vector.newBuilder[String]
        p <- driveEventDriven(idleApp, ch, Plain, fail("acquire"), v => plainSummary += v.text)
        s <- driveEventDriven(idleApp, ch, Silent, fail("acquire"), _ => fail("silent"))
        n <- driveEventDriven(
          idleApp,
          ch,
          Interactive(Mono),
          None,
          v => plainSummary += v.text
        )
      yield
        assert(p == 0 && s == 0 && n == 0)
        assert(plainSummary.result() == Vector("Idle=0", "Idle=0"))
    }

    // 2. Unfinished app drains FIFO messages and finishes cleanly when channel closes
    val checkClose = Scope.run {
      val seenThree = new java.util.concurrent.CountDownLatch(1)
      val streamingApp = App[Vector[Int], Int](
        Vector.empty,
        (s, m) =>
          val next = s :+ m
          if next.size == 3 then seenThree.countDown()
          Action.Continue(next)
        ,
        s => Ui.text(s"n=${s.size}"),
        _ => false,
        s => View.line(s"Sum=${s.sum}")
      )
      for
        ch <- Channel.init[Int](8)
        summaries = Vector.newBuilder[String]
        running <- Fiber.init(
          driveEventDriven(streamingApp, ch, Plain, fail("acquire"), v => summaries += v.text)
        )
        _ <- ch.put(10)
        _ <- ch.put(20)
        _ <- ch.put(30)
        _ <- Sync.defer {
          val _ = seenThree.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        _ <- ch.close
        end <- running.get
      yield
        assert(end == Vector(10, 20, 30))
        assert(summaries.result() == Vector("Sum=60"))
      end for
    }

    checkIdle.andThen(checkClose)
  }

  "JScale.events R56 Tui.runEventDriven delivers concurrent bursts with zero drops, strict FIFO, batched views, zero idle redraws and WINCH wake" in {
    import moonrockz.lander.tui.app.{Action, App, Key, View as Ui}
    import org.jline.terminal.Terminal

    // Part A: Concurrent 500-message + interleaved keystrokes zero-drop FIFO stress test
    val stressCheck = Scope.run {
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(1024)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(60, 8))
      var restores = 0
      val total = 500

      enum Ev:
        case Num(n: Int)
        case KeyHit(c: Char)
        case Quit

      final case class St(nums: Vector[Int] = Vector.empty, keys: String = "")

      val program = App[St, Ev](
        St(),
        (s, m) =>
          m match
            case Ev.Num(n) => Action.Continue(s.copy(nums = s.nums :+ n))
            case Ev.KeyHit(c) => Action.Continue(s.copy(keys = s.keys + c))
            case Ev.Quit => Action.Exit(s)
        ,
        s => Ui.text(s"nums=${s.nums.size} keys=${s.keys}"),
        _ => false,
        _ => View.empty,
        (_, k) =>
          k match
            case Key.Text('q') => Some(Ev.Quit)
            case Key.Text(c) => Some(Ev.KeyHit(c))
            case _ => None
      )

      for
        ch <- Channel.init[Ev](64)
        writer <- Scope.acquireRelease(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close()))
        doneCount <- Fiber.Promise.init[Unit, Any]
        // Producer pushes 1..500 concurrently while typing keys into the terminal
        _ <- Fiber.init {
          Kyo
            .foreachDiscard(Vector.range(1, total + 1)) { i =>
              val keyStep: Unit < Sync =
                if i == 100 then Sync.defer { writer.write("a".getBytes(UTF_8)); writer.flush() }
                else if i == 250 then
                  Sync.defer { writer.write("b".getBytes(UTF_8)); writer.flush() }
                else if i == 400 then
                  Sync.defer { writer.write("c".getBytes(UTF_8)); writer.flush() }
                else Kyo.unit
              ch.put(Ev.Num(i)).andThen(keyStep)
            }
            .andThen(doneCount.completeUnitDiscard)
        }
        // Once all 500 are queued & channel closes, wait briefly then quit
        running <- Fiber.init(
          driveEventDriven(
            program,
            ch,
            Interactive(Mono),
            Some(new Device(terminal, () => restores += 1)),
            _ => fail("summary"),
            MouseTracking.All
          )
        )
        _ <- doneCount.get
        // Put sentinel message after 500 so Quit can only execute once 1..500 are strictly delivered
        _ <- ch.put(Ev.Quit)
        end <- running.get
      yield
        assert(end.nums == Vector.range(1, total + 1), s"got ${end.nums.size} items")
        assert(restores == 1)
      end for
    }

    // Part B: Zero idle redraws in OnDemand mode + immediate SIGWINCH wakeup + burst batching
    val idleAndWinchCheck = Scope.run {
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(1024)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(50, 8))
      var restores = 0
      val viewCalls = new java.util.concurrent.atomic.AtomicInteger(0)
      val initialDrawn = new java.util.concurrent.CountDownLatch(1)
      val secondDrawn = new java.util.concurrent.CountDownLatch(1)

      enum Msg:
        case Inc(n: Int)
        case Quit

      val program = App[Int, Msg](
        0,
        (s, m) =>
          m match
            case Msg.Inc(n) => Action.Continue(s + n)
            case Msg.Quit => Action.Exit(s)
        ,
        s =>
          val n = viewCalls.incrementAndGet()
          if n == 1 then initialDrawn.countDown()
          else if n == 2 then secondDrawn.countDown()
          Ui.text(s"Count=$s")
        ,
        _ => true,
        _ => View.empty,
        (_, k) => Option.when(k == Key.Text('q'))(Msg.Quit)
      )

      for
        ch <- Channel.init[Msg](512)
        writer <- Scope.acquireRelease(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close()))
        running <- Fiber.init(
          driveEventDriven(
            program,
            ch,
            Interactive(Colorful),
            Some(new Device(terminal, () => restores += 1)),
            _ => fail("summary"),
            MouseTracking.All,
            RedrawSchedule.OnDemand
          )
        )
        // Wait for initial paint, then 120ms idle -> strictly 1 initial view call, ZERO idle redraws!
        _ <- Sync.defer {
          val _ = initialDrawn.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        _ <- Async.sleep(120.millis)
        afterIdle = viewCalls.get()
        // Trigger SIGWINCH -> immediate resize redraw without polling delay
        _ <- Sync.defer {
          terminal.setSize(new Size(70, 12))
          terminal.raise(Terminal.Signal.WINCH)
          val _ = secondDrawn.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        afterWinch = viewCalls.get()
        // Close messages channel -> Interactive MUST stay open without spinning
        _ <- ch.close
        _ <- Async.sleep(60.millis)
        afterClose = viewCalls.get()
        // Quit cleanly via 'q'
        _ <- Sync.defer {
          writer.write("q".getBytes(UTF_8))
          writer.flush()
        }
        end <- running.get
      yield
        assert(end == 0)
        assert(afterIdle == 1, s"expected 1 initial view call while idle, got $afterIdle")
        assert(afterWinch == 2, s"expected 2 view calls after WINCH, got $afterWinch")
        assert(afterClose == 2, s"closing messages must not redraw or spin, got $afterClose")
        assert(restores == 1)
      end for
    }

    // Part C: Deterministic burst batching proof (256 messages drain into 1 app.view call)
    val burstCheck = Scope.run {
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(64)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(50, 8))
      val viewCalls = new java.util.concurrent.atomic.AtomicInteger(0)
      val gate = new java.util.concurrent.CountDownLatch(1)
      val entered = new java.util.concurrent.CountDownLatch(1)
      val burstDrawn = new java.util.concurrent.CountDownLatch(1)
      val batchSize = 256

      val program = App[Int, Int](
        0,
        (s, m) => if m < 0 then Action.Exit(s) else Action.Continue(s + m),
        s =>
          val call = viewCalls.incrementAndGet()
          if call == 1 then
            entered.countDown()
            val _ = gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
          else if s == batchSize then burstDrawn.countDown()
          Ui.text(s"Sum=$s")
        ,
        _ => true,
        _ => View.empty
      )

      for
        ch <- Channel.init[Int](batchSize + 1)
        _ <- Scope.acquireRelease(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close()))
        running <- Fiber.init(
          driveEventDriven(
            program,
            ch,
            Interactive(Mono),
            Some(new Device(terminal, () => ())),
            _ => fail("summary"),
            MouseTracking.Off
          )
        )
        _ <- Sync.defer(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // Queue all 256 messages and wait for msgFiber to drain them into wake before releasing view #1
        _ <- Kyo.foreachDiscard(Vector.fill(batchSize)(1))(ch.put)
        _ <-
          def waitDrained(attempts: Int): Unit < Async =
            if attempts <= 0 then Kyo.unit
            else
              Abort.run[Closed](ch.empty).flatMap {
                case Result.Success(true) => Async.sleep(50.millis)
                case Result.Success(false) =>
                  Async.sleep(5.millis).andThen(waitDrained(attempts - 1))
                case _ => Kyo.unit
              }
          waitDrained(100)
        _ <- Sync.defer {
          gate.countDown()
          val _ = burstDrawn.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        viewsAfterBurst = viewCalls.get()
        _ <- ch.put(-1)
        end <- running.get
      yield
        assert(end == batchSize, s"expected sum=$batchSize, got $end")
        assert(
          viewsAfterBurst == 2,
          s"expected 1 initial + 1 batched view call for 256 messages, got $viewsAfterBurst"
        )
      end for
    }

    stressCheck.andThen(idleAndWinchCheck).andThen(burstCheck)
  }

  "JScale.events R56 Tui.runEventDriven Periodic disarms on finished, flushes OSC 52 before teardown, and restores LIFO on interrupt" in {
    import moonrockz.lander.tui.app.{View as Ui, *}

    // 1. Periodic ticks while unfinished, disarms once finished, flushes OSC 52 before quit
    val periodicAndCopy = Scope.run {
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(256)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(50, 8))
      var restores = 0
      val clip = ClipboardText.fromRaw("hello event-driven")
      val expectedOsc = Osc52.encodeCopy(ClipboardWrite(clip, ClipboardTarget.System)).raw

      enum Msg:
        case Tick, Copy, Quit

      val reachedThree = new java.util.concurrent.CountDownLatch(1)

      val program = App[Int, Msg](
        0,
        (s, m) =>
          m match
            case Msg.Tick => Action.Continue(s + 1)
            case Msg.Copy => Action.Copy(s, clip, ClipboardTarget.System)
            case Msg.Quit => Action.Exit(s)
        ,
        s =>
          if s >= 3 then reachedThree.countDown()
          Ui.text(s"Ticks=$s")
        ,
        s => s >= 3,
        _ => View.empty,
        (_, k) =>
          k match
            case Key.Text('c') => Some(Msg.Copy)
            case Key.Text('q') => Some(Msg.Quit)
            case _ => None
      )

      val interval = TickInterval.parse(15.millis).get
      for
        ch <- Channel.init[Msg](16)
        writer <- Scope.acquireRelease(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close()))
        running <- Fiber.init(
          driveEventDriven(
            program,
            ch,
            Interactive(Mono),
            Some(new Device(terminal, () => restores += 1)),
            _ => fail("summary"),
            MouseTracking.All,
            RedrawSchedule.Periodic(interval, Msg.Tick)
          )
        )
        // Wait deterministically for 3 ticks, then observe an idle window proving Periodic disarmed
        _ <- Sync.defer {
          val _ = reachedThree.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        _ <- Async.sleep(80.millis)
        _ <- Sync.defer {
          writer.write("cq".getBytes(UTF_8))
          writer.flush()
        }
        end <- running.get
      yield
        val rendered = out.toString(UTF_8)
        val oscIdx = rendered.indexOf(expectedOsc)
        val tearIdx = rendered.indexOf(Screen.disableSequences(MouseTracking.All).raw)
        assert(end == 3, s"Periodic must stop at finished=3, got $end")
        assert(restores == 1)
        assert(oscIdx >= 0 && tearIdx > oscIdx, s"OSC 52 must flush before teardown")
      end for
    }

    // 2. Fiber interruption awaits background fibers, restores WINCH, emits LIFO disable & restores termios
    val interruptCheck = Scope.run {
      import org.jline.terminal.Terminal
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(64)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(40, 8))
      val prevWinchHits = new java.util.concurrent.atomic.AtomicInteger(0)
      val sentinelHandler: Terminal.SignalHandler = _ => prevWinchHits.incrementAndGet(): Unit
      val _ = terminal.handle(Terminal.Signal.WINCH, sentinelHandler)
      var restores = 0
      val entered = new java.util.concurrent.CountDownLatch(1)
      val program = App[Unit, Unit](
        (),
        (_, _) => Action.Continue(()),
        _ =>
          entered.countDown()
          Ui.text("running")
        ,
        _ => false,
        _ => View.empty
      )
      for
        ch <- Channel.init[Unit](4)
        _ <- Scope.acquireRelease(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close()))
        running <- Fiber.init(
          driveEventDriven(
            program,
            ch,
            Interactive(Mono),
            Some(new Device(terminal, () => restores += 1)),
            _ => fail("summary"),
            MouseTracking.All,
            RedrawSchedule.Periodic(TickInterval.parse(20.millis).get, ())
          )
        )
        _ <- Sync.defer {
          val _ = entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        _ <- running.interruptAwait
      yield
        val rendered = out.toString(UTF_8)
        // Verify WINCH was restored to our prior sentinel handler
        terminal.raise(Terminal.Signal.WINCH)
        assert(
          prevWinchHits.get() == 1,
          s"previous WINCH handler not restored: ${prevWinchHits.get()}"
        )
        assert(restores == 1, s"expected restores == 1 after interruptAwait, got $restores")
        assert(
          rendered.endsWith(
            "\u001b[?1006l\u001b[?1003l\u001b[?1002l\u001b[?1000l\u001b[?2004l\u001b[?1049l"
          )
        )
      end for
    }

    // 3. Interrupting while inputFiber is mid-bracketed-paste stops reader BEFORE Screen.close()
    val pasteInterruptCheck = Scope.run {
      val out = new ByteArrayOutputStream()
      val pump = NonBlocking.nonBlockingPumpInputStream(256)
      val terminal = new DumbTerminal(pump, out)
      terminal.setSize(new Size(40, 8))
      var restores = 0
      val entered = new java.util.concurrent.CountDownLatch(1)
      val program = App[Unit, Unit](
        (),
        (_, _) => Action.Continue(()),
        _ =>
          entered.countDown()
          Ui.text("paste-wait")
        ,
        _ => false,
        _ => View.empty
      )
      for
        ch <- Channel.init[Unit](4)
        writer <- Scope.acquireRelease(Sync.defer(pump.getOutputStream))(w => Sync.defer(w.close()))
        running <- Fiber.init(
          driveEventDriven(
            program,
            ch,
            Interactive(Mono),
            Some(new Device(terminal, () => restores += 1)),
            _ => fail("summary"),
            MouseTracking.All
          )
        )
        _ <- Sync.defer {
          val _ = entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
          // Begin an unterminated bracketed paste so inputFiber enters 200ms ReadWait.Paste
          writer.write("\u001b[200~partial".getBytes(UTF_8))
          writer.flush()
        }
        _ <- Async.sleep(25.millis)
        _ <- running.interruptAwait
      yield
        val rendered = out.toString(UTF_8)
        assert(restores == 1, s"expected restores == 1 after paste interrupt, got $restores")
        assert(
          rendered.endsWith(
            "\u001b[?1006l\u001b[?1003l\u001b[?1002l\u001b[?1000l\u001b[?2004l\u001b[?1049l"
          )
        )
      end for
    }

    periodicAndCopy.andThen(interruptCheck).andThen(pasteInterruptCheck)
  }
end TuiTest
