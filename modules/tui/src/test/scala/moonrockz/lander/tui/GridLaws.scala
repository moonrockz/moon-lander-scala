package moonrockz.lander.tui

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.tui.app.{View as Ui, *}

private object GridFixture:
  final case class Job(name: String, rank: Int, note: String = "ok")
  type Model = Grid[Job, String]
  val jobs = Vector(Job("build", 10), Job("test", 2), Job("ship", 4))
  val model = Grid(jobs, (j: Job) => j.name)(
    Grid.Field[Job]("Name", _.name, Columns(8)),
    Grid
      .Field[Job]("Rank", _.rank.toString, Columns(7))
      .sortBy(_.rank)
      .editable((job, text) =>
        text.toIntOption.map(n => job.copy(rank = n)).toRight("Expected number")
      ),
    Grid
      .Field[Job]("Note", _.note, Columns(6))
      .editable((job, text) => Right(job.copy(note = text)))
  ).freeze(Columns(1))

  def mount(initial: Model = model) =
    val app = App[Model, Option[Model]](
      initial,
      (s, m) => m.fold[Action[Model]](Action.Exit(s))(Action.Continue.apply),
      state =>
        Ui.column(
          Kit.grid[Job, String, Option[Model]](Id("jobs"), state)(Some.apply, _ => None),
          Kit.button(Id("exit"), "Exit", None)
        ),
      _ => true,
      _ => View.empty,
      (_, k) => Option.when(k == Key.Text('q'))(None)
    )
    TestApp(app, Viewport(Columns(32), Rows(8)))
end GridFixture

class GridLaws extends PropertyTest[Any]:
  import GridFixture.*
  override def nonRandomSeed = 1703L
  override def numSamples = 120

  "JA.grid R10 sorting preserves identity and marks at every position" - forAll(Gen.int) { n =>
    val i = (n & 7) % jobs.size
    val start = (0 until i).foldLeft(mount())((s, _) => s.press(Key.Down))
    val marked = start.press(Key.Text(' ')).press(Key.Right)
    val asc = marked.press(Key.Text('s'))
    val desc = asc.press(Key.Text('s'))
    assert(asc.state.rows.map(_.rank) == Vector(2, 4, 10))
    assert(desc.state.rows.map(_.rank) == Vector(10, 4, 2))
    assert(desc.state.current == Some(jobs(i)))
    assert(desc.state.marked == Set(jobs(i).name))
    assert(desc.press(Key.Text(' ')).state.marked.isEmpty)
  }

  "JA.grid R9 R10 windows stay bounded and keep the active cell at tiny sizes" - forAll(Gen.int) {
    n =>
      val size = Viewport(Columns(n & 31), Rows((n >>> 5) & 15))
      val data = model.replace(jobs.updated(2, jobs(2).copy(note = "xyz")))
      val state =
        mount(data).press(Key.Right).press(Key.Right).press(Key.Down).press(Key.Down).state
      val app = App[Model, Model](
        state,
        (_, m) => Action.Continue(m),
        s =>
          Ui.grid(Vector(Ui.Track.Flex), Vector(Ui.Track.Flex))(
            Kit.grid(Id("grid"), s)(identity, _ => s)
          ),
        _ => true,
        _ => View.empty
      )
      val frame = TestApp(app, size).snapshot.frame
      assert(
        frame.lines.size <= size.rows.count && frame.lines.forall(
          _.text.length <= size.columns.count
        )
      )
      assert(size.rows.count == 0 || size.columns.count == 0 || frame.text.contains("x"))
  }

  "JA.grid R11 cancelling a draft preserves all data" - forAll(Gen.int) { n =>
    val start = mount().press(Key.Right).press(Key.Text('e'))
    val draft = n.toString.foldLeft(start)((s, c) => s.press(Key.Text(c)))
    val end = draft.press(Key.Escape)
    assert(end.state.rows == jobs && end.state.draft.isEmpty)
  }
end GridLaws
