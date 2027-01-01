package moonrockz.lander.config

import kyo.Result
import moonrockz.lander.core.AppName

/** Enable policies independently. An absent policy leaves its keys available to the application.
  *
  * @param overrides
  *   the values of the command line. A later one wins over an earlier one for the same key.
  */
final case class DiscoveryOptions(
    primary: Selection = Selection.ImplicitFile,
    environments: Option[EnvironmentPolicy] = None,
    environment: Option[EnvironmentName] = None,
    profiles: Option[ProfilePolicy] = None,
    selection: SelectionMode = SelectionMode.Unspecified,
    overrides: Vector[Override] = Vector.empty
):
  /** Surrounding layers cannot select profiles, even when read before the primary. */
  private[config] def overlay(
      source: String,
      fields: Map[String, Value],
      profileVariable: => Option[String]
  ): Result[ConfigError, Map[String, Value]] =
    if profiles.isEmpty || !fields.contains("profiles") then Result.succeed(fields)
    else if selection.effective(profileVariable) == SelectionMode.Disabled then
      Result.succeed(fields - "profiles")
    else Result.fail(ConfigError.Control(source, "profiles", "requires standard primary"))
end DiscoveryOptions

/** The parsed document or the reason the adapter could not supply it. */
type FileContent = Result[FileProblem, Map[String, Value]]

/** Inputs for one run. An unlisted path is unknown unless the snapshot is complete. */
final case class RunSnapshot(
    env: Map[String, String] = Map.empty,
    files: Map[String, FileContent] = Map.empty,
    complete: Boolean = false,
    defaults: Map[KeyPath, String] = Map.empty
)

/** Role of a candidate in the ordered merge. */
enum FileLayer:
  case Primary
  case Environment(name: EnvironmentName)
  case Profile(name: ProfileName)

/** The exact path and role to read together. */
final case class FileRequest(path: String, layer: FileLayer)

/** A response to one outstanding request. Use FileProblem.Missing for known absence. */
final case class FileReply(request: FileRequest, content: FileContent)

/** A selected file either contributed a document or was absent. */
enum Outcome:
  case Loaded, NotFound

/** A recorded selection including optional files that were absent. */
final case class Candidate(request: FileRequest, outcome: Outcome)

/** Immutable settings, selection and candidate evidence from the same load. */
final class LayeredSnapshot private[config] (
    val root: ConfigNode,
    val environment: Option[EnvironmentName],
    val profiles: Option[ProfileResolution],
    val candidates: Vector[Candidate],
    private[config] val assembly: Option[ProjectAssembly]
):
  /** Look up a merged section without consulting the input sources again. */
  def section(key: KeyPath): Option[ConfigNode] = root.at(key.segments)

/** A request for one unknown document or the completed snapshot. */
enum LoadStep:
  case Need(request: FileRequest, state: PendingLoad)
  case Done(snapshot: LayeredSnapshot)

/** An immutable continuation retaining previous layers and any completed expansion. */
final class PendingLoad private[config] (
    private[config] val request: FileRequest,
    val profiles: Option[ProfileResolution],
    private[config] val continue: FileContent => Result[ConfigError, LoadStep]
)

/** Portable discovery over injected data. Providers must preserve request identity. */
trait DiscoveryProvider:
  /** Start a fresh run, validating the environment before requesting the primary. */
  def resolve(
      app: AppName,
      options: DiscoveryOptions,
      input: RunSnapshot
  ): Result[ConfigError, LoadStep]

  /** Advance only if the reply matches the outstanding path and role. */
  def resume(state: PendingLoad, reply: FileReply): Result[ConfigError, LoadStep]

