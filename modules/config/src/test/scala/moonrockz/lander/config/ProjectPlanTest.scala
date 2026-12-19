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
end ProjectPlanTest
