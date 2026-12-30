package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}

class ThemeTest extends Test[Any]:
  private val size = Viewport(Columns(42), Rows(12))
  final private case class Item(name: String, code: Int)
  private val data = Vector(Item("ok", 0), Item("bad", 12))
  private val report = Table(
    data,
    Vector(
      Table.Column[Item]("Job", _.name),
      Table
        .column[Item, Int]("RC", _.code)(_.toString)
        .style(n => if n == 0 then Style.fg(Ink.Green) else Style.bold.fg(Ink.Red))
        .align(Alignment.Right)
    )
  )

  "JT.choose R12 a scoped change damages only its own row" in {
    val theme = Theme.dark.copy(success = Style.fg(Ink.Blue))
    val app = App[Theme, Theme](
      theme,
      (_, t) => Action.Continue(t),
      t =>
        Ui.column(
          Ui.withTheme(t)(Ui.text("same", Tone.Success)),
          Ui.text("same", Tone.Success)
        ),
      _ => true,
      _ => View.empty,
      theme = theme
    )
    val before = TestApp(app, size)
    val after = before.send(theme.copy(success = Style.dim))
    val lines = after.snapshot.frame.lines
    assert(after.text == before.text)
    assert(lines.head.spans.head.style == Style.dim)
    assert(lines(1).spans.head.style == Style.fg(Ink.Blue))
    assert(
      after.snapshot.diff(Some(before.snapshot)) == Damage.Changed(
        Vector(Edit(Rows(0), Some(lines.head)))
      )
    )
  }

  "JT.read R13 rounded and borderless reports size columns from data" in {
    val rounded =
      report.withTheme(TableTheme.rounded.copy(alternateRow = Style.bg(Ink.Blue))).render(size)
    assert(
      rounded.text == Vector(
        "╭───┬─────┬────╮",
        "│ # │ Job │ RC │",
        "├───┼─────┼────┤",
        "│ 0 │ ok  │  0 │",
        "│ 1 │ bad │ 12 │",
        "╰───┴─────┴────╯"
      ).mkString("\n")
    )
    assert(report.render(size).text == "Job RC\nok   0\nbad 12")
    val code = rounded.lines(4).spans.find(_.text.value == "12")
    assert(code.exists(_.style == Style.bold.fg(Ink.Red).bg(Ink.Blue)))
    assert(report.copy(rows = Vector.empty).render(size).text == "Job RC")
  }

  "JT.read R13 a caller supplies the entire frame and independent row rules" in {
    val star = BorderGlyph.parse('*').toOption.get
    val rule = BorderRule(star, star, star, star)
    val borders = TableBorders.basic.copy(row = rule, vertical = star)
    val custom = TableTheme.compact.copy(borders = Some(borders), separators = Separators.EveryRow)
    val lines = report.withTheme(custom).render(size).lines.map(_.text)
    assert(
      lines == Vector(
        "+---+--+",
        "*Job*RC*",
        "+---+--+",
        "*ok * 0*",
        "********",
        "*bad*12*",
        "+---+--+"
      )
    )
    assert(report.withTheme(custom.copy(separators = Separators.None)).render(size).lines.size == 5)
  }

  "JT.read R13 the selected row wins over decoration and keeps its absolute index" in {
    val items = (0 to 14).map(i => Item("x" + i, i)).toVector
    val theme = TableTheme.rounded.copy(selectedRow = Style.bg(Ink.Blue))
    val table = report.copy(rows = items).withTheme(theme)
    val app = App[Item, Item](
      items.last,
      (_, n) => Action.Continue(n),
      i => Kit.table(Id("items"), table, i)(identity, identity),
      _ => true,
      _ => View.empty
    )
    val selected = TestApp(app, size).resize(size.copy(rows = Rows(5)))
    assert(selected.text.contains("> │ 14 │ x14"))
    assert(
      selected.snapshot.frame
        .lines(3)
        .spans
        .exists(s => s.text.value.contains("x14") && s.style.background.contains(Ink.Blue))
    )
    val tiny = selected.resize(Viewport(Columns(1), Rows(1)))
    assert(tiny.text == "x" && tiny.press(Key.Up).state == items(13))
  }

  "JT.read R13 decoration yields to the draft at one cell" in {
    import GridFixture.*
    val app = App[Model, Model](
      model,
      (_, n) => Action.Continue(n),
      m => Kit.grid(Id("jobs"), m)(identity, _ => m),
      _ => true,
      _ => View.empty,
      theme = Theme.dark.copy(table = TableTheme.heavy.copy(separators = Separators.EveryRow))
    )
    val initial = TestApp(app, size)
    assert(initial.text.contains("┏") && initial.text.contains("┃ 0 ┃"))
    val edit = initial.press(Key.Right).press(Key.Text('e')).press(Key.Text('7'))
    val tiny = edit.resize(Viewport(Columns(1), Rows(1)))
    assert(tiny.text == "7" && tiny.state.draft == edit.state.draft)
    assert(tiny.resize(size).press(Key.Enter).state.current.exists(_.rank == 107))
  }

  "JT.adjust R14 custom presets and overrides are validated before use" in {
    val settings = Map(
      "preset" -> "project",
      "header.bold" -> "false",
      "padding" -> "8",
      "show_index" -> "false",
      "separators" -> "every",
      "border.foreground" -> "#Ff0000"
    )
    val registry = Map("project" -> TableTheme.rounded.copy(header = Style.bold))
    val result = TableTheme.fromSettings(settings, registry)
    assert(
      result.exists(t =>
        t.padding.count == 8 && t.showIndex == RowIndex.Hidden &&
          t.separators == Separators.EveryRow && t.borderStyle.foreground == Ink
            .hex("#ff0000")
            .toOption
      )
    )
    assert(result.exists(t => !(Style.bold ++ t.header).attributes.contains(Attribute.Bold)))
    assert(TableTheme.fromSettings(settings).left.exists(_.contains("preset")))
    assert(CellPadding.horizontal(0).isRight && CellPadding.horizontal(-1).isLeft)
    assert(Ink.hex("#000000").isRight && Ink.hex("#ffffff").isRight)
    assert(Vector("", "#gg0000", "#00000", "#0000000", " 000000").forall(Ink.hex(_).isLeft))
    assert(Vector(' ', '~', '─', '╿').forall(BorderGlyph.parse(_).isRight))
    assert(
      Vector(31.toChar, 127.toChar, 0x24ff.toChar, 0x2580.toChar, '界', 27.toChar).forall(
        BorderGlyph.parse(_).isLeft
      )
    )
    assert(
      Vector(
        "padding" -> "9",
        "show_index" -> "yes",
        "separators" -> "all",
        "header.glow" -> "true",
        "body.background" -> "red",
        "other" -> "true"
      )
        .forall(pair => TableTheme.fromSettings(Map(pair)).isLeft)
    )
  }
end ThemeTest

class ThemeLaws extends PropertyTest[Any]:
  override def nonRandomSeed = 7919L
  override def numSamples = 200

  "JT.read R13 framed reports remain rectangular and bounded on resize" - forAll(Gen.int) { n =>
    val size = Viewport(Columns(n & 63), Rows((n >>> 6) & 15))
    val padding = CellPadding.horizontal((n >>> 10) % 9).toOption.get
    val theme = TableTheme.rounded.copy(padding = padding, separators = Separators.EveryRow)
    val table = Table(
      Vector("a", "b", 27.toChar.toString),
      Vector.fill(3)(Table.Column[String]("x", identity))
    )
    val result = table.withTheme(theme).render(size)
    assert(result.lines.size <= size.rows.count)
    assert(result.lines.map(_.text.length).distinct.size <= 1)
    assert(result.lines.forall(_.text.length <= size.columns.count))
    assert(!result.text.contains(27.toChar))
  }
end ThemeLaws
