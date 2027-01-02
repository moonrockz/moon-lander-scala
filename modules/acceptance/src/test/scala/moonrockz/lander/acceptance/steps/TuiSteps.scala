package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import java.nio.charset.{Charset, StandardCharsets}
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class TuiSteps extends ScalaDsl with EN:
  private var result = Option.empty[Output]

  private def capture(args: Vector[String], console: Charset = StandardCharsets.UTF_8): Unit =
    result = Some(
      HelloProcess.inDirectory(dir =>
        HelloProcess(
          dir,
          args,
          env = Map("TERM" -> "xterm"),
          main = "moonrockz.lander.tui.demo.Toolchain",
          console = Some(console)
        )
      )
    )

  When("I capture the toolchain fixture with default output")(() => capture(Vector.empty))
  When("I capture the toolchain fixture with machine output")(() => capture(Vector("--machine")))

  Then("the fixture reports the resolved tools and failure once on stderr") { () =>
    val lines = Vector(
      "Toolchain resolution",
      "[done] java 25 (temurin)",
      "[done] scala 3.9.0 (coursier)",
      "[failed] sbt 2.1.2 (mise) - checksum mismatch"
    )
    assert(
      result.exists(r => r.status == 0 && r.out.isEmpty && r.err.linesIterator.toVector == lines),
      result
    )
  }
  Then("the fixture emits no UI output") { () =>
    assert(result.contains(Output(0, "", "")), result)
  }

  When("I capture the gallery with default output")(() => capture(Vector("--gallery")))
  When("I capture the gallery with plain output")(() =>
    capture(Vector("--gallery", "--theme", "midnight", "--plain"))
  )
  When("I capture the gallery with machine output")(() => capture(Vector("--gallery", "--machine")))
  Then("the gallery lists the examples and their keys once on stderr") { () =>
    val samples = moonrockz.lander.tui.demo.Gallery.Sample.values.toVector
    assert(
      result.exists { r =>
        val lines = r.err.linesIterator.toVector
        r.status == 0 && r.out.isEmpty && !r.err.contains('\u001b') &&
        lines.headOption.contains("Moon Lander component gallery") &&
        lines.tail.size == samples.size && lines.tail.zip(samples).forall { (line, sample) =>
          line.contains(sample.title) && line.contains(sample.api) && line.contains(sample.hint)
        }
      },
      result
    )
  }

  When("I print the example tree in plain mode")(() => capture(Vector("--tree", "--plain")))
  When("I print the example tree in plain mode to a stream without box characters")(() =>
    capture(Vector("--tree", "--plain"), StandardCharsets.US_ASCII)
  )
  When("I print the example tree with ASCII connectors")(() => capture(Vector("--tree", "--ascii")))
  When("I capture the example tree in machine mode")(() => capture(Vector("--tree", "--machine")))

  Then("stderr shows the package plan with target details and aligned branches") { () =>
    val expected = Vector(
      "server:package [linux, x64]",
      "└── server:compile [native, release]",
      "    ├── web:bundle",
      "    │   ├── web:compile [js, release]",
      "    │   ├── web:assets",
      "    │   └── project:version",
      "    └── server:sources"
    )
    assert(
      result.exists(r =>
        r.status == 0 && r.out.isEmpty && r.err.linesIterator.toVector == expected
      ),
      result
    )
  }
  Then("stderr shows the same plan with ASCII in place of each box character") { () =>
    val expected = Vector(
      "server:package [linux, x64]",
      "+-- server:compile [native, release]",
      "    +-- web:bundle",
      "    |   +-- web:compile [js, release]",
      "    |   +-- web:assets",
      "    |   +-- project:version",
      "    +-- server:sources"
    )
    assert(
      result.exists(r =>
        r.status == 0 && r.out.isEmpty && r.err.linesIterator.toVector == expected
      ),
      result
    )
  }
  Then("the plan uses only printable ASCII cells and line breaks") { () =>
    assert(
      result.exists { r =>
        val lines = r.err.linesIterator.toVector
        r.status == 0 && r.out.isEmpty && lines.size == 7 &&
        lines.forall(_.forall(c => c >= ' ' && c <= '~')) &&
        lines.contains("    |   \\-- project:version") && lines.last == "    \\-- server:sources"
      },
      result
    )
  }
  When("I capture the review workspace in plain mode")(() =>
    capture(Vector("--workspace", "--plain"))
  )
  When("I capture the review workspace in machine mode")(() =>
    capture(Vector("--workspace", "--machine"))
  )
  When("I capture the settings workspace with plain output")(() =>
    capture(Vector("--settings", "--plain"))
  )
  When("I capture the settings workspace with machine output")(() =>
    capture(Vector("--settings", "--machine"))
  )
  When("I capture the commit editor with plain output")(() =>
    capture(Vector("--commit", "--plain"))
  )
  When("I capture the commit editor with machine output")(() =>
    capture(Vector("--commit", "--machine"))
  )
  When("I capture the scale explorer with plain output")(() =>
    capture(Vector("--explorer", "--plain"))
  )
  When("I capture the scale explorer with machine output")(() =>
    capture(Vector("--explorer", "--machine"))
  )
  When("I capture the developer playground with plain output")(() =>
    capture(Vector("--playground", "--plain"))
  )
  When("I capture the developer playground with machine output")(() =>
    capture(Vector("--playground", "--machine"))
  )
  Then("stderr summarizes the simulated developer playground with zero escapes") { () =>
    assert(
      result.exists { r =>
        r.status == 0 && r.out.isEmpty && !r.err.contains('\u001b') &&
        r.err.contains("Moon Lander developer tooling playground (simulated)") &&
        r.err.contains("# moon-lander-tui-golden v1")
      },
      result
    )
  }
  Then("stderr summarizes the simulated scale explorer with zero escapes and zero native warnings") {
    () =>
      assert(
        result.exists { r =>
          r.status == 0 && r.out.isEmpty && !r.err.contains('\u001b') &&
          !r.err.contains("WARNING:") &&
          !r.err.contains("restricted method") &&
          r.err.contains("Moon Lander scale explorer (simulated)") &&
          r.err.contains("100000")
        },
        result
      )
  }
  Then("stderr summarizes the simulated commit draft with zero escapes") { () =>
    assert(
      result.exists { r =>
        r.status == 0 && r.out.isEmpty && !r.err.contains('\u001b') &&
        r.err.contains("Moon Lander commit draft (simulated)") &&
        r.err.contains("feat(tui):")
      },
      result
    )
  }
  Then("stderr summarizes the simulated settings with a masked token and zero escapes") { () =>
    assert(
      result.exists { r =>
        r.status == 0 && r.out.isEmpty && !r.err.contains('\u001b') &&
        r.err.contains("Moon Lander settings (simulated)") &&
        r.err.contains("Service: lander-worker") &&
        r.err.contains("(masked)") &&
        !r.err.contains("ml_live_9481")
      },
      result
    )
  }
  Then("the workspace summarizes the files on stderr without commands") { () =>
    assert(
      result.exists { r =>
        r.status == 0 && r.out.isEmpty && r.err.linesIterator.toVector ==
          Vector(
            "Simulated review",
            "M src/Config.scala",
            "M README.md",
            "M test/ConfigTest.scala",
            "M tasks.toml"
          )
      },
      result
    )
  }
