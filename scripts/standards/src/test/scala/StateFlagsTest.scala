package moonrockz.standards

import kyo.test.*

class StateFlagsTest extends Test[Any]:
  private def names(source: String): Vector[String] = StateFlags.scan("A.scala", source).map(_.name)

  "atomic flags are state in each form that the sources use" in {
    assert(names("      connectedFlag <- AtomicBoolean.init(false)") == Vector("connectedFlag"))
    assert(names("    private val open = new AtomicBoolean(true)") == Vector("open"))
    assert(names("    private val closed = new JAtomicBoolean(false)") == Vector("closed"))
    assert(names("  val done: AtomicBoolean = AtomicBoolean.Unsafe.init(false)") == Vector("done"))
    assert(names("  ready <- AtomicRef.init(false)") == Vector("ready"))
    assert(names("  val ready = new AtomicReference[Boolean](true)") == Vector("ready"))
  }

  "boolean fields are state" in {
    assert(names("  private var frozen = false") == Vector("frozen"))
    assert(names("  @volatile private[actors] var admitted = true") == Vector("admitted"))
    assert(
      names("private final class Cursor(\n    var dotted: Boolean = false,") == Vector("dotted")
    )
    assert(
      names(
        "object A:\n  final class B(\n      x: Int\n  ) extends C:\n    var open = true"
      ) == Vector("open")
    )
    assert(names("  val link = new Link:\n    var open: Boolean = true") == Vector("open"))
  }

  "a variable of a method is not state, with a type or without one" in {
    val source =
      """final class Reader(input: String):
        |  private var ended: Boolean = false
        |
        |  def read(
        |      from: Int
        |  ): Int =
        |    var done: Boolean = false
        |    // A nested block.
        |    while !done do
        |      var quoted = false
        |      done = true
        |    from
        |
        |  var closed: Boolean = false
        |""".stripMargin
    assert(names(source) == Vector("ended", "closed"))
  }

  "a local loop variable, a comment, an import, a parameter and other state are not flags" in {
    assert(names("  def f: Int =\n    var done = false").isEmpty)
    assert(names("  // private var frozen = false").isEmpty)
    assert(names("  * private var frozen = false").isEmpty)
    assert(names("import kyo.AtomicBoolean").isEmpty)
    assert(names("  def f(expired: AtomicBoolean, detailed: Boolean = false)").isEmpty)
    assert(names("  phase <- AtomicRef.init(Phase.Open)").isEmpty)
    assert(names("  private var count = 0 // private var x = false").isEmpty)
  }

  "a reason counts on the line of the flag and in the comment just above it" in {
    val above = "// two-state: released once\nprivate val released = new AtomicBoolean(false)"
    val block = "/** Held.\n  * two-state: held or not\n  */\nprivate var held = true"
    val same = "private var held = true // two-state: held or not"
    assert(StateFlags.scan("A.scala", above).map(_.reason) == Vector(Reason.Given("released once")))
    assert(StateFlags.scan("A.scala", block).map(_.reason) == Vector(Reason.Given("held or not")))
    assert(StateFlags.scan("A.scala", same).map(_.reason) == Vector(Reason.Given("held or not")))
  }

  "an empty reason, and a reason that belongs to a different line, do not count" in {
    val empty = "// two-state:\nprivate var held = true"
    val apart = "// two-state: held or not\nval x = 1\nprivate var held = true"
    val text = "private var held = true; val s = \"two-state: held\""
    Vector(empty, apart, text).foreach(source =>
      assert(StateFlags.scan("A.scala", source).map(_.reason) == Vector(Reason.Missing))
    )
  }

  private val flag = Flag("A.scala", "held", 3, Reason.Missing)
  private val explained = flag.copy(reason = Reason.Given("held or not"))

  "a new flag fails, and a known or an explained one passes" in {
    assert(StateFlags.check(Vector(flag), "# none\n") == Vector(Problem.Unexplained(flag)))
    assert(StateFlags.check(Vector(flag), "# known\nA.scala held\n").isEmpty)
    assert(StateFlags.check(Vector(explained), "").isEmpty)
    val second = flag.copy(line = 9)
    assert(
      StateFlags.check(Vector(flag, second), "A.scala held") == Vector(Problem.Unexplained(second))
    )
  }

  "the list only gets shorter: an entry without an open flag fails" in {
    val stale = Vector(Problem.Stale(Known("A.scala", "held")))
    assert(StateFlags.check(Vector.empty, "A.scala held") == stale)
    assert(StateFlags.check(Vector(explained), "A.scala held") == stale)
    assert(StateFlags.check(Vector.empty, "A.scala") == Vector(Problem.Malformed("A.scala")))
  }

  "the flags of the hub session that this check was written for are found" in {
    val source =
      """      connectedFlag <- AtomicBoolean.init(false)
        |      closingFlag <- AtomicBoolean.init(false)
        |""".stripMargin
    assert(StateFlags.check(StateFlags.scan("HubRuntime.scala", source), "").size == 2)
  }
end StateFlagsTest
