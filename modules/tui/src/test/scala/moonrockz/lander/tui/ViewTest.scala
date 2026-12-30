package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import scala.compiletime.testing.typeChecks

class ViewTest extends Test[Any]:
  private val tasks = Board
    .start("compile", "test", "package")
    .update(Update("test", Status.Failed("exit 1")))
    .navigate(Navigation.Next)
  private val view = ProgressView[String](
    "Build",
    identity,
    name => View.line(s"Task $name") ++ View.line("runner 3")
  )

  "JT.inspect R2 task details include failure and composed content" in {
    val size = Viewport(Columns(14), Rows(8))
    val open = tasks.navigate(Navigation.ToggleDetails)
    assert(
      view.render(open, size).lines.map(_.text).slice(1, 6) ==
        Vector("test", "[failed]", "exit 1", "Task test", "runner 3")
    )
    assert(view.render(tasks, Viewport(Columns(7), Rows(1))).text == ">f test")
    assert(open.navigate(Navigation.ToggleDetails).panel == Panel.List)
    assert(view.render(tasks, Viewport(Columns(15), Rows(1))).text == "> [failed] test")
  }

  "JT.inspect R2 package code cannot construct or copy a span with raw text" in {
    assert(typeChecks("""TextRun(PrintableCells.sanitize("ok"), Tone.Normal)"""))
    assert(!typeChecks("""TextRun("raw", Tone.Normal)"""))
    assert(!typeChecks("""Line.plain("ok").spans.head.copy(text = "raw")"""))
  }

  "JT.inspect R2 slicing and padding preserve printable cells across styled spans" in {
    val line = Line.plain("a\u001b[", Tone.Active) ++ Line.plain("2J\n界!", Tone.Failure)
    val result = line.drop(Columns(1)).clip(Columns(6)).pad(Columns(8))
    assert(result.text == "?[2J??  ")
    assert(result.spans.map(_.tone) == Vector(Tone.Active, Tone.Failure, Tone.Normal))
    assert(result.spans.map(_.text.width) == Vector(Columns(2), Columns(4), Columns(2)))
  }

  "JT.watch R3 plain data cannot add lines, color or terminal escapes" in {
    val summary = view.summary(Board.start("x\n\u001b[2J\u009b\t\u007f界"))
    assert(summary.text == "Build\n[queued] x??[2J????")
    assert(summary.fit(Viewport(Columns(-1), Rows(1))).text.isEmpty)
    assert(summary.fit(Viewport(Columns(1), Rows(-1))).lines.isEmpty)
  }
end ViewTest

class ViewLaws extends PropertyTest[Any]:
  override def numSamples = 120
  override def nonRandomSeed = 128L

  "JT.inspect R2 sanitization keeps printable ASCII and replaces every other cell" - forAll(
    Gen.int
  ) { seed =>
    val c = seed.toChar
    val input = " \u001f~\u007f" + c
    val cells = PrintableCells.sanitize(input)
    val expected = if c >= ' ' && c <= '~' then c else '?'
    assert(cells.value == " ?~?" + expected)
    assert(cells.width == Columns(input.length))
    assert(PrintableCells.sanitize(cells.value) == cells)
  }

  "JT.inspect R2 clipping retains focus and respects both dimensions" - forAll(Gen.int) { seed =>
    val size = Viewport(Columns(seed & 63), Rows((seed >>> 6) & 15))
    val board = (1 to ((seed >>> 10) & 15)).foldLeft(Board.start(0, (1 to 15)*))((b, _) =>
      b.navigate(Navigation.Next)
    )
    val lines = ProgressView[Int]("Tasks", _.toString, _ => View.empty).render(board, size).lines
    assert(lines.size <= size.rows.count)
    assert(lines.forall(_.text.length <= size.columns.count))
    if size.rows.count > 0 && size.columns.count > 0 then
      assert(lines.count(_.text.startsWith(">")) == 1)
    assert(lines.forall(_.text.forall(c => c >= ' ' && c <= '~')))
  }
end ViewLaws
