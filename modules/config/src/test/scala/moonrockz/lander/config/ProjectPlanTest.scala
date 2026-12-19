package moonrockz.lander.config

import kyo.Result
import kyo.test.*
import moonrockz.lander.core.AppName

class ProjectPlanTest extends Test[Any]:
  private def path(name: String) = VirtualPath.parse(name).getOrElse(sys.error("path"))
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val primary = path("/workspace/acme.toml")
  private val server = KeyPath.parse("server").getOrElse(sys.error("key"))
  private def fields(port: Int) = Map(
    "server" -> Value.Table(Map("port" -> Value.Whole(port.toLong)))
  )
  private val lower = path("/defaults/acme.toml")
  private val plan = ProjectPlan(
    app,
    primary,
    before = Vector(lower),
    variables = Map("ACME_SERVER__PORT" -> "8000"),
    overrides = fields(9000)
  )

  "R51 R57 preserve precedence and refuse an invalid lower layer" in {
    val empty = Snapshot.empty(Budgets.standard)
    val broken = empty
      .reply(Request.ReadFile(lower), Answer.Document(Result.fail(FileProblem.InvalidToml)))
      .getOrElse(fail("reply"))
    assert(
      ProjectPlan.resolve(plan, broken) == Result.fail(
        ConfigError.File(lower.value, FileProblem.InvalidToml)
      )
    )
    val snapshot = Vector(lower, primary).foldLeft(empty)((s, p) =>
      s.reply(Request.ReadFile(p), Answer.Document(Result.succeed(fields(7000))))
        .getOrElse(fail("reply"))
    )
    ProjectPlan.resolve(plan, snapshot).getOrElse(fail("resolve")) match
      case ProjectStep.Need(_) => fail("unexpected read")
      case ProjectStep.Done(config) =>
        assert(config.reports == Vector(lower.value, primary.value, "none"))
        val port = config.section(server).get.fields("port")
        assert(port.value == Value.Whole(9000) && port.origin.contains(Origin.Explicit))
  }
  "R51 both workspace candidates are reported with exact names" in {
    val root = path("/workspace")
    assert(
      ProjectPlan.candidates(app, root, Vector("acme.toml"), Vector("acme.toml")) ==
        Result.fail(ConfigError.Ambiguous(Vector(primary.value, "/workspace/.acme/acme.toml")))
    )
  }
  "R51 environment overlays are adjacent and earlier than variables" in {
    val prod = path("/workspace/acme.prod.toml")
    val ready = Vector(primary, prod).foldLeft(Snapshot.empty(Budgets.standard)) { (s, p) =>
      s.reply(Request.ReadFile(p), Answer.Document(Result.succeed(fields(10))))
        .getOrElse(fail("reply"))
    }
    val env = Map("ACME_ENVIRONMENT" -> "prod", "ACME_SERVER__PORT" -> "9090")
    val request = ProjectPlan(
      app,
      primary,
      DiscoveryOptions(environments = Some(EnvironmentPolicy())),
      variables = env
    )
    ProjectPlan.resolve(request, ready).getOrElse(fail("load")) match
      case ProjectStep.Need(_) => fail("extra read")
      case ProjectStep.Done(settings) =>
        assert(settings.reports == Vector(primary.value, prod.value))
        assert(
          settings
            .section(server)
            .get
            .fields("port")
            .origin
            .contains(Origin.Environment("ACME_SERVER__PORT"))
        )
  }
  "R51 profile controls cannot return through defaults on replay" in {
    val controls = KeyPath.parse("profiles.active").getOrElse(fail("key"))
    val request = ProjectPlan(
      app,
      primary,
      DiscoveryOptions(profiles = Some(ProfilePolicy()), selection = SelectionMode.Disabled),
      defaults = Map(controls -> "unused")
    )
    val ready = Snapshot
      .empty(Budgets.standard)
      .reply(Request.ReadFile(primary), Answer.Document(Result.succeed(fields(10))))
      .getOrElse(fail("reply"))
    ProjectPlan.resolve(request, ready).getOrElse(fail("load")) match
      case ProjectStep.Need(_) => fail("extra read")
      case ProjectStep.Done(settings) =>
        assert(settings.section(controls).isEmpty)
        assert(settings.platform.isEmpty)
  }

  private val local = path("/workspace/acme.local.toml")
  private val user = path("/workspace/acme.user.toml")
  private val controls = Map("profiles" -> Value.Table(Map("active" -> Value.Whole(42))))
  private val profilesKey = KeyPath.parse("profiles").getOrElse(sys.error("key"))
  private val enabled = DiscoveryOptions(profiles = Some(ProfilePolicy()))
  private val layered = ProjectPlan(
    app,
    primary,
    enabled,
    before = Vector(lower),
    after = Vector(local, user),
    optionalAfter = Set(local, user)
  )

  private def layers(withControls: Set[VirtualPath])(using AssertScope) =
    Vector(lower, primary, local, user).zipWithIndex.foldLeft(Snapshot.empty(Budgets.standard)) {
      case (snapshot, (file, index)) =>
        val data = if withControls(file) then fields(index) ++ controls else fields(index)
        snapshot
          .reply(Request.ReadFile(file), Answer.Document(Result.succeed(data)))
          .getOrElse(fail("reply"))
    }

  "R23 only the standard primary can supply profile controls" in {
    Vector(lower, local, user).foreach { file =>
      assert(
        ProjectPlan.resolve(layered, layers(Set(file))) ==
          Result.fail(ConfigError.Control(file.value, "profiles", "requires standard primary"))
      )
    }
    assert(
      ProjectPlan.resolve(layered.copy(overrides = controls), layers(Set.empty)) ==
        Result.fail(ConfigError.Control("none", "profiles", "requires standard primary"))
    )
  }

  "R22 disabling profiles strips controls and preserves the winning ordinary fields" in {
    val ready = layers(Set(lower, local, user))
    Vector(
      layered.copy(options = enabled.copy(selection = SelectionMode.Disabled)),
      layered.copy(variables = Map("ACME_PROFILES" -> " \t")),
      layered.copy(options = enabled.copy(selection = SelectionMode.Disabled), overrides = controls)
    ).foreach { request =>
      ProjectPlan.resolve(request, ready).getOrElse(fail("load")) match
        case ProjectStep.Need(_) => fail("extra read")
        case ProjectStep.Done(settings) =>
          assert(settings.section(profilesKey).isEmpty)
          val port = settings.section(server).get.fields("port")
          assert(port.value == Value.Whole(3) && port.origin.contains(Origin.File(user.value)))
          assert(settings.reports == Vector(lower, primary, local, user).map(_.value))
    }
  }

  "R22 profiles remain application data when the policy is absent" in {
    val request = layered.copy(options = DiscoveryOptions())
    ProjectPlan.resolve(request, layers(Set(lower))).getOrElse(fail("load")) match
      case ProjectStep.Need(_) => fail("extra read")
      case ProjectStep.Done(settings) =>
        assert(settings.section(profilesKey).get.fields("active").value == Value.Whole(42))
  }
end ProjectPlanTest