end TuiSteps

final class WorkspaceSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{Columns, Rows, Viewport}
  import moonrockz.lander.tui.app.{Key, TestApp}
  import moonrockz.lander.tui.demo.Review

  private var screen = TestApp(Review.app, Viewport(Columns(86), Rows(20)))

  When("I filter the workspace and confirm the selected file from its preview") { () =>
    screen = "/readme"
      .foldLeft(screen)((app, c) => app.press(Key.Text(c)))
      .press(Key.Enter)
      .press(Key.Enter)
    assert(screen.focus.contains(Review.preview) && screen.text.contains("+Run the workspace"))
    val modal = screen.press(Key.Text(' ')).press(Key.Text('q'))
    assert(!modal.stopped && modal.text.contains("Stage README.md?"))
    assert(modal.press(Key.Escape).state.staged.isEmpty)
    screen = modal.resize(Viewport(Columns(26), Rows(8))).press(Key.Enter)
  }
  Then("the preview retains focus and only the matching file is staged") { () =>
    assert(screen.focus.contains(Review.preview))
    assert(screen.state.staged == Set(Review.File.Readme))
    assert(screen.press(Key.Text('q')).stopped)
  }
end WorkspaceSteps

final class TerminalAppSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{Columns, Rows, Viewport, View as Block}
  import moonrockz.lander.tui.app.*

  private enum Task:
    case Build, Test

  private val program = App[Vector[Task], Task](
    Vector.empty,
    (s, m) => Action.Continue(s :+ m),
    _ =>
      View.column(
        Kit.button(Id("build"), "Build", Task.Build),
        Kit.button(Id("test"), "Test", Task.Test)
      ),
    _ => true,
    _ => Block.empty
  )
  private var screen = TestApp(program, Viewport(Columns(60), Rows(10)))

  When("I focus the second task button and resize the screen") { () =>
    screen = screen.press(Key.Tab).resize(Viewport(Columns(15), Rows(3)))
  }
  Then("Enter runs only the second task action") { () =>
    assert(screen.text.contains("> [ Test ]"))
    assert(screen.press(Key.Enter).state == Vector(Task.Test))
  }
end TerminalAppSteps

