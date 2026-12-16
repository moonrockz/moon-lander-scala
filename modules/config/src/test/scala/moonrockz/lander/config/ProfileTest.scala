package moonrockz.lander.config

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.AppName

class ProfileTest extends Test[Any]:
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private def name(s: String) = ProfileName.parse(s).getOrElse(sys.error("name"))
  private val fallback = name("development")
  private val options = DiscoveryOptions(
    environments =
      Some(EnvironmentPolicy(Some(EnvironmentName.parse("Dev").getOrElse(sys.error("env"))))),
    profiles = Some(ProfilePolicy(fallback = Vector(fallback)))
  )
  private def run(
      env: Map[String, String],
      opts: DiscoveryOptions = options,
      file: Map[String, Value] = Map.empty
  ) =
    Discovery
      .resolve(
        app,
        opts,
        RunSnapshot(env, Map("check.toml" -> Result.succeed(file)), complete = true)
      )
      .map {
        case LoadStep.Done(s) => s
        case _ => sys.error("complete snapshot")
      }
  "R20 and R23 Checked names preserve case and enforce each boundary" in {
    for s <- List("a", "a" * 64, "a-b_c9") do
      assert(ProfileName.parse(s).map(_.value) == Result.succeed(s))
    for s <- List("", "A", "a" * 65, "a.b", "a/b", "1abc", "a\\b", "a ", "_x", "a\n") do
      assert(ProfileName.parse(s).isFailure)
    for s <- List("", ".", "prod.test", "a/b", "a\\b", "A\n", "\u007f", "uSER", "LOCAL") do
      assert(EnvironmentName.parse(s).isFailure)
    assert(EnvironmentName.parse("Production").map(_.value) == Result.succeed("Production"))
    assert(
      Discovery.resolve(app, options, RunSnapshot(Map("CHECK_ENVIRONMENT" -> "Local"))) == Result
        .fail(ConfigError.Control("CHECK_ENVIRONMENT", "environment", "reserved name"))
    )
  }
  "R20 and R22 Missing, blank, explicitly empty and disabled selectors differ" in {
    val key = "CHECK_PROFILES"
    for env <- List(Map.empty[String, String], Map("CHECK_ENVIRONMENT" -> "")) do
      val s = run(env).getOrElse(fail("resolve"))
      assert(s.environment.map(_.value) == Some("Dev"))
      assert(s.profiles.exists(_.active == Vector(fallback)))
    val inc = Value.Elements(Vector(Value.Text("common")))
    val base = Map(
      "profiles" -> Value.Table(
        Map("active" -> Value.Elements(Vector.empty), "default" -> inc, "include" -> inc)
      )
    )
    assert(
      run(Map.empty, file = base)
        .getOrElse(fail("base"))
        .profiles
        .exists(r => r.roots.isEmpty && r.active == Vector(name("common")))
    )
    val disabled = run(Map(key -> " \t\n\r\f\u000b"), file = base).getOrElse(fail("disable"))
    assert(disabled.profiles.exists(r => r.active.isEmpty && r.selector == Selector.Disabled(key)))
    for raw <- List(",", "a,", ",a", "a, ,b", "a,,b", "b,UP") do
      assert(run(Map(key -> raw)).isFailure)
      val explicit = options.copy(selection = SelectionMode.Selected(Vector.empty))
      assert(
        run(Map(key -> raw), explicit, base)
          .getOrElse(fail("masked"))
          .profiles
          .exists(_.active == Vector(name("common")))
      )
    assert(
      run(Map(key -> "\t a\r,\u000bb\f "))
        .getOrElse(fail("trim"))
        .profiles
        .exists(_.roots == Vector(name("a"), name("b")))
    )
  }
  "R22 and R23 Off preserves ordinary keys, disabled strips them, enabled rejects generic controls" in {
    val field = KeyPath.parse("profiles").getOrElse(fail("key"))
    val base = Map("profiles" -> Value.Whole(42))
    val off = run(Map.empty, DiscoveryOptions(), base).getOrElse(fail("off"))
    assert(off.profiles.isEmpty && off.section(field).exists(_.value == Value.Whole(42)))
    for k <- List("CHECK_PROFILES__ACTIVE", "check___Profiles__ACTIVE") do
      assert(run(Map(k -> "x")).isFailure)
      val s = run(Map(k -> "x"), options.copy(selection = SelectionMode.Disabled), base)
        .getOrElse(fail("disabled"))
      assert(s.section(field).isEmpty && s.environment.nonEmpty)
  }
  "R21 and R25 A complete tree can report all 128 missing files" in {
    val names = Vector.tabulate(128)(i => name("a" + i))
    val opts = options.copy(selection = SelectionMode.Selected(names))
    val s = run(Map.empty, opts).getOrElse(fail("snapshot"))
    assert(s.candidates.size == 130)
    assert(s.profiles.exists(_.active == names))
  }
  "R23 Only the primary may contribute controls, including when defaults exist" in {
    val key = KeyPath.parse("profiles.active").getOrElse(fail("key"))
    val input = RunSnapshot(complete = true, defaults = Map(key -> "metrics"))
    assert(
      Discovery.resolve(app, options, input) == Result.fail(
        ConfigError.Control("defaults", "profiles.active", "requires standard primary")
      )
    )
    for (opts, expected) <- List(
        DiscoveryOptions() -> true,
        options.copy(selection = SelectionMode.Disabled) -> false
      )
    do
      Discovery.resolve(app, opts, input) match
        case Result.Success(LoadStep.Done(s)) => assert(s.section(key).isDefined == expected)
        case _ => fail("expected completed load")
  }
end ProfileTest