/** Standard single-directory TOML discovery and ordered merging. */
object Discovery extends DiscoveryProvider:
  def resume(state: PendingLoad, reply: FileReply): Result[ConfigError, LoadStep] =
    if state.request == reply.request then state.continue(reply.content)
    else Result.fail(ConfigError.UnexpectedReply(state.request))

  def resolve(
      app: AppName,
      options: DiscoveryOptions,
      input: RunSnapshot
  ): Result[ConfigError, LoadStep] =
    start(app, options, input, retainLayers = false)

  private[config] def resolveProject(
      app: AppName,
      options: DiscoveryOptions,
      input: RunSnapshot
  ): Result[ConfigError, LoadStep] =
    start(app, options, input, retainLayers = true)

  private def start(
      app: AppName,
      options: DiscoveryOptions,
      input: RunSnapshot,
      retainLayers: Boolean
  ): Result[ConfigError, LoadStep] =
    val variable = app.envPrefix + "_ENVIRONMENT"
    val environment: Result[ConfigError, Option[EnvironmentName]] = options.environments match
      case None => Result.succeed(None)
      case Some(policy) =>
        (options.environment, input.env.get(variable).filter(_.nonEmpty)) match
          case (None, Some(raw)) => EnvironmentName.parse(raw, variable).map(Some(_))
          case (givenName, _) => Result.succeed(givenName.orElse(policy.default))
    environment.flatMap { selected =>
      val env = if options.environments.isDefined then input.env - variable else input.env
      new Run(app, options, input.copy(env = env), selected, retainLayers).start()
    }
  end start

  private type Layers = Vector[(Origin, Value)]
  final private class Run(
      app: AppName,
      options: DiscoveryOptions,
      input: RunSnapshot,
      environment: Option[EnvironmentName],
      retainLayers: Boolean
  ):
    private val primary = options.primary.path(app)
    private val directory = primary.take(primary.lastIndexOf('/') + 1)
    private val prefix = directory + app.value
    private val standard = primary == prefix + ".toml"
    private val variable = app.envPrefix + "_PROFILES"
    private type Step = Result[ConfigError, LoadStep]

    private def read(request: FileRequest, profiles: Option[ProfileResolution])(
        next: (Outcome, Map[String, Value]) => Step
    ): Step =
      def consume(content: FileContent): Step = content match
        case Result.Failure(FileProblem.Missing)
            if request.layer != FileLayer.Primary || options.primary == Selection.ImplicitFile =>
          next(Outcome.NotFound, Map.empty)
        case other =>
          other.mapFailure(ConfigError.File(request.path, _)).flatMap(next(Outcome.Loaded, _))
      input.files.get(request.path) match
        case Some(file) => consume(file)
        case None if input.complete => consume(Result.fail(FileProblem.Missing))
        case None =>
          Result.succeed(LoadStep.Need(request, new PendingLoad(request, profiles, consume)))

    private def ordinary(fields: Map[String, Value]) =
      if options.profiles.isDefined then fields - "profiles" else fields

    def start(): Step =
      val request = FileRequest(primary, FileLayer.Primary)
      read(request, None) { (outcome, fields) =>
        val resolution: Result[ConfigError, Option[ProfileResolution]] = options.profiles match
          case None => Result.succeed(None)
          case Some(policy) =>
            Profiles
              .resolve(
                policy,
                options.selection,
                variable,
                input.env.get(variable),
                primary,
                fields.get("profiles"),
                standard
              )
              .map(Some(_))
        resolution.flatMap { profiles =>
          val forbidden = input.defaults.keysIterator
            .filter(_.segments.head == "profiles")
            .map(_.dotted)
            .minOption
          forbidden match
            case Some(path) if profiles.exists(!_.disabled) =>
              Result.fail(
                ConfigError.Control(Origin.Defaults.label, path, "requires standard primary")
              )
            case _ => adjacent(profiles, request, outcome, fields)
        }
      }
    end start

    private def adjacent(
        profiles: Option[ProfileResolution],
        request: FileRequest,
        outcome: Outcome,
        fields: Map[String, Value]
    ): Step =
      val siblings = if standard && outcome == Outcome.Loaded then
        environment.toList.map(n =>
          FileRequest(prefix + "." + n.value + ".toml", FileLayer.Environment(n))
        ) ++
          profiles.toList.flatMap(
            _.active.map(n =>
              FileRequest(prefix + ".profile." + n.value + ".toml", FileLayer.Profile(n))
            )
          )
      else Nil
      val layers = if outcome == Outcome.Loaded then
        Vector(Origin.File(primary) -> Value.Table(ordinary(fields)))
      else Vector.empty
      load(siblings, profiles, Vector(Candidate(request, outcome)), layers)
    end adjacent

    private def load(
        remaining: List[FileRequest],
        profiles: Option[ProfileResolution],
        report: Vector[Candidate],
        layers: Layers
    ): Step = remaining match
      case request :: rest =>
        read(request, profiles) { (outcome, fields) =>
          options.overlay(request.path, fields, input.env.get(variable)).flatMap { values =>
            val next = if outcome == Outcome.Loaded then
              layers :+ (Origin.File(request.path) -> Value.Table(values))
            else layers
            load(rest, profiles, report :+ Candidate(request, outcome), next)
          }
        }
      case Nil =>
        val env = if profiles.isDefined then input.env - variable else input.env
        Environment.layers(app.envPrefix, env).flatMap { environmentLayers =>
          val variables = environmentLayers ++ options.overrides.map(Environment.layer)
          def reserved(entry: (Origin, Value)): Boolean = entry._2 match
            case Value.Table(fields) => profiles.isDefined && fields.contains("profiles")
            case _ => false
          variables.find(reserved) match
            case Some((source, _)) if profiles.exists(!_.disabled) =>
              Result.fail(
                ConfigError.Control(source.label, "profiles", "requires standard primary")
              )
            case _ =>
              val defaults = if profiles.isDefined then
                input.defaults.filterNot(_._1.segments.head == "profiles")
              else input.defaults
              val ordinaryVariables = variables.filterNot(reserved)
              val root = Config.merge(defaults, layers ++ ordinaryVariables)
              Result.succeed(
                LoadStep.Done(
                  new LayeredSnapshot(
                    root,
                    environment,
                    profiles,
                    report,
                    Option.when(retainLayers)(ProjectAssembly(defaults, layers, ordinaryVariables))
                  )
                )
              )
          end match
        }
  end Run
end Discovery