final class GridSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{Columns, Rows, Viewport, View as Block}
  import moonrockz.lander.tui.app.*
  import View.Track.*

  final private case class Task(name: String, priority: String)
  private type Plan = Grid[Task, String]
  private val plan = Grid(Vector(Task("Build", "B"), Task("Test", "C")), (t: Task) => t.name)(
    Grid.Field[Task]("Task", _.name, Columns(8)),
    Grid
      .Field[Task]("Priority", _.priority, Columns(10))
      .editable((t, text) => Right(t.copy(priority = text)))
  ).freeze(Columns(1))

  private val app = App[Plan, Plan](
    plan,
    (_, next) => Action.Continue(next),
    state =>
      View.grid(Vector(Flex), Vector(Fixed(Rows(1)), Flex))(
        View.text("Plan"),
        Kit.grid(Id("tasks"), state)(identity, _ => state)
      ),
    _ => true,
    _ => Block.empty
  )
  private var screen = TestApp(app, Viewport(Columns(60), Rows(12)))

  When("I mark two tasks and sort their priorities") { () =>
    screen = screen
      .press(Key.Text(' '))
      .press(Key.Down)
      .press(Key.Text(' '))
      .press(Key.Right)
      .press(Key.Text('s'))
    assert(screen.state.rows.map(_.name) == Vector("Build", "Test"))
  }
  When("I edit the selected priority in a narrow dashboard") { () =>
    screen = screen
      .press(Key.Text('e'))
      .resize(Viewport(Columns(15), Rows(4)))
      .press(Key.Backspace)
      .press(Key.Text('A'))
      .press(Key.Enter)
  }
  Then("the selected task moves first and both marks remain") { () =>
    assert(screen.state.marked == Set("Build", "Test"))
    assert(screen.state.rows.head == Task("Test", "A"))
    assert(screen.text.linesIterator.drop(2).next().startsWith("* Test   [A"))
  }
end GridSteps

final class ThemeSteps extends ScalaDsl with EN:
  private var results = Vector.empty[Output]

  private def run(text: String, args: String*): Output =
    HelloProcess.inDirectory { dir =>
      val _ = java.nio.file.Files.writeString(dir.resolve("theme.toml"), text)
      HelloProcess(
        dir,
        Vector("--theme-file", "theme.toml") ++ args,
        env = Map("TERM" -> "xterm"),
        main = "moonrockz.lander.tui.demo.Toolchain",
        console = Some(StandardCharsets.UTF_8)
      )
    }

  When("I capture the table with a custom TOML theme") { () =>
    results = Vector(
      run(
        """[tui.table]
preset = "moonrockz"
padding = 0
separators = "every"
[tui.table.header]
foreground = "#00D7FF"
bold = true
""",
        "--table"
      )
    )
  }
  Then("the indexed report uses the requested frame without terminal escapes") { () =>
    val report = results.head
    assert(report.status == 0 && report.out.isEmpty && !report.err.contains(27.toChar), report)
    assert(
      report.err.startsWith("╭─┬") && report.err.contains("│2│sbt") &&
        report.err.contains("failed - checksum mismatch") && report.err.count(_ == '├') == 3,
      report
    )
  }
  When("I supply a hostile theme key and an unknown preset") { () =>
    val hostile = "[tui.table]\n\"\\u001b[2J\\n\" = true"
    val missing = "[tui.table]\npreset = \"absent\""
    results =
      Vector(run(hostile), run(missing), run(hostile, "--machine"), run(missing, "--machine"))
  }
  Then("the demo fails safely and machine mode stays silent") { () =>
    assert(results.forall(r => r.status == 2 && r.out.isEmpty), results)
    assert(
      results.take(2).forall(r => r.err.linesIterator.size == 1 && !r.err.contains(27.toChar)),
      results
    )
    assert(results.head.err.contains("?[2J?") && results(1).err.contains("preset"), results)
    assert(results.drop(2).forall(_.err.isEmpty), results)
  }
  When("I supply valid and malformed pane skins") { () =>
    val valid = """[tui.skin.cursor]
background = "#0000aa"
"""
    val bad = "[tui.skin.cursor]\nbold = 1"
    val hostile = "[tui.skin.\"\\u001b[2J\\n\"]\nbold = true"
    results = Vector(
      run(valid, "--panes", "--plain"),
      run(valid, "--panes", "--machine"),
      run(bad, "--panes"),
      run(hostile, "--panes"),
      run(bad, "--panes", "--machine")
    )
  }
  Then("the pane example accepts valid settings and rejects invalid settings safely") { () =>
    val summary = results.head
    assert(
      summary.status == 0 && summary.out.isEmpty && summary.err.contains("README.md") &&
        !summary.err.contains(27.toChar),
      results
    )
    assert(results(1) == Output(0, "", "") && results.last == Output(2, "", ""), results)
    assert(
      results
        .slice(2, 4)
        .forall(r =>
          r.status == 2 && r.out.isEmpty &&
            r.err.linesIterator.size == 1 && !r.err.contains(27.toChar)
        ),
      results
    )
  }
  When("I load a cursor skin alone and with a table preset") { () =>
    val cursor = "[tui.skin.cursor]\nforeground = \"red\"\n"
    val baseline = HelloProcess.inDirectory(dir =>
      HelloProcess(
        dir,
        Vector("--table", "--plain"),
        main = "moonrockz.lander.tui.demo.Toolchain",
        console = Some(StandardCharsets.UTF_8)
      )
    )
    results = Vector(
      baseline,
      run(cursor, "--table", "--plain"),
      run(cursor + "[tui.table]\npreset = \"basic\"", "--table", "--plain")
    )
  }
  Then("the cursor skin keeps the report defaults and an explicit table preset wins") { () =>
    assert(results.forall(r => r.status == 0 && r.out.isEmpty), results)
    assert(results.head.err.startsWith("╭") && results.head.err.contains("│ # │"), results)
    assert(results(1) == results.head, results)
    assert(results.last.err.startsWith("+") && !results.last.err.contains("| # |"), results)
  }
  When("I supply a theme at the byte limit and one byte over it") { () =>
    val exact = "[tui.skin]\nborders = \"basic\"\n#".padTo(1024 * 1024, 'a')
    val over = exact + "b"
    results = Vector(
      run(exact, "--panes", "--plain"),
      run(over, "--panes"),
      run(over, "--panes", "--machine")
    )
  }
  Then("the demo accepts the limit and rejects the extra byte before display") { () =>
    assert(results.head.status == 0 && results.head.err.contains("README.md"), results)
    assert(
      results(1).status == 2 && results(1).out.isEmpty && results(1).err.contains("1 MiB"),
      results
    )
    assert(results.last == Output(2, "", ""), results)
  }
