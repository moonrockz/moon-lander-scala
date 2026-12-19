package moonrockz.lander.config

import kyo.Result
import moonrockz.lander.core.AppName

/** Explicit caller context. Virtual paths use slash separators on every platform. */
enum ProjectPlatform:
  case Linux, MacOs, Windows

/** Only project replay needs to insert layers before the environment. */
final private[config] case class ProjectAssembly(
    defaults: Map[KeyPath, String],
    files: Vector[(Origin, Value)],
    variables: Vector[(Origin, Value)]
)

/** One primary with optional convention overlays. Surrounding sources are ordered. */
final case class ProjectPlan(
    app: AppName,
    primary: VirtualPath,
    options: DiscoveryOptions = DiscoveryOptions(),
    before: Vector[VirtualPath] = Vector.empty,
    after: Vector[VirtualPath] = Vector.empty,
    defaults: Map[KeyPath, String] = Map.empty,
    variables: Map[String, String] = Map.empty,
    overrides: Map[String, Value] = Map.empty,
    optionalAfter: Set[VirtualPath] = Set.empty,
    platform: Option[ProjectPlatform] = None,
    cwd: Option[VirtualPath] = None
)

final class ProjectSettings private[config] (
    val root: ConfigNode,
    val reports: Vector[String],
    val profiles: Vector[ProfileName],
    val environment: Option[EnvironmentName],
    val platform: Option[ProjectPlatform],
    val cwd: Option[VirtualPath]
):
  def section(path: KeyPath): Option[ConfigNode] = root.at(path.segments)

enum ProjectStep:
  case Need(request: Request)
  case Done(settings: ProjectSettings)

object ProjectPlan:
  def candidates(
      app: AppName,
      directory: VirtualPath,
      names: Vector[String],
      hidden: Vector[String]
  ): Result[ConfigError, Option[VirtualPath]] =
    val file = app.value + ".toml"
    val paths = Vector(
      Option.when(names.contains(file))(file),
      Option.when(hidden.contains(file))(s".${app.value}/$file")
    ).flatten.map(p =>
      directory.child(RelativePath.parse(p).getOrElse(sys.error("checked app name")))
    )
    if paths.size > 1 then Result.fail(ConfigError.Ambiguous(paths.map(_.value)))
    else Result.succeed(paths.headOption)
  end candidates

  /** Replay uses the same request roles and profile expansion as discovery on the JVM. */
  def resolve(plan: ProjectPlan, cache: Snapshot): Result[ConfigError, ProjectStep] =
    type Layer = (Origin, Value)
    type Step = Result[ConfigError, ProjectStep]
    def overlay(source: String, fields: Map[String, Value]) =
      plan.options.overlay(source, fields, plan.variables.get(plan.app.envPrefix + "_PROFILES"))

    def files(paths: List[VirtualPath], optional: Set[VirtualPath], values: Vector[Layer])(
        next: Vector[Layer] => Step
    ): Step =
      paths match
        case Nil => next(values)
        case path :: tail =>
          val request = Request.ReadFile(path)
          cache.lookup(request) match
            case None => Result.succeed(ProjectStep.Need(request))
            case Some(Answer.Missing) if optional(path) => files(tail, optional, values)(next)
            case Some(Answer.Missing) =>
              Result.fail(ConfigError.File(path.value, FileProblem.Missing))
            case Some(Answer.Document(data)) =>
              data
                .mapFailure(ConfigError.File(path.value, _))
                .flatMap(overlay(path.value, _))
                .flatMap { fields =>
                  files(tail, optional, values :+ (Origin.File(path.value) -> Value.Table(fields)))(
                    next
                  )
                }
            case _ => Result.fail(ConfigError.LoadFailed)
          end match

    def finish(first: Vector[Layer], snapshot: LayeredSnapshot, assembly: ProjectAssembly): Step =
      files(plan.after.toList, plan.optionalAfter, Vector.empty) { last =>
        overlay(Origin.Explicit.source, plan.overrides).map { overrides =>
          val explicit =
            Option.when(overrides.nonEmpty)(Origin.Explicit -> Value.Table(overrides))
          val fileLayers = first ++ assembly.files ++ last
          val root = Config.merge(assembly.defaults, fileLayers ++ assembly.variables ++ explicit)
          val reports = (fileLayers ++ explicit).map(_._1.source)
          ProjectStep.Done(
            new ProjectSettings(
              root,
              reports,
              snapshot.profiles.toVector.flatMap(_.active),
              snapshot.environment,
              plan.platform,
              plan.cwd
            )
          )
        }
      }

    def consume(first: Vector[Layer], step: LoadStep): Step = step match
      case LoadStep.Done(snapshot) =>
        snapshot.assembly match
          case Some(assembly) => finish(first, snapshot, assembly)
          case None => Result.fail(ConfigError.LoadFailed)
      case LoadStep.Need(req, state) =>
        VirtualPath.parse(req.path).mapFailure(_ => ConfigError.LoadFailed).flatMap { path =>
          val request = Request.ReadFile(path)
          def reply(data: FileContent) =
            Discovery.resume(state, FileReply(req, data)).flatMap(consume(first, _))
          cache.lookup(request) match
            case None => Result.succeed(ProjectStep.Need(request))
            case Some(Answer.Missing) => reply(Result.fail(FileProblem.Missing))
            case Some(Answer.Document(data)) => reply(data)
            case _ => Result.fail(ConfigError.LoadFailed)
        }

    files(plan.before.toList, Set.empty, Vector.empty) { first =>
      val options = plan.options.copy(primary = Selection.ExplicitFile(plan.primary.value))
      Discovery
        .resolveProject(
          plan.app,
          options,
          RunSnapshot(env = plan.variables, defaults = plan.defaults)
        )
        .flatMap(consume(first, _))
    }
  end resolve
end ProjectPlan
