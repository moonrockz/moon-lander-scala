package moonrockz.lander.tui

import moonrockz.lander.tui.app.{View as Ui, *}
import kyo.test.*
import kyo.test.prop.*

class AppLaws extends PropertyTest[Any]:
  override def numSamples = 150
  override def nonRandomSeed = 391L
  private val screen = Viewport(Columns(30), Rows(5))
  private val counter = App[Int, Int](
    0,
    (s, m) => if m == 0 then Action.Exit(s) else Action.Continue(s + m),
    s => Ui.column(Kit.button(Id("one"), s.toString, 1), Kit.button(Id("two"), "Two", 2)),
    _ => false,
    _ => View.empty
  )

  "JA.watch R5 exit absorbs all later messages, input and resizes" - forAll(Gen.int) { n =>
    val stopped = TestApp(counter, screen).send(n).send(0)
    val end = stopped.send(1).press(Key.Tab).resize(Viewport(Columns(2), Rows(1)))
    assert(end.stopped && end.state == n && end.snapshot == stopped.snapshot)
  }

  "JA.focus R8 reversing traversal preserves the active target across updates" - forAll(Gen.int) {
    seed =>
      val start = TestApp(counter, screen)
      val next = (0 until (seed & 15)).foldLeft(start)((a, _) => a.press(Key.Tab))
      assert(next.press(Key.BackTab).press(Key.Tab).send(1).focus == next.focus)
      assert(next.press(Key.Enter).state == 1 + (seed & 1))
  }
end AppLaws

class LayoutLaws extends PropertyTest[Any]:
  override def numSamples = 140
  override def nonRandomSeed = 823L
  "JA.watch R6 constrained layouts fit both axes across resizes" - forAll(Gen.int) { seed =>
    val size = Viewport(Columns(seed & 63), Rows((seed >>> 6) & 31))
    val layout = Ui.column(
      Ui.text("title"),
      Ui.row(
        Ui.text("left").width(Columns((seed >>> 12) & 63)),
        Kit.progress(Vector(Status.Running("a")))
      ).border("work"),
      Ui.text("bottom")
    )
    val app =
      App[Unit, Unit]((), (_, _) => Action.Exit(()), _ => layout, _ => true, _ => View.empty)
    val frame = TestApp(app, size).snapshot.frame
    assert(frame.lines.size <= size.rows.count)
    assert(frame.lines.forall(_.text.length <= size.columns.count))
  }
end LayoutLaws
