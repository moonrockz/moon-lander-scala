package moonrockz.lander.programs

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.LogDirectory
import moonrockz.lander.testkit.must

class ProgramTest extends Test[Any]:
  private val logs = must(LogDirectory.fromAbsolute(must(AbsolutePath.parse("/var/logs"))))

  "R613 each program is read back from its arguments" in {
    val shown = Scenario.values.toVector.map(Program.Show(_, logs))
    val owned = OwnerMode.values.toVector.map(Program.Own(_, logs, "from the owner"))
    val hosted = HostScenario.values.toVector.map(Program.Host(_, logs))
    val completed = CompletionScenario.values.toVector.map(Program.Complete(_, logs))
    val configured = ConfiguredScenario.values.toVector.map(Program.Configure(_, logs))
    val all = shown ++ owned ++ hosted ++ completed ++ configured
    assert(all.map(_.arguments.head).distinct.size == all.size)
    all.foreach { program =>
      assert(Program.parse(program.arguments) == Result.succeed(program), program.toString)
    }
  }

  "R613 arguments that are no program are refused" in {
    val shape = Vector(
      Vector.empty,
      Vector("standalone"),
      Vector("unknown", "/var/logs"),
      Vector("hold", "/var/logs"),
      Vector("standalone", "/var/logs", "more"),
      Vector("once", "/var/logs", "text", "more")
    )
    shape.foreach { arguments =>
      assert(
        Program.parse(arguments) == Result.fail(Program.Invalid.Shape),
        arguments.mkString(" ")
      )
    }
    assert(
      Program.parse(Vector("quiet", "var/logs")) ==
        Result.fail(Program.Invalid.Directory("var/logs"))
    )
  }
end ProgramTest