end ThemeSteps

final class PaneSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{Columns, Rows, Viewport, Ink}
  import moonrockz.lander.tui.app.{Key, TestApp}
  import moonrockz.lander.tui.demo.Panes

  private var screen = TestApp(Panes.app, Viewport(Columns(82), Rows(15)))
  When("I mark a file in the second pane and open its details") { () =>
    screen = screen.press(Key.Tab).press(Key.Down).press(Key.Text(' '))
    assert(screen.text.contains(">+"))
  }
  Then("the dialog isolates the keyboard and returns to the marked file") { () =>
    val modal = screen.press(Key.Enter)
    assert(modal.text.contains("Inspect"))
    assert(
      modal.snapshot.frame.lines.exists(_.spans.exists(_.style.background.contains(Ink.White)))
    )
    val restored = modal
      .press(Key.Text(' '))
      .press(Key.Tab)
      .press(Key.Down)
      .press(Key.Text('q'))
      .press(Key.Escape)
    assert(
      !restored.stopped && restored.focus == screen.focus && restored.snapshot == screen.snapshot
    )
    assert(restored.resize(Viewport(Columns(24), Rows(6))).text.contains(">+"))
  }
  When("I use a menu to mark and inspect a file in the second pane") { () =>
    val start = screen.press(Key.Tab).press(Key.Down)
    val opened = start.press(Key.Text('m'))
    assert(opened.text.contains("[File]") && opened.text.contains("Inspect"))
    assert(opened.press(Key.Text('q')).press(Key.Escape).snapshot == start.snapshot)
    screen = opened.press(Key.Down).press(Key.Enter)
    assert(screen.text.contains(">+test.log"))
    val checked = screen.press(Key.F9)
    assert(checked.text.contains("[x] Mark"))
    val dialog = checked.press(Key.Enter)
    assert(dialog.text.contains("Inspect") && dialog.text.contains("test.log"))
    screen = dialog.press(Key.Escape)
    assert(screen.focus == start.focus)
  }
  Then("the menu returns to that pane with exactly one marked file") { () =>
    assert(screen.text.contains("/project: 0") && screen.text.contains("/artifacts: 1"))
    assert(screen.text.contains(">+test.log") && screen.press(Key.Text('q')).stopped)
  }
end PaneSteps

