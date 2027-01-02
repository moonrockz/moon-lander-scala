package moonrockz.lander.hosting.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** Public host contract. Record load and command calls in a separate effect. */
abstract class HostContract extends Test[Any]:
  def host: Host

  private val app = must(AppName.parse("hello"))
  private val key = must(KeyPath.parse("greeting.name"))
  private val expected = Vector(
    HostEvent.Source(app, key, Origin.Defaults),
    HostEvent.Started(app),
    HostEvent.Stopping(app),
    HostEvent.Stopped(app)
  )
  private enum Call:
    case Load(selection: Selection)
    case Invoke

  private def observe(
      args: Vector[String],
      loadResult: Result[ConfigError, String] = Result.succeed("sentinel")
  )(
      command: => Unit < Abort[CommandError]
  ) =
    val program = host.execute[String, Emit[Call]](app, args) { selection =>
      Emit.value[Call](Call.Load(selection)).map { _ =>
        Abort.get(loadResult).map(text => Bound(text, Map(key -> Origin.Defaults)))
      }
    }(_ => Emit.value[Call](Call.Invoke).map(_ => command))
    val (calls, (events, exit)) = Emit.run[Call](Emit.run[HostEvent](program)).eval
    (calls.toVector, events.toVector, exit)

  "R5 Help and usage never load, start or invoke" in {
    for args <- Vector(Vector("-h"), Vector("--help"), Vector("-h", "--help")) do
      observe(args)(()) match
        case (calls, events, Exit.Help(page)) =>
          assert(calls.isEmpty && events.isEmpty && page.usage == "Usage: hello [options]")
        case other => fail(other.toString)
    for args <- Vector(
        Vector("--bad"),
        Vector("--config"),
        Vector("--config="),
        Vector("--config", " "),
        Vector("--config", "--help"),
        Vector("extra"),
        Vector("--config=a.toml", "--config=b.toml")
      )
    do
      observe(args)(()) match
        case (calls, events, Exit.Usage(_)) => assert(calls.isEmpty && events.isEmpty)
        case other => fail(other.toString)
  }
  "R6 Each selection loads and invokes once with a value-free lifetime" in {
    for (args, selection) <- Vector(
        Vector.empty[String] -> Selection.ImplicitFile,
        Vector("--config=x.toml") -> Selection.ExplicitFile("x.toml"),
        Vector("--config", "x.toml") -> Selection.ExplicitFile("x.toml")
      )
    do
      val (calls, events, exit) = observe(args)(())
      assert(calls == Vector(Call.Load(selection), Call.Invoke))
      assert(events == expected)
      assert(!events.toString.contains("sentinel"))
      assert(exit == Exit.Success)
  }
  "R6 Command failures and exceptions end the lifetime once" in {
    val failed = observe(Vector.empty)(Abort.fail(CommandError.Failed))
    val thrown = observe(Vector.empty)(throw new IllegalStateException("sentinel"))
    assert(
      failed == (
        Vector(Call.Load(Selection.ImplicitFile), Call.Invoke),
        expected,
        Exit.CommandFailed
      )
    )
    assert(thrown == failed)
  }
  "R7 Binding failure does not start the command" in {
    val error = ConfigError.WrongType(key, Origin.Defaults)
    val result = observe(Vector.empty, Result.fail(error))(())
    assert(
      result == (
        Vector(Call.Load(Selection.ImplicitFile)),
        Vector.empty,
        Exit.ConfigurationFailed(error)
      )
    )
  }
  "R7 A loader panic is a safe configuration failure" in {
    val result = observe(Vector.empty, Result.Panic(new IllegalStateException("sentinel")))(())
    assert(
      result == (
        Vector(Call.Load(Selection.ImplicitFile)),
        Vector.empty,
        Exit.ConfigurationFailed(ConfigError.LoadFailed)
      )
    )
    assert(!result.toString.contains("sentinel"))
  }
end HostContract
