package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{Action, App, Id, Key, Kit, TestApp}

class TreeTest extends Test[Any]:
  private val size = Viewport(Columns(40), Rows(12))
  private val tree = Tree.branch("a")(
    Tree.branch("b")(Tree.branch("c")(Tree.leaf("d")), Tree.leaf("e")),
    Tree.branch("f")(Tree.leaf("g"))
  )
  private def describe(s: String): Tree.Label = Tree.Label(s)

  "JR.read R16 draw a rail only for ancestors with following siblings" in {
    assert(
      tree.render(size)(describe).text == Vector(
        "a",
        "├── b",
        "│   ├── c",
        "│   │   └── d",
        "│   └── e",
        "└── f",
        "    └── g"
      ).mkString("\n")
    )
    val theme = Theme.dark.copy(tree = TreeTheme.ascii)
    assert(
      tree.render(size, theme)(describe).text == Vector(
        "a",
        "+-- b",
        "|   +-- c",
        "|   |   \\-- d",
        "|   \\-- e",
        "\\-- f",
        "    \\-- g"
      ).mkString("\n")
    )
  }

  "JR.plan R15 repeated values stay expanded and only an explicit reference gets an arrow" in {
    val task = Tree.branch(Tree.Label("build"))(Tree.leaf(Tree.Label("version")))
    val ref = Tree.leaf(Tree.Label.reference("build"))
    val report = Tree.branch(Tree.Label("run"))(task, task, ref)
    assert(
      report.render(size)(identity).text == Vector(
        "run",
        "├── build",
        "│   └── version",
        "├── build",
        "│   └── version",
        "└── -> build"
      ).mkString("\n")
    )
    assert(report.render(Viewport(Columns(1), Rows(8)))(identity).text == "r\nb\nv\nb\nv\nb")
    assert(ref.render(Viewport(Columns(4), Rows(1)))(identity).text == "-> b")
  }

  "JR.read R16 checked custom connectors and detail spans retain independent styles after clipping" in {
    val connectors = TreeTheme.unicode.copy(
      last = BorderGlyph.parse('*').toOption.get,
      style = Style.fg(Ink.Magenta)
    )
    val theme = Theme.dark.copy(tree = connectors, success = Style.fg(Ink.Green))
    val detail = Line.plain("ok", Tone.Success) ++ Line.styled("xy", Style.dim)
    val root =
      Tree.branch(Tree.Label("unsafe\n\u001b界"))(Tree.leaf(Tree.Label("job", Some(detail))))
    val frame = root.render(Viewport(Columns(11), Rows(2)), theme)(identity)
    assert(frame.text == "unsafe??界\n*── job okx")
    assert(frame.lines.head.width == Columns(10))
    val spans = frame.lines.last.spans
    assert(spans.exists(s => s.text.value == "*" && s.style == connectors.style))
    assert(spans.exists(s => s.text.value == "ok" && s.style == theme.success))
    assert(spans.last.text.value == "x" && spans.last.style == Style.dim)
  }

  "JR.read R16 keep the nearest complete connector and stop projecting at the viewport" in {
    val cropped = tree.render(Viewport(Columns(9), Rows(4)))(describe)
    assert(cropped.lines.last.text == "│   └── d")
    assert(tree.render(Viewport(Columns(5), Rows(4)))(describe).lines.last.text == "└── d")
    assert(tree.render(Viewport(Columns(4), Rows(4)))(describe).lines.last.text == "d")
    assert(
      tree
        .render(size.copy(rows = Rows(1)))(s => if s == "a" then describe(s) else fail("hidden"))
        .text == "a"
    )
    assert(tree.render(size.copy(columns = Columns(0)))(_ => fail("zero width")) == View.empty)
    assert(tree.render(size.copy(rows = Rows(0)))(_ => fail("zero height")) == View.empty)
  }

  "JR.read R16 deep chains render without recursive descent" in {
    val deep = (1 to 10000).foldLeft(Tree.leaf("end"))((child, _) => Tree.branch("x")(child))
    val result = deep.render(Viewport(Columns(8), Rows(10001)))(describe)
    assert(result.lines.size == 10001 && result.lines.last.text == "└── end")
  }

  "JR.read R16 scrolling keeps ancestor paths, focus and distinct values with identical labels" in {
    val roots = Vector(Tree.branch(1)(Tree.leaf(2), Tree.leaf(3)), Tree.leaf(4))
    val app = App[Int, Int](
      1,
      (_, next) => Action.Continue(next),
      selected =>
        Kit
          .styledTree(Id("tree"), roots, Set(1), selected)(
            n => if n == 3 then Tree.Label.reference("job") else Tree.Label("job"),
            identity,
            _ => 4
          )
          .withTheme(Theme.dark.copy(tree = TreeTheme.ascii)),
      _ => true,
      _ => View.empty
    )
    val initial = TestApp(app, size)
    assert(initial.text.contains("+-- job") && initial.text.contains("\\-- -> job"))
    assert(initial.press(Key.Left).state == 4)
    val narrow = initial.resize(Viewport(Columns(1), Rows(1)))
    assert(narrow.text == "j")
    val next = narrow.press(Key.Down).press(Key.Down)
    assert(next.state == 3 && next.text == "j")
    assert(next.resize(size.copy(rows = Rows(1))).text == ">   \\-- -> job")
    assert(next.press(Key.Down).state == 4)
  }
end TreeTest

class TreeLaws extends PropertyTest[Any]:
  override def nonRandomSeed = 7051L
  override def numSamples = 150

  "JR.read R16 each visible row stays bounded and retains a label cell" - forAll(Gen.int) { seed =>
    val size = Viewport(Columns(seed & 63), Rows((seed >>> 6) & 31))
    val depth = (seed >>> 11) & 31
    val tree = (0 until depth).foldLeft(Tree.leaf("x"))((child, _) =>
      Tree.branch("x")(child, Tree.leaf("x"))
    )
    val frame = tree.render(size)(name => Tree.Label.reference(name, Some(Line.plain("detail"))))
    val rows = if size.columns.count == 0 then 0 else (2 * depth + 1).min(size.rows.count)
    assert(frame.lines.size == rows)
    assert(frame.lines.forall(l => l.text.length <= size.columns.count && l.text.contains('x')))
  }
end TreeLaws