final class LayoutScrollSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{View as Block, *}
  import moonrockz.lander.tui.app.{View as Ui, *}
  import moonrockz.lander.tui.demo.Gallery

  private var unicodeFrame = Block.empty
  private var scrollLog = Vector.empty[Boolean]
  private var galleryChecks = Vector.empty[Boolean]

  When("I lay out a multilingual panel with wide CJK glyphs, accents, emoji and escapes") { () =>
    val view = Ui
      .vstack(gap = Rows(1))(
        Ui.paragraph(
          "東京基地 \u001b[2J Cafe\u0301 🚀 relay\nEstación Madrid ready",
          Wrap.Word,
          Tone.Normal
        ),
        Ui.line(Line.plain("東京基地 🚀 telemetry", Tone.Active), Overflow.Ellipsis())
      )
      .pad(Insets.symmetric(horizontal = Columns(1)))
      .border("東京 — Résumé")
    val app =
      App[Unit, Unit]((), (_, _) => Action.Continue(()), _ => view, _ => true, _ => Block.empty)
    unicodeFrame = TestApp(app, Viewport(Columns(24), Rows(9))).snapshot.frame
  }

  Then("control escapes are neutralized and every wrapped or bordered line fits display columns") {
    () =>
      assert(!unicodeFrame.text.contains('\u001b'), unicodeFrame.text)
      assert(unicodeFrame.text.contains("東京基地") && unicodeFrame.text.contains("🚀"))
      assert(unicodeFrame.text.contains("…"))
      assert(unicodeFrame.lines.size <= 9)
      assert(unicodeFrame.lines.forall(_.width.count <= 24))
  }

  When("I scroll a responsive multilingual dashboard across vertical and two-axis modes") { () =>
    final case class Model(scroll: ScrollState, axes: ScrollAxes)
    val content = Ui.vstack(gap = Rows(1))(
      Ui.hstack(gap = Columns(1), justify = Justify.SpaceBetween)(
        Ui.text("東京基地").fitWidth,
        Ui.text("🚀 LIVE").fitWidth
      ),
      Ui.paragraph("Multilingual 東京基地 telemetry and Estación Madrid status.", Wrap.Word),
      Ui.text("Wide: " + ("東京" * 12)),
      Ui.vstack()((1 to 8).map(i => Ui.text(s"Event $i — Résumé"))*)
    )
    val app = App[Model, Model](
      Model(ScrollState(), ScrollAxes.Both),
      (_, next) => Action.Continue(next),
      m => Kit.scroll(Id("feed"), m.scroll, m.axes)(content)(s => m.copy(scroll = s)),
      _ => true,
      _ => Block.empty
    )
    val size = Viewport(Columns(22), Rows(6))
    val panned = (1 to 10).foldLeft(TestApp(app, size).press(Key.End))((a, _) => a.press(Key.Right))
    val vertical = panned.send(panned.state.copy(axes = ScrollAxes.Vertical)).press(Key.Up)
    val tiny = vertical.resize(Viewport(Columns(1), Rows(1)))
    scrollLog = Vector(
      panned.state.scroll.offset.x.count > 0 && panned.state.scroll.offset.y.count > 0,
      panned.snapshot.frame.lines.forall(_.width == Columns(22)),
      vertical.state.scroll.offset.x == Columns(0),
      tiny.focus.contains(Id("feed")) && tiny.snapshot.frame.lines.forall(_.width.count <= 1)
    )
  }

  Then("scroll offsets clamp cleanly, scrollbars stay bounded and inactive axes reset to zero") {
    () =>
      assert(scrollLog.nonEmpty && scrollLog.forall(identity), scrollLog)
  }

  When("I open the layout and scroll previews in the interactive gallery") { () =>
    val wide = Viewport(Columns(86), Rows(20))
    val start = TestApp(Gallery.app, wide)
    val layout = start.press(Key.Text('8')).press(Key.Text('a')).press(Key.Text('w'))
    val layoutTiny = layout.resize(Viewport(Columns(1), Rows(1)))
    val scroll = start.press(Key.Text('9')).press(Key.End)
    val horiz = scroll.press(Key.Text('a')).press(Key.Text('b'))
    val both = horiz.press(Key.Text('a')).press(Key.Right)
    val scrollTiny = both.resize(Viewport(Columns(1), Rows(1)))
    galleryChecks = Vector(
      layout.text.contains("東京基地") && layout.text.contains("Character"),
      layoutTiny.focus.contains(Id("preview")) &&
        layoutTiny.snapshot.frame.lines.forall(_.width.count <= 1),
      horiz.text.contains("Axes: Horizontal") && horiz.text.contains("Bars: Always") &&
        horiz.text.contains("Offset: (0, 0)"),
      both.text.contains("Axes: Both") && both.text.contains("Offset: (1, 0)") &&
        both.snapshot.frame.lines.forall(_.width.count <= 86),
      scrollTiny.focus.contains(Id("preview")) &&
        scrollTiny.snapshot.frame.lines.forall(_.width.count <= 1)
    )
  }

  Then("both previews cycle their modes cleanly and remain bounded down to one cell") { () =>
    assert(galleryChecks.nonEmpty && galleryChecks.forall(identity), galleryChecks)
  }
end LayoutScrollSteps

