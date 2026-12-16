package moonrockz.lander.hosting.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*

/** Black-box contract for hosts that register deployment selection flags. */
abstract class SelectorContract extends Test[Any]:
  def host: DiscoveryHost
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private val opts =
    DiscoveryOptions(environments = Some(EnvironmentPolicy()), profiles = Some(ProfilePolicy()))
  private enum Call:
    case Load(opts: DiscoveryOptions)
    case Note(message: String)
  private def observe(args: Vector[String], options: DiscoveryOptions = opts) =
    val program =
      host.discover[Unit, Emit[Call]](app, args, options)(msg => Emit.value[Call](Call.Note(msg))) {
        selected =>
          Emit.value[Call](Call.Load(selected)).map(_ => Bound((), Map.empty))
      }(_ => ())
    val (calls, (events, exit)) = Emit.run[Call](Emit.run[HostEvent](program)).eval
    (calls.toVector, events.toVector, exit)
  "R26 Invalid options and help short circuit all loading" in {
    for input <- List(
        "--profiles=",
        "--profiles a,,b",
        "--profiles A",
        "--profiles",
        "--profiles a --no-profiles",
        "--no-profiles --profiles=a",
        "--environment A --environment=B"
      )
    do assert(observe(input.split(" ").toVector) == (Vector.empty, Vector.empty, Exit.Usage))
    for (value, rule) <- List("Local" -> "reserved name", "" -> "empty name") do
      val error = ConfigError.Control("--environment", "environment", rule)
      assert(
        observe(Vector("--environment=" + value)) == (
          Vector.empty,
          Vector.empty,
          Exit.InvalidOption(error)
        )
      )
    assert(
      observe(Vector("--profiles", "metrics", "--help")) == (Vector.empty, Vector.empty, Exit.Help)
    )
  }
  "R26 Parse once in order and report ignored flags without enabling policy" in {
    val (calls, _, exit) = observe(
      Vector("--profiles", "a, b", "--profiles=c", "--environment=Prod", "--config", "x.toml")
    )
    assert(exit == Exit.Success)
    val names = Vector("a", "b", "c").map(ProfileName.parse(_).getOrElse(fail("name")))
    assert(
      calls == Vector(
        Call.Load(
          opts.copy(
            primary = Selection.ExplicitFile("x.toml"),
            environment = Some(EnvironmentName.parse("Prod").getOrElse(fail("env"))),
            selection = SelectionMode.Selected(names)
          )
        )
      )
    )
    assert(
      observe(Vector("--profiles=a"), DiscoveryOptions())._1 == Vector(
        Call.Note("Profile selection ignored because profiles are off"),
        Call.Load(DiscoveryOptions())
      )
    )
  }
end SelectorContract
