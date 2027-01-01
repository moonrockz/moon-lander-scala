package moonrockz.lander.acceptance

import kyo.test.*
import moonrockz.lander.tui.*
import moonrockz.lander.tui.app.*
import moonrockz.lander.tui.demo.Gallery

class GalleryTest extends Test[Any]:
  private val wide = Viewport(Columns(86), Rows(20))
  private val narrow = Viewport(Columns(31), Rows(12))
  private val start = TestApp(Gallery.app, wide)
  private def open(number: Char) = start.press(Key.Text(number))

  "R28 JGallery.browse search jumps to a live preview and Escape returns to the compact list" in {
    val lookup = start.press(Key.Text('/'))
    val grid =
      "grid".foldLeft(lookup)((app, c) => app.press(Key.Text(c))).press(Key.Enter).resize(narrow)
    assert(grid.focus.contains(Id("preview")) && grid.text.contains("Goldstone"), grid.text)
    assert(!grid.text.contains("Components"))
    val list = grid.press(Key.Escape)
    assert(list.text.contains("Components") && list.press(Key.Tab).text == grid.text)
    assert(list.press(Key.Text('q')).stopped)
  }

  "R29 JGallery.theme palettes change styled frames without resetting the table or detail dialog" in {
    val table = open('1').press(Key.Down)
    val changed = table.press(Key.Text('t'))
    assert(changed.snapshot.frame.lines.tail != table.snapshot.frame.lines.tail)
    val detail = changed.press(Key.Enter).press(Key.Text('q'))
    assert(
      detail.focus.contains(Id("detail")) && detail.text.contains("Canberra   X band"),
      detail.text
    )
    val closed = detail.press(Key.Escape)
    assert(closed.focus == table.focus)
    assert(closed.press(Key.Text('t')).press(Key.Text('t')).snapshot == table.snapshot)
    val custom = TestApp(Gallery.application(Theme.dark.copy(heading = Style.bold)), wide)
    assert(
      (1 to 4).foldLeft(custom)((app, _) => app.press(Key.Text('t'))).snapshot == custom.snapshot
    )
  }

  "R29 JGallery.try grid editing owns all shortcuts through resize, save and cancellation" in {
    val grid = open('2')
    val draft =
      grid.press(Key.Text('e')).press(Key.Text('q')).press(Key.Text('/')).press(Key.Text('t'))
    val restored = draft.resize(Viewport(Columns(0), Rows(0))).press(Key.Text('q')).resize(wide)
    assert(restored.press(Key.Escape).snapshot == grid.snapshot)
    val saved = restored.press(Key.Enter)
    assert(saved.text.contains("Goldstoneq/t"), saved.text)
    assert(saved.press(Key.Text('/')).press(Key.Escape).snapshot == saved.snapshot)
    assert(saved.press(Key.Text('q')).stopped)
  }

  "R29 JGallery.try a blank name keeps the editor open until corrected or cancelled" in {
    val grid = open('2')
    val empty =
      "Goldstone".foldLeft(grid.press(Key.Text('e')))((app, _) => app.press(Key.Backspace))
    val rejected = empty.press(Key.Text(' ')).press(Key.Enter)
    assert(rejected.text.contains("Name required"), rejected.text)
    assert(rejected.press(Key.Escape).snapshot == grid.snapshot)
    val saved = rejected.press(Key.Backspace).press(Key.Text('Q')).press(Key.Enter)
    assert(saved.press(Key.Enter).text.contains("Q   Ka band"))
  }

  "R29 JGallery.try collapse a branch and replay a failed transfer" in {
    val tree = open('3')
    assert(tree.text.contains("Solar") && !tree.press(Key.Left).text.contains("Solar"))
    val ready = open('4')
    val failed = ready.press(Key.Enter).press(Key.Enter)
    assert(failed.text.contains("Signal lost"), failed.text)
    val done = failed.press(Key.Enter).press(Key.Enter)
    assert(done.text.contains("Map verified") && done.text.contains("3/3 complete"))
    assert(done.press(Key.Enter).snapshot == ready.snapshot)
  }

  "R29 JGallery.try edit one tab, cancel another and keep quit local to the input" in {
    val form = open('5')
    val craft = form.press(Key.Text(']')).press(Key.Enter).press(Key.Text('q')).press(Key.Enter)
    assert(craft.text.contains("Lunaq"), craft.text)
    val pilot = craft.press(Key.Text('['))
    assert(
      pilot.text
        .contains("Nova") && pilot.press(Key.Enter).press(Key.Escape).snapshot == pilot.snapshot
    )
  }

  "R29 JGallery.try jump between diff sections and choose a menu command" in {
    val diff = open('6')
    assert(diff.press(Key.Text(']')).snapshot != diff.snapshot)
    val menu = open('7').press(Key.Enter)
    assert(menu.text.contains("Next theme") && !menu.press(Key.Text('q')).stopped, menu.text)
    assert(menu.press(Key.Enter).text.contains("Midnight"))
    assert(menu.press(Key.Escape).snapshot == open('7').snapshot)
  }

  "R28 JGallery.browse each example stays reachable and bounded on resize" in {
    Gallery.Sample.values.foreach { sample =>
      val app = open(('1' + sample.ordinal).toChar)
      for size <- Seq(wide, narrow, Viewport(Columns(6), Rows(2)), Viewport(Columns(1), Rows(1))) do
        val small = app.resize(size)
        assert(small.focus.contains(Id("preview")) && small.conflicts.isEmpty, sample.toString)
        assert(small.text.linesIterator.size <= size.rows.count)
        assert(small.text.linesIterator.forall(_.length <= size.columns.count))
        assert(small.press(Key.Tab).focus.contains(Id("catalog")))
    }
    succeed
  }
end GalleryTest