final class InteractionSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{View as Block, *}
  import moonrockz.lander.tui.app.*
  import moonrockz.lander.tui.demo.{Gallery, Panes}

  private var chordChecks = Vector.empty[Boolean]
  private var scrollInteractChecks = Vector.empty[Boolean]
  private var workspaceChecks = Vector.empty[Boolean]

  When("I apply modifier chords, emoji input and hostile multiline paste in a single-line field") {
    () =>
      val rocket = Key.text("🚀").getOrElse(sys.error("rocket"))
      val space = KeySymbol.parse(' ').getOrElse(sys.error("space"))
      val app = App[Input, Either[Input, String]](
        Input("ok "),
        (_, m) =>
          m match
            case Left(next) => Action.Continue(next)
            case Right(tag) => Action.Exit(Input(tag))
        ,
        draft => Kit.input(Id("f"), draft)(Left.apply, v => Right(s"SUB:$v"), Right("ESC")),
        _ => true,
        _ => Block.empty,
        (_, k) => Option.when(k == Key.Text('q'))(Right("QUIT"))
      )
      val after = TestApp(app, Viewport(Columns(40), Rows(3)))
        .paste("q\u001b[31m\r\n東京\n")
        .press(rocket)
      chordChecks = Vector(
        Key.chord(ChordKey.Tab, ChordModifiers.Shift) == Key.BackTab,
        Key.chord(ChordKey.Alpha(Letter.A), ChordModifiers.Ctrl) == Key.Ctrl(Control.A),
        Key.shift(ChordKey.Symbol(space)) != Key.Text(' '),
        !after.stopped && after.state.text == "ok q?[31m 東京🚀",
        !after.state.text.contains('\u001b')
      )
  }

  Then("redundant chords normalize cleanly and pasted escapes or newlines never trigger shortcuts") {
    () =>
      assert(chordChecks.nonEmpty && chordChecks.forall(identity), chordChecks)
  }

  When(
    "I navigate scoped interactive controls inside a scroll container by Tab, click and mouse wheel"
  ) { () =>
    val start = TestApp(Gallery.app, Viewport(Columns(86), Rows(18))).press(Key.Text('0'))
    val pulsed = start.press(Key.F5)
    val modal = pulsed.press(Key.Tab).press(Key.Tab).press(Key.Enter)
    val dismissed = modal.click(Columns(0), Rows(0))
    val bottom = dismissed.press(Key.Tab).press(Key.Tab).press(Key.Tab)
    val bottomRect = bottom.regionOf(Id("preview") / Id("bottom"))
    val wheeled = bottomRect.fold(bottom)(r => bottom.wheel(WheelDirection.Up, r.origin))
    scrollInteractChecks = Vector(
      start.conflicts.isEmpty && start.focus.contains(Id("preview") / Id("pulse")),
      pulsed.text.contains("Hits: 1"),
      modal.focus.contains(Id("detail")) && dismissed.focus.contains(Id("preview") / Id("modal")),
      bottom.focus.contains(Id("preview") / Id("bottom")) && bottom.text.contains("Bottom command"),
      wheeled.focus.contains(Id("preview") / Id("bottom")) && wheeled.text.contains("scroll y=")
    )
  }

  Then(
    "tabbing reveals off-screen controls, wheel scrolls freely and backdrop clicks restore focus"
  ) { () =>
    assert(
      scrollInteractChecks.nonEmpty && scrollInteractChecks.forall(identity),
      scrollInteractChecks
    )
  }

  When("I drive the dual-pane workspace with function keys, Alt chords, paste and pointer clicks") {
    () =>
      val start = TestApp(Panes.app, Viewport(Columns(84), Rows(16)))
      val helpClosed = start.press(Key.F1).click(Columns(1), Rows(1))
      val renamed = helpClosed.press(Key.F6).paste(" 🚀\n").press(Key.Enter)
      val filtered = renamed.press(Key.F7).paste("README\n").press(Key.Enter)
      val cleared = filtered.press(Key.Ctrl(Control.R))
      val switched = cleared.press(Key.alt(ChordKey.Alpha(Letter.P))).click(Columns(2), Rows(0))
      val closedMenu = switched.click(Columns(72), Rows(10))
      val rightRect = closedMenu.regionOf(Id("/artifacts") / Id("list")).get
      val clickedRight = closedMenu.click(Point(rightRect.x, Rows(rightRect.y.count + 1)))
      val tiny = clickedRight.resize(Viewport(Columns(1), Rows(1)))
      workspaceChecks = Vector(
        helpClosed.focus.contains(Id("/project") / Id("list")),
        renamed.text.contains("/src 🚀"),
        filtered.text.contains("/project [README]"),
        !cleared.text.contains("[README]"),
        switched.text.contains("[File]") && closedMenu.focus.contains(Id("/project") / Id("list")),
        clickedRight.focus.contains(Id("/artifacts") / Id("list")),
        tiny.snapshot.frame.lines.forall(_.width.count <= 1),
        clickedRight.press(Key.F10).stopped
      )
  }

  Then("every modal, menu, filter and rename stays bounded and F10 exits cleanly") { () =>
    assert(workspaceChecks.nonEmpty && workspaceChecks.forall(identity), workspaceChecks)
  }
end InteractionSteps

