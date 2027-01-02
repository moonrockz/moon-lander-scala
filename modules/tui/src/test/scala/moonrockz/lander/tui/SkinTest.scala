package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}

class SkinTest extends Test[Any]:
  private val size = Viewport(Columns(24), Rows(5))
  private val base = Theme.midnight
  private def show(view: Ui[Unit], area: Viewport = size, theme: Theme = base) =
    TestApp(
      App[Unit, Unit](
        (),
        (_, _) => Action.Continue(()),
        _ => view,
        _ => true,
        _ => View.empty,
        theme = theme
      ),
      area
    )
  private def colors(line: Line) =
    line.spans.flatMap(s => Vector.fill(s.text.width.count)(s.style.background))

  "JSkin.paint R22 fill missing cells and preserve explicit and nested styles" in {
    val red = Ui.styled("x", Style.fg(Ink.Green)).surface(Role.Status)
    val child = Ui.column(red, Ui.text("inner").surface(Role.Dialog)).surface(Role.Panel)
    val theme = base.updated(Role.Status, Style.bg(Ink.Red))
    val lines = show(child, theme = theme).snapshot.frame.lines
    assert(lines.size == 5 && lines.forall(_.text.length == 24))
    assert(colors(lines.head).forall(_.contains(Ink.Red)))
    assert(lines.head.spans.head.style.foreground.contains(Ink.Green))
    assert(colors(lines(1)).forall(_.contains(Ink.White)))
    assert(colors(lines.last).forall(_.contains(Ink.Blue)))
  }

  "JSkin.paint R22 frame, title and shortcut styles are independent" in {
    val theme = base
      .updated(Role.FocusFrame, Style.bg(Ink.Green))
      .updated(Role.FocusTitle, Style.bg(Ink.Red))
    val view = Kit
      .button(Id("a"), "Go", ())
      .panel("Work")
      .withHints(Shortcut(Key.Text('q'), "quit", ()))
    val lines = show(view, theme = theme).snapshot.frame.lines
    assert(lines.head.text.startsWith("┌* Work") && !lines.head.text.contains("?"))
    assert(colors(lines.head).head.contains(Ink.Green))
    assert(colors(lines.head)(3).contains(Ink.Red))
    assert(colors(lines.head).last.contains(Ink.Green))
    assert(colors(lines.last).head.contains(Ink.Black))
    assert(colors(lines.last).tail.forall(_.contains(Ink.Cyan)))
  }

  "JSkin.mark R23 each cursor and mark combination remains visible in monochrome" in {
    val p = Picker(Vector("a", "another"))(identity, identity)
    def list(name: String, m: Mark) = Kit.list[String, String, Unit](Id(name), p, _ => m)(
      s => Line.styled(s, Style.fg(Ink.Green)),
      _ => (),
      _ => ()
    )
    val theme = base.updated(Role.MarkedInactiveCursor, Style.bg(Ink.Magenta))
    val blocks = Vector(1, 2, 3, 14).map { width =>
      val area = Viewport(Columns(width * 2), Rows(2))
      val lines = show(Ui.row(list("a", Mark.Clear), list("b", Mark.Marked)), area, theme)
      val moved = lines.press(Key.Tab)
      val before = lines.snapshot.frame.lines
      val after = moved.snapshot.frame.lines
      val cues = Vector(before(0), after(0), before(1)).flatMap(l =>
        Vector(l.text.take(width), l.text.drop(width))
      )
      cues.distinct.size == 6 && colors(before.head).take(width).forall(_.contains(Ink.Cyan)) &&
      colors(before.head).drop(width).forall(_.contains(Ink.Magenta))
    }
    assert(blocks.forall(identity))
  }

  "JSkin.paint R24 checked overrides retain the rest of the application palette" in {
    val result = Theme.fromSettings(
      Map(
        "cursor.background" -> "#1020ff",
        "cursor.bold" -> "false",
        "borders" -> "heavy",
        "status.foreground" -> "green"
      ),
      base
    )
    assert(
      result.exists(t =>
        t.borders == TableBorders.heavy &&
          t.roles(Role.Cursor).background == Ink.hex("#1020ff").toOption &&
          t.roles(Role.Cursor).modifiers.get(Attribute.Bold).contains(Emphasis.Off) &&
          t.roles(Role.Status).foreground.contains(Ink.Green) &&
          t.roles(Role.Marked) == base.roles(Role.Marked)
      )
    )
    assert(
      Vector(
        "unknown.bold" -> "true",
        "input.foreground" -> "#xxxxx0",
        "cursor.dim" -> "yes",
        "borders" -> "unsafe",
        "cursor" -> "red"
      ).forall { pair =>
        Theme.fromSettings(Map(pair), base).isLeft
      }
    )
  }
  "JSkin.paint R22 edit field fills the row without obscuring its caret" in {
    val line =
      show(Kit.input(Id("name"), Input("draft"))(_ => (), _ => (), ())).snapshot.frame.lines.head
    assert(colors(line).take(5).forall(_.contains(Ink.Cyan)))
    assert(colors(line)(5).contains(Ink.Black) && colors(line).last.contains(Ink.Cyan))
  }

  "JSkin.mark R23 the cursor overlay also follows focus on selectable tables" in {
    val rows = Vector("one", "two")
    val table = Table(rows, Vector(Table.Column[String]("File", identity)))
    def panel(name: String) = Kit.table(Id(name), table, "one")(_ => (), _ => ())
    val screen = show(Ui.row(panel("one"), panel("two")))
    val line = colors(screen.snapshot.frame.lines(1))
    assert(line.head.contains(Ink.Cyan) && line.last.contains(Ink.Blue))
    val other = colors(screen.press(Key.Tab).snapshot.frame.lines(1))
    assert(other.head.contains(Ink.Blue) && other.last.contains(Ink.Cyan))
  }
  "JSkin.mark R23 grid cells inherit mark and cursor styles before a local table override" in {
    import GridFixture.*
    val program = App[Model, Model](
      model,
      (_, next) => Action.Continue(next),
      grid => Kit.grid(Id("jobs"), grid)(identity, _ => grid),
      _ => true,
      _ => View.empty,
      theme = base
    )
    val marked = TestApp(program, size).press(Key.Text(' '))
    val data = marked.snapshot.frame.lines(1)
    assert(colors(data).forall(_.contains(Ink.Yellow)))
    val moved = marked.press(Key.Down)
    assert(
      moved.snapshot.frame
        .lines(1)
        .spans
        .exists(s => s.text.value.contains("build") && s.style.foreground.contains(Ink.Yellow))
    )
    val local = base.copy(table = base.table.copy(selectedRow = Style.bg(Ink.Red)))
    assert(
      colors(TestApp(program.copy(theme = local), size).snapshot.frame.lines(1))
        .forall(_.contains(Ink.Red))
    )
  }

  "JSkin.paint R22 changing a surface color alone damages its rows and leaves its neighbor alone" in {
    val app = App[Theme, Theme](
      base,
      (_, t) => Action.Continue(t),
      theme =>
        Ui.column(
          Ui.text("here").surface(Role.Menu).withTheme(theme),
          Ui.text("there").surface(Role.Menu)
        ),
      _ => true,
      _ => View.empty,
      theme = base
    )
    val before = TestApp(app, size)
    val after = before.send(base.updated(Role.Menu, Style.bg(Ink.Magenta)))
    assert(before.text == after.text)
    assert(
      after.snapshot.diff(Some(before.snapshot)) == Damage.Changed(
        Vector(Edit(Rows(0), Some(after.snapshot.frame.lines.head)))
      )
    )
  }
  "JSkin.paint R22 a caption background cannot change a foreground-only shortcut key" in {
    val theme = Theme.dark
      .updated(Role.Caption, Style.bg(Ink.Cyan))
      .updated(Role.Hotkey, Style.fg(Ink.Red))
    val frame = show(Kit.hints(Shortcut(Key.Text('q'), "quit", ())), theme = theme).snapshot.frame
    assert(colors(frame.lines.head).head.isEmpty)
    assert(colors(frame.lines.head).tail.forall(_.contains(Ink.Cyan)))
  }

  "JKit.chrome R44 badges keep distinct severities across dark and midnight skins and honor TOML roles" in {
    for theme <- Vector(Theme.dark, Theme.midnight) do
      val rendered = Severity.values.toVector.map { sev =>
        show(
          Kit.badge(sev.tag, sev),
          Viewport(Columns(12), Rows(1)),
          theme
        ).snapshot.frame.lines.head.spans.head.style
      }
      assert(rendered.distinct.size == 4, s"severities collapsed under $theme: $rendered")

    val custom = Theme
      .fromSettings(
        Map(
          "badge.background" -> "magenta",
          "card_frame.foreground" -> "green",
          "divider.foreground" -> "yellow",
          "toast.background" -> "#102030"
        ),
        Theme.midnight
      )
      .fold(err => fail(err), identity)
    val badgeLine =
      show(
        Kit.badge("OK", Severity.Success),
        Viewport(Columns(10), Rows(1)),
        custom
      ).snapshot.frame.lines.head
    assert(badgeLine.spans.head.style.background.contains(Ink.Magenta))
    assert(badgeLine.spans.head.style.foreground.contains(Ink.Green))
    assert(custom.roles(Role.CardFrame).foreground.contains(Ink.Green))
    assert(custom.roles(Role.Divider).foreground.contains(Ink.Yellow))
    assert(custom.roles(Role.Toast).background == Ink.hex("#102030").toOption)

    // Role.Status, Role.Input and Role.Toast backgrounds survive Theme.midnight (normal bg = Blue) and custom TOML skins
    val barLine = show(
      Kit.statusBar(
        Vector(Line.plain("left")),
        Vector(Line.plain("mid")),
        Vector(Line.plain("right"))
      ),
      Viewport(Columns(24), Rows(1)),
      Theme.midnight
    ).snapshot.frame.lines.head
    assert(barLine.spans.forall(_.style.background.contains(Ink.Black)), barLine.spans.toString)

    val fieldLine = show(
      Kit.textField(Id("tf"), Input("abc"))(_ => ()),
      Viewport(Columns(16), Rows(1)),
      Theme.midnight
    ).snapshot.frame.lines.head
    assert(
      fieldLine.spans.exists(s =>
        s.text.value.contains("abc") && s.style.background.contains(Ink.Cyan)
      ),
      fieldLine.spans.toString
    )

    val (tStack, _) = ToastStack.empty().push(Severity.Success, "Saved", "ok")
    val toastFrame = show(
      Ui.text("bg").withToasts(tStack, ToastCorner.TopRight),
      Viewport(Columns(40), Rows(6)),
      custom
    ).snapshot.frame
    val toastBg = Ink.hex("#102030").toOption
    assert(
      toastFrame.lines.head.spans.exists(_.style.background == toastBg),
      s"expected toast border bg $toastBg in ${toastFrame.lines.head.spans}"
    )

    // Role.Match in Kit.fuzzyPalette: honors match.bold = false in TOML, keeps Cyan bg on Theme.midnight selected row,
    // and stays visibly distinct on Theme.dark selected rows
    val palItems = Vector(Kit.PaletteItem("Commit message", ()))
    val palSearch = Kit.Search("cm")
    val palView = Kit.fuzzyPalette(Id("p"), palItems, palSearch)(_ => (), ())

    val noBoldSkin = Theme
      .fromSettings(Map("match.foreground" -> "magenta", "match.bold" -> "false"), Theme.dark)
      .fold(err => fail(err), identity)
    val noBoldRow =
      show(palView, Viewport(Columns(24), Rows(5)), noBoldSkin).snapshot.frame.lines(2)
    val noBoldMatch = noBoldRow.spans.find(_.text.value == "C").getOrElse(fail("C span"))
    assert(
      noBoldMatch.style.foreground.contains(Ink.Magenta) &&
        !noBoldMatch.style.attributes(Attribute.Bold)
    )

    val midnightRow =
      show(palView, Viewport(Columns(24), Rows(5)), Theme.midnight).snapshot.frame.lines(2)
    val midMatch = midnightRow.spans.find(_.text.value == "C").getOrElse(fail("midnight C span"))
    assert(
      midMatch.style.background.contains(Ink.Cyan) && midMatch.style.attributes(
        Attribute.Underline
      ),
      midMatch.style.toString
    )

    val darkRow = show(palView, Viewport(Columns(24), Rows(5)), Theme.dark).snapshot.frame.lines(2)
    val darkMatch = darkRow.spans.find(_.text.value == "C").getOrElse(fail("dark C span"))
    val darkPlain = darkRow.spans.find(_.text.value.contains("o")).getOrElse(fail("dark o span"))
    assert(darkMatch.style != darkPlain.style, s"match=${darkMatch.style} plain=${darkPlain.style}")

    // Empty Kit.textArea placeholder preserves Role.Input surface background across trailing padded cells
    val emptyArea = Kit.textArea(Id("ta"), EditorState.empty(), placeholder = "Hint")(_ => ())
    val taFrame = show(emptyArea, Viewport(Columns(16), Rows(3)), Theme.midnight).snapshot.frame
    val row0Spans = taFrame.lines.head.spans.filter(_.text.value.nonEmpty)
    assert(
      row0Spans.head.text.value == "H" &&
        row0Spans.tail.nonEmpty &&
        row0Spans.tail.forall(_.style.background.contains(Ink.Cyan)),
      s"expected Role.Input Cyan bg across trailing placeholder cells: $row0Spans"
    )

    // Role.Syntax* TOML overrides work via [tui.skin] snake_case keys and Theme.midnight avoids Cyan-on-Cyan
    val customSyntax = Theme
      .fromSettings(
        Map("syntax_keyword.foreground" -> "green", "syntax_keyword.bold" -> "false"),
        Theme.dark
      )
      .fold(err => fail(err), identity)
    val kwStyle = customSyntax.syntaxStyle(SyntaxToken.Keyword)
    assert(kwStyle.foreground.contains(Ink.Green) && !kwStyle.attributes(Attribute.Bold))
    for tok <- SyntaxToken.values do
      val midSt = Theme.midnight.syntaxStyle(tok)
      assert(
        !midSt.foreground.contains(Ink.Cyan),
        s"Theme.midnight $tok uses Cyan fg on Cyan Role.Input"
      )
      assert(
        midSt.background.isEmpty,
        s"Theme.midnight $tok must stay a background-preserving overlay"
      )
  }
