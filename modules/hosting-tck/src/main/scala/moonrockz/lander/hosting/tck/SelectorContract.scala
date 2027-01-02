package moonrockz.lander.hosting.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** Black-box contract for hosts that register deployment selection flags. */
abstract class SelectorContract extends Test[Any]:
  def host: DiscoveryHost
  private val app = must(AppName.parse("check"))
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
    do
      observe(input.split(" ").toVector) match
        case (calls, events, Exit.Usage(_)) => assert(calls.isEmpty && events.isEmpty)
        case other => fail(other.toString)
    for (value, rule) <- List("Local" -> "reserved name", "" -> "empty name") do
      val error = ConfigError.Control("--environment", "environment", rule)
      observe(Vector("--environment=" + value)) match
        case (calls, events, Exit.Usage(UsageError(problem, _))) =>
          assert(calls.isEmpty && events.isEmpty)
          assert(problem == UsageProblem.Configuration(error), problem.toString)
        case other => fail(other.toString)
    observe(Vector("--profiles", "metrics", "--help")) match
      case (calls, events, Exit.Help(_)) => assert(calls.isEmpty && events.isEmpty)
      case other => fail(other.toString)
  }
  "R26 Parse once in order and report ignored flags without enabling policy" in {
    val (calls, _, exit) = observe(
      Vector("--profiles", "a, b", "--profiles=c", "--environment=Prod", "--config", "x.toml")
    )
    assert(exit == Exit.Success)
    val names = Vector("a", "b", "c").map(text => must(ProfileName.parse(text)))
    assert(
      calls == Vector(
        Call.Load(
          opts.copy(
            primary = Selection.ExplicitFile("x.toml"),
            environment = Some(must(EnvironmentName.parse("Prod"))),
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