final class ComponentKitSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.{View as Block, *}
  import moonrockz.lander.tui.app.*
  import moonrockz.lander.tui.demo.{Gallery, Settings}

  private var formChecks = Vector.empty[Boolean]
  private var feedbackChecks = Vector.empty[Boolean]

  When("I edit a form with text, masked password, anchored select and validation jump") { () =>
    val start = TestApp(Settings.app, Viewport(Columns(92), Rows(20)))
    val invalid = start.send(Settings.Msg.EditService(Input("")))
    val jumped = invalid
      .send(Settings.Msg.SelectSection(Settings.Section.Security))
      .send(Settings.Msg.JumpToField(Settings.serviceFieldId))
    val typed = jumped.press(Key.Text('q')).paste("-svc\n")
    val chosen = typed.press(Key.Tab).press(Key.Enter).press(Key.Down).press(Key.Enter)
    val inSec = chosen.send(Settings.Msg.SelectSection(Settings.Section.Security))
    formChecks = Vector(
      invalid.text.contains("Validation (1)"),
      jumped.focus.contains(
        Settings.serviceFieldId
      ) && jumped.state.section == Settings.Section.General,
      !typed.stopped && typed.state.serviceName.text == "q-svc",
      chosen.state.runtime == SelectState.Closed(Settings.RuntimeTarget.Js),
      !inSec.text.contains("ml_live_9481") && inSec.text.contains("••••••••••••")
    )
  }

  Then("cleartext secrets stay hidden, the dropdown commits and validation jumps to the field") {
    () =>
      assert(formChecks.nonEmpty && formChecks.forall(identity), formChecks)
  }

  When("I compose cards, badges, spinners, dismissible alerts and corner toast stacks") { () =>
    val start = TestApp(Gallery.app, Viewport(Columns(86), Rows(20))).press(Key.Text('p'))
    val stepped = start.press(Key.Enter)
    val withToast = stepped.press(Key.Tab).press(Key.Tab).press(Key.Enter)
    val dismissed = withToast.click(Columns(70), Rows(1))
    val popOpen = dismissed.press(Key.Tab).press(Key.Enter)
    val popClosed = popOpen.click(Columns(0), Rows(0))
    // Dismiss the warning alert banner via its close button
    val alertRect = popClosed.regionOf(Id("preview") / Id("alert")).get
    val alertDismissed = popClosed.click(alertRect.origin)
    val (stack0, tid) = ToastStack
      .empty()
      .push(Severity.Info, "Note", "", ToastLifetime.Expires(PositiveTicks.one))
    val expired = stack0.tick
    // Verify toast stays clickable above an open Kit.select AND leaves base controls active when closed
    final case class Combo(sel: SelectState[String], toasts: ToastStack, clicks: Int)
    enum CMsg:
      case Sel(next: SelectState[String])
      case Dismiss(id: ToastId)
      case ClickBg
    val comboApp = TestApp(
      App[Combo, CMsg](
        Combo(SelectState.Open("JVM", Rows(0)), stack0, 0),
        (s, m) =>
          m match
            case CMsg.Sel(n) => Action.Continue(s.copy(sel = n))
            case CMsg.Dismiss(id) => Action.Continue(s.copy(toasts = s.toasts.dismiss(id)))
            case CMsg.ClickBg => Action.Continue(s.copy(clicks = s.clicks + 1))
        ,
        s =>
          View
            .vstack()(
              Kit.select(Id("csel"), Vector("JVM", "JS"), s.sel)(identity, CMsg.Sel.apply),
              Kit.button(Id("ok"), "OK", CMsg.ClickBg)
            )
            .withToasts(s.toasts, ToastCorner.TopRight, Some(CMsg.Dismiss.apply)),
        _ => true,
        _ => Block.empty
      ),
      Viewport(Columns(60), Rows(10))
    )
    val toastClickedAboveSelect = comboApp.click(Columns(50), Rows(1))
    val closedCombo = comboApp.press(Key.Escape)
    val okRect = closedCombo.regionOf(Id("ok")).get
    feedbackChecks = Vector(
      start.text.contains("INFO") && start.text.contains("WARN"),
      stepped.text.contains("frame 1"),
      withToast.text.contains("Notification") && dismissed.text.contains("Toasts: 0"),
      popOpen.text.contains("Anchored popover") && !popClosed.text.contains("Anchored popover"),
      popClosed.text.contains("Simulated feedback") && !alertDismissed.text.contains(
        "Simulated feedback"
      ),
      expired.isEmpty && tid.value == 1L,
      toastClickedAboveSelect.state.toasts.isEmpty && toastClickedAboveSelect.state.sel.isOpen,
      closedCombo.click(okRect.origin).state.clicks == 1
    )
  }

  Then(
    "toasts expire deterministically, stay clickable above selects and leave base controls active"
  ) { () =>
    assert(feedbackChecks.nonEmpty && feedbackChecks.forall(identity), feedbackChecks)
  }
end ComponentKitSteps

final class EditingNavigationSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.*
  import moonrockz.lander.tui.app.*
  import moonrockz.lander.tui.demo.{CommitEditor, Gallery}

  private var editChecks = Vector.empty[Boolean]
  private var fuzzyChecks = Vector.empty[Boolean]

  When("I edit a multiline buffer with word motion, selection, undo, redo and Alt+C copy") { () =>
    val start = TestApp(CommitEditor.app, Viewport(Columns(100), Rows(24)))
    val onBody = start.send(CommitEditor.Msg.JumpToField(CommitEditor.bodyFieldId))
    val edited = onBody
      .press(Key.ctrl(ChordKey.End))
      .press(Key.Enter)
      .paste("東京 alpha_beta")
      .press(Key.Ctrl(Control.W))
      .paste("gamma")
    val undone = edited.press(Key.Ctrl(Control.Z))
    val redone = undone.press(Key.Ctrl(Control.Y))
    val copied = redone.press(Key.Ctrl(Control.A)).press(Key.alt(ChordKey.Alpha(Letter.C)))
    val frameOpt = copied.clipboard.map(Osc52.encodeCopy)
    val decoded = frameOpt.flatMap(f => Osc52.decodeWire(f.raw))
    editChecks = Vector(
      edited.state.body.text.endsWith("東京 gamma"),
      !undone.state.body.text.endsWith("東京 gamma"),
      redone.state.body.text.endsWith("東京 gamma"),
      frameOpt.exists(f => f.raw.startsWith("\u001b]52;c;") && f.raw.endsWith("\u001b\\")),
      decoded == copied.clipboard
    )
  }

  Then("edits round-trip through undo and redo and copy produces a valid bounded OSC 52 frame") {
    () =>
      assert(editChecks.nonEmpty && editChecks.forall(identity), editChecks)
  }

  When("I query the fuzzy command palette with initials and accented Unicode text") { () =>
    val fz = TestApp(Gallery.app, Viewport(Columns(96), Rows(24))).press(Key.Text('z'))
    val pal = fz.press(Key.Enter)
    val picked = pal.paste("café").press(Key.Enter)
    val ranked =
      Fuzzy.search(FuzzyQuery.fromRaw("fix"), Vector("f-i-x", "fix bug", "fix"))(identity)
    fuzzyChecks = Vector(
      ranked.map(_.item) == Vector("fix", "fix bug", "f-i-x"),
      picked.text.contains("Inspect Cafe\u0301 checksum")
    )
  }

  Then("ranked results outrank scattered matches and highlight matched clusters") { () =>
    assert(fuzzyChecks.nonEmpty && fuzzyChecks.forall(identity), fuzzyChecks)
  }