end SkinTest

class SkinLaws extends PropertyTest[Any]:
  override def numSamples = 120
  override def nonRandomSeed = 915L
  "JSkin.inspect R24 a modal preserves the covered selection and focus across resizes" - forAll(
    Gen.int
  ) { seed =>
    enum Layer:
      case Browse, Inspect
    val pane = Kit.button(Id("left"), "Open", Layer.Inspect).panel("A")
    val base = Ui.row(Kit.button(Id("right"), "Go", Layer.Inspect).panel("B"), pane)
    val area = Viewport(Columns(2 + (seed & 63)), Rows(1 + ((seed >>> 8) & 15)))
    val app = App[Layer, Layer](
      Layer.Browse,
      (_, next) => Action.Continue(next),
      {
        case Layer.Browse => base
        case Layer.Inspect =>
          base.overlay(
            Kit.dialog(Id("d"), "Item", View.line("ok"), Layer.Browse, Layer.Browse),
            Viewport(Columns(20), Rows(4))
          )
      },
      _ => true,
      _ => View.empty,
      theme = Theme.midnight
    )
    val s = TestApp(app, area).press(Key.Tab)
    val next = s
      .press(Key.Enter)
      .press(Key.Down)
      .resize(Viewport(Columns(0), Rows(0)))
      .resize(area)
      .press(Key.Escape)
    assert(next.focus == s.focus && next.snapshot == s.snapshot)
  }
end SkinLaws
