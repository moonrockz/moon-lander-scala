package moonrockz.lander.config.tck

import kyo.Result
import kyo.test.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName

/** Black-box contract for ordered file layers and resumable discovery. */
abstract class DiscoveryContract extends Test[Any]:
  def provider: DiscoveryProvider
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private val opts =
    DiscoveryOptions(environments = Some(EnvironmentPolicy()), profiles = Some(ProfilePolicy()))
  private val env = Map(
    "CHECK_ENVIRONMENT" -> "Production",
    "CHECK_PROFILES" -> "metrics,marker",
    "CHECK_SERVER__PORT" -> "8082"
  )
  private val base = "check.toml"
  private val prod = "check.Production.toml"
  private val metrics = "check.profile.metrics.toml"
  private val marker = "check.profile.marker.toml"
  private def file(fields: (String, Value)*) =
    Result.succeed(Map("server" -> Value.Table(fields.toMap)))
  private val files: Map[String, FileContent] = Map(
    base -> file("port" -> Value.Whole(8080), "a" -> Value.Whole(1)),
    prod -> file("port" -> Value.Whole(8081), "b" -> Value.Whole(2)),
    metrics -> file("c" -> Value.Whole(3)),
    "check.profile.inactive.toml" -> Result.fail(FileProblem.InvalidToml)
  )
  private def done(step: Result[ConfigError, LoadStep]) = step match
    case Result.Success(LoadStep.Done(s)) => s
    case other => sys.error(other.toString)
  private def section(s: LayeredSnapshot) =
    s.section(KeyPath.parse("server").getOrElse(sys.error("key"))).getOrElse(sys.error("missing"))
  final private case class Server(port: Int, a: Int, b: Int, c: Int) derives ConfigDecoder
  "R19 Merge layers, retain winners and replace a section" in {
    val s = done(provider.resolve(app, opts, RunSnapshot(env, files, complete = true)))
    assert(ConfigDecoder[Server].decode(section(s)) == Result.succeed(Server(8082, 1, 2, 3)))
    assert(
      section(s).sources == Vector(
        Origin.File(base),
        Origin.File(prod),
        Origin.File(metrics),
        Origin.Environment("CHECK_SERVER__PORT")
      )
    )
    val replace = files.updated(prod, Result.succeed(Map("server" -> Value.Text("scalar"))))
    assert(
      section(
        done(provider.resolve(app, opts, RunSnapshot(env, replace, complete = true)))
      ).fields.keySet == Set("port", "c")
    )
  }
  "R21 and R25 Resume only matching requests, preserving selection and missing markers" in {
    def need(step: Result[ConfigError, LoadStep]) = step match
      case Result.Success(LoadStep.Need(req, state)) => (req, state)
      case _ => fail("expected request")
    val (first, p) = need(provider.resolve(app, opts, RunSnapshot(env, files - prod - metrics)))
    assert(first.path == prod)
    assert(provider.resume(p, FileReply(first.copy(path = metrics), files(metrics))).isFailure)
    val (second, q) = need(provider.resume(p, FileReply(first, files(prod))))
    assert(second.path == metrics && (p.profiles eq q.profiles))
    val (third, r) = need(provider.resume(q, FileReply(second, files(metrics))))
    assert(third.path == marker)
    val s = done(provider.resume(r, FileReply(third, Result.fail(FileProblem.Missing))))
    val full = done(provider.resolve(app, opts, RunSnapshot(env, files, complete = true)))
    assert(
      s.candidates == full.candidates && s.candidates
        .map(_.request.path) == Vector(base, prod, metrics, marker)
    )
    assert(s.candidates.last.outcome == Outcome.NotFound)
    assert(s.profiles.exists(_.contains(ProfileName.parse("marker").getOrElse(fail("name")))))
    assert(section(s).sources == section(full).sources)
    assert(
      provider.resume(q, FileReply(second, Result.fail(FileProblem.Unreadable))) == Result.fail(
        ConfigError.File(metrics, FileProblem.Unreadable)
      )
    )
  }
end DiscoveryContract
