package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import moonrockz.lander.acceptance.{HelloProcess, Output}

final class TuiSteps extends ScalaDsl with EN:
  private var result = Option.empty[Output]

  private def capture(args: Vector[String]): Unit =
    result = Some(
      HelloProcess.inDirectory(dir =>
        HelloProcess(
          dir,
          args,
          env = Map("TERM" -> "xterm"),
          main = "moonrockz.lander.tui.demo.Toolchain"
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
end TuiSteps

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
