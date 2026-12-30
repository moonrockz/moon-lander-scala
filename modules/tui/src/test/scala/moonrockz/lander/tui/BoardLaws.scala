package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*

class BoardLaws extends PropertyTest[Any]:
  override def numSamples = 160
  override def nonRandomSeed = 127L

  "JT.watch R1 arbitrary late updates preserve focus and the first outcome" - forAll(Gen.int) {
    seed =>
      val initial = Board.start("build", "test", "build").navigate(Navigation.Next)
      val states =
        Vector(Status.Queued, Status.Running("compiling"), Status.Done, Status.Failed("timeout"))
      val events = Vector.tabulate(16)(i => states((seed >>> (i * 2)) & 3))
      val end = events.foldLeft(initial)((b, state) => b.update(Update("build", state)))
      val expected = events
        .find(_.finished)
        .orElse(events.reverse.find(_ != Status.Queued))
        .getOrElse(Status.Queued)
      assert(end.selected == Update("test", Status.Queued))
      assert(end.entries == Vector(Update("build", expected), end.selected))
      assert(!end.finished)
  }

  "JT.inspect R2 navigation clamps at both ends and preserves order" - forAll(Gen.int) { seed =>
    val initial = Board.start(0, 1, 2)
    val moves = Vector.tabulate(32)(i =>
      if ((seed >>> i) & 1) == 0 then Navigation.Next else Navigation.Previous
    )
    val end = moves.foldLeft(initial)(_.navigate(_))
    val index =
      moves.foldLeft(0)((i, m) => if m == Navigation.Next then (i + 1).min(2) else (i - 1).max(0))
    assert(end.entries == initial.entries)
    assert(end.selected.key == index)
    assert(end.update(Update(3, Status.Done)).entries == end.entries)
  }
end BoardLaws