end EditingNavigationSteps

final class ScaleHighlightingSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.*
  import moonrockz.lander.tui.app.*
  import moonrockz.lander.tui.demo.Explorer

  private var scaleChecks = Vector.empty[Boolean]

  When(
    "I scroll a 100,000-row virtual list, highlight Unicode code across strategies and diff frames"
  ) { () =>
    // 1. O(visible) 100,000-row virtual list check
    val count = ItemCount.parse(100_000).get
    val heights = HeightIndex.uniform(count, PositiveRows.one)
    var rendered = 0
    val vApp = App[VirtualListState, VirtualListState](
      VirtualListState(
        selected = ItemIndex.parse(0),
        anchor = ScrollAnchor.FollowTail,
        overscan = Overscan.parse(2).get
      ),
      (_, next) => Action.Continue(next),
      st =>
        Kit.virtualList[VirtualListState](Id("vl"), st, heights) { (idx, _, _) =>
          rendered += 1
          moonrockz.lander.tui.View.line(s"row ${idx.index}")
        }(onState = identity),
      _ => true,
      _ => moonrockz.lander.tui.View.empty
    )
    val mounted = TestApp(vApp, Viewport(Columns(40), Rows(10)))
    val renderBudgetOk = rendered <= 14 && mounted.text.contains("row 99999")

    // 2. Pluggable syntax highlighting (Lexical + Grammar + Semantic overlay) on Explorer
    val exp = TestApp(Explorer.app, Viewport(Columns(100), Rows(20)))
    val stepped = exp.press(Key.Up)
    val damage = stepped.snapshot.diffCells(Some(exp.snapshot))
    val patched = CellDiff.Grid.fromSnapshot(exp.snapshot).applyDamage(damage)
    val exact = patched.equivalentTo(CellDiff.Grid.fromSnapshot(stepped.snapshot))

    val composed = SyntaxHighlighter.compose(
      LexicalHighlighter.scala,
      SemanticHighlighter(
        LanguageId.scala,
        Vector(
          SemanticSpan(
            LineIndex.zero,
            TokenSpan
              .parse(ClusterOffset.parse(4).get, ClusterOffset.parse(7).get, SyntaxToken.Function)
              .get
          )
        )
      )
    )
    val hlLine = composed.highlight(Vector(PrintableCells.sanitize("val foo = 42 // 東京"))).head
    val syntaxOk =
      hlLine.tokenAt(ClusterOffset.zero).contains(SyntaxToken.Keyword) &&
        hlLine.tokenAt(ClusterOffset.parse(4).get).contains(SyntaxToken.Function) &&
        hlLine.tokenAt(ClusterOffset.parse(16).get).contains(SyntaxToken.Comment)

    scaleChecks = Vector(renderBudgetOk, exact, syntaxOk)
  }

  Then(
    "rendering stays visible-window bounded, highlights preserve precedence and cell patches match full repaints"
  ) { () =>
    assert(scaleChecks.nonEmpty && scaleChecks.forall(identity), scaleChecks)
  }
end ScaleHighlightingSteps

final class DeveloperToolingSteps extends ScalaDsl with EN:
  import moonrockz.lander.tui.*
  import moonrockz.lander.tui.app.*
  import moonrockz.lander.tui.demo.Playground

  private var devChecks = Vector.empty[Boolean]

  When(
    "I run a scripted developer tooling session with layout inspection, frame audit, golden codec and raw input"
  ) { () =>
    val h0 = TestHarness.start(Playground.app, Viewport(Columns(100), Rows(26)))
    val h1 = h0.run(
      Vector(
        ScriptStep.Press(Key.Text('g')),
        ScriptStep.Press(Key.Text('b')),
        ScriptStep.Press(Key.Text('o')),
        ScriptStep.Resize(Viewport(Columns(40), Rows(12))),
        ScriptStep.Resize(Viewport(Columns(100), Rows(26)))
      )
    )
    val tree = h1.app.inspect
    val golden = h1.captureGolden(GoldenMode.Styled, ThemeTag.parse("orbit"))
    val decoded = GoldenCodec.encode(golden).flatMap(GoldenCodec.decode)

    val driver = RawInputDriver.create
    val fed1 = driver.feed("\u001b", h1.app)
    val fed2 = driver.feed("[A", fed1.app)
    val finished = driver.finish(fed2.app)

    devChecks = Vector(
      tree.flatten.nonEmpty,
      h1.allAuditsClean,
      h1.verifyCellDiffEquivalence,
      decoded == Right(golden),
      fed1.events.isEmpty && fed2.events == Vector(Event.Press(Key.Up)),
      finished.status == RawDecoderStatus.Finished && finished.app.stopped
    )
  }

  Then(
    "the layout tree, frame audit, golden round-trip, cell-diff equivalence and split ANSI feed all pass"
  ) { () =>
    assert(devChecks.nonEmpty && devChecks.forall(identity), devChecks)
  }
end DeveloperToolingSteps
