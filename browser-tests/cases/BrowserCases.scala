package moonrockz.lander.cases

import kyo.Result
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

/** Immutable local projection of the pinned TOML cases. No browser or JVM APIs. */
object BrowserCases:
  private val app = AppName.parse("acme").getOrElse(sys.error("name"))
  private def path(s: String) = VirtualPath.parse(s).getOrElse(sys.error("path"))
  private val primary = path("/workspace/acme.toml")
  private val lower = path("/defaults/acme.toml")
  private val local = path("/workspace/acme.local.toml")
  private val user = path("/workspace/acme.user.toml")
  private val metrics = path("/workspace/acme.profile.metrics.toml")
  private val server = KeyPath.parse("server").getOrElse(sys.error("key"))
  private def fields(pairs: (String, Value)*) = Map("server" -> Value.Table(pairs.toMap))
  private val plan = ProjectPlan(app, primary)
  private val profiles = plan.copy(options = DiscoveryOptions(profiles = Some(ProfilePolicy())))
  private val documents = Vector(
    ("defaults", "server.port=7070", fields("port" -> Value.Whole(7070))),
    ("primary", "server.host='workspace'", fields("host" -> Value.Text("workspace"))),
    ("local", "server.host='local'", fields("host" -> Value.Text("local"))),
    ("user", "server.port=3", fields("port" -> Value.Whole(3))),
    ("environment", "server.port=8080", fields("port" -> Value.Whole(8080))),
    (
      "profiles",
      "[profiles]\nactive=['common','production','metrics']",
      Map(
        "profiles" -> Value.Table(
          Map(
            "active" -> Value.Elements(Vector("common", "production", "metrics").map(Value.Text(_)))
          )
        )
      )
    ),
    ("metrics", "server.host='profile'", fields("host" -> Value.Text("profile"))),
    ("wrong", "server.port=true", fields("port" -> Value.Flag(true)))
  )
  final private case class Server(port: Int)
  def verify(parse: Option[String => FileContent]): Vector[String] =
    val docs = documents.map { (id, text, expected) =>
      val actual = parse.fold[FileContent](Result.succeed(expected))(_(text))
      require(actual == Result.succeed(expected), id)
      id -> actual
    }.toMap
    def resolve(request: ProjectPlan, files: (VirtualPath, String)*): ProjectSettings =
      val cache = files.foldLeft(Snapshot.empty(Budgets.standard)) { case (s, (p, id)) =>
        val source = docs.get(id).fold[Answer](Answer.Missing)(Answer.Document(_))
        s.reply(Request.ReadFile(p), source).getOrElse(sys.error("reply"))
      }
      ProjectPlan.resolve(request, cache).getOrElse(sys.error("resolve")) match
        case ProjectStep.Done(settings) => settings
        case _ => sys.error("unexpected file")
    def leaf(config: ProjectSettings, key: String, value: Value, origin: Origin) =
      val node = config.section(server).get.fields(key)
      require(node.value == value && node.origin.contains(origin), key)
    val first = resolve(
      plan.copy(before = Vector(lower), overrides = fields("port" -> Value.Whole(9000))),
      lower -> "defaults",
      primary -> "primary"
    )
    leaf(first, "host", Value.Text("workspace"), Origin.File(primary.value))
    leaf(first, "port", Value.Whole(9000), Origin.Explicit)
    require(first.reports == Vector(lower.value, primary.value, "none"))
    val second = resolve(
      plan.copy(after = Vector(local, user)),
      primary -> "primary",
      local -> "local",
      user -> "user"
    )
    leaf(second, "host", Value.Text("local"), Origin.File(local.value))
    leaf(second, "port", Value.Whole(3), Origin.File(user.value))
    require(second.reports == Vector(primary.value, local.value, user.value))
    val names = Vector("acme.toml")
    require(
      ProjectPlan.candidates(app, primary.parent, names, names) == Result.fail(
        ConfigError.Ambiguous(Vector(primary.value, "/workspace/.acme/acme.toml"))
      )
    )
    val selected = resolve(
      profiles,
      primary -> "profiles",
      path("/workspace/acme.profile.common.toml") -> "absent",
      path("/workspace/acme.profile.production.toml") -> "absent",
      metrics -> "metrics"
    )
    require(selected.profiles.map(_.value) == Vector("common", "production", "metrics"))
    leaf(selected, "host", Value.Text("profile"), Origin.File(metrics.value))
    val env =
      resolve(plan.copy(variables = Map("ACME_SERVER__PORT" -> "9090")), primary -> "environment")
    leaf(env, "port", Value.Whole(9090), Origin.Environment("ACME_SERVER__PORT"))
    val wrong = resolve(plan, primary -> "wrong")
    require(Binding[Server](server).bind(wrong.section(server)).isFailure)
    parse.foreach(read =>
      require(read("[server]\nport = ]") == Result.fail(FileProblem.InvalidToml))
    )
    Vector(
      "hosted-override",
      "local-user",
      "ambiguous",
      "selected-profile",
      "invalid-input",
      "environment"
    )
  end verify
end BrowserCases
