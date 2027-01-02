package moonrockz.lander.hosting

import kyo.*
import moonrockz.lander.core.AppName
import moonrockz.lander.config.*

/** Value-free source and lifetime observations in execution order. */
enum HostEvent(val app: AppName):
  case Source(name: AppName, key: KeyPath, origin: Origin) extends HostEvent(name)
  case Started(name: AppName) extends HostEvent(name)
  case Stopping(name: AppName) extends HostEvent(name)
  case Stopped(name: AppName) extends HostEvent(name)

/** The host outcome before a launcher chooses a process status. */
enum Exit:
  case Success, CommandFailed
  case Help(page: HelpPage)

  /** The answer to `--version`, which is the text of the command. */
  case Version(text: String)
  case Usage(error: UsageError)
  case ConfigurationFailed(error: ConfigError)

/** What a run takes from its arguments before it reads its configuration.
  *
  * @param warning
  *   what to say about an option that has no effect
  */
final case class Selected(options: DiscoveryOptions, arguments: Parsed, warning: Option[String])

/** A command can signal failure without exposing its inputs. */
enum CommandError:
  case Failed

/** Parse before loading, then surround one command with lifetime events. */
trait Host:
  def execute[A, S](app: AppName, args: Vector[String])(
      load: Selection => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent])

/** Host with registered deployment selectors and a separate channel for ignored options. */
trait DiscoveryHost:
  /** Parse once, report ignored selection, then run the standard command lifetime. */
  def discover[A, S](app: AppName, args: Vector[String], options: DiscoveryOptions)(
      note: String => Unit < S
  )(
      load: DiscoveryOptions => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent])

object Host extends Host with DiscoveryHost:
  def execute[A, S](app: AppName, args: Vector[String])(
      load: Selection => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent]) =
    val selected =
      select(app, Invocation(args, Map.empty), DiscoveryOptions(), fileOnly).map(_.options)
    invoke(app, selected)(options => load(options.primary))(command)

  private val fileOnly = CommandLine.of(
    StandardFlags.all.without(StandardFlag.Environment).without(StandardFlag.Profiles)
  )

  def discover[A, S](app: AppName, args: Vector[String], options: DiscoveryOptions)(
      note: String => Unit < S
  )(
      load: DiscoveryOptions => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent]) =
    select(app, Invocation(args, Map.empty), options) match
      case Left(exit) => exit
      case Right(selected) =>
        invoke(app, Right(selected.options))(o =>
          selected.warning.fold[Bound[A] < (S & Abort[ConfigError])](load(o))(s =>
            note(s).map(_ => load(o))
          )
        )(command)

  /** Read the arguments of a run without announcing readiness.
    *
    * @param options
    *   the options of a run whose arguments select nothing
    * @param line
    *   the options and commands of the program
    */
  def select(
      app: AppName,
      invocation: Invocation,
      options: DiscoveryOptions,
      line: CommandLine = CommandLine.standard
  ): Either[Exit, Selected] =
    for
      parsed <- CommandParser.parse(app, line, invocation)
      // A standard option belongs to the root, so its help is a help for each command.
      refuse = (problem: UsageProblem) =>
        Exit.Usage(
          UsageError(
            problem,
            HelpPage(app, Vector.empty, line.root, line.root.shared ++ line.root.options)
          )
        )
      environment <- parsed.value(Standard.environment) match
        case None => Right(options.environment)
        case Some(text) =>
          EnvironmentName.parse(text) match
            case Result.Success(name) => Right(Some(name))
            case Result.Failure(error) => Left(refuse(UsageProblem.Configuration(error)))
            case Result.Panic(error) => throw error
      profiles <- (parsed.value(Standard.profiles), parsed.value(Standard.noProfiles)) match
        case (Some(_), Some(true)) =>
          Left(
            refuse(
              UsageProblem.Conflict(
                Spelling.Long(Standard.noProfiles.long),
                Spelling.Long(Standard.profiles.long)
              )
            )
          )
        case (Some(names), _) => Right(SelectionMode.Selected(names.flatten))
        case (None, Some(true)) => Right(SelectionMode.Disabled)
        case (None, _) => Right(SelectionMode.Unspecified)
    yield
      val ignored = options.profiles.isEmpty && profiles != SelectionMode.Unspecified
      Selected(
        options.copy(
          primary = parsed.value(Standard.config).fold(options.primary)(Selection.ExplicitFile(_)),
          environment = environment,
          selection =
            if ignored then SelectionMode.Unspecified
            else if profiles == SelectionMode.Unspecified then options.selection
            else profiles,
          overrides = options.overrides ++ parsed.overrides
        ),
        parsed,
        Option.when(ignored)("Profile selection ignored because profiles are off")
      )

  private def invoke[A, S](app: AppName, parsed: Either[Exit, DiscoveryOptions])(
      load: DiscoveryOptions => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent]) =
    parsed match
      case Left(exit) => exit
      case Right(selection) =>
        Abort.run[ConfigError](load(selection)).map {
          case Result.Failure(error) => Exit.ConfigurationFailed(error)
          case Result.Panic(_) => Exit.ConfigurationFailed(ConfigError.LoadFailed)
          case Result.Success(bound) =>
            val sources = bound.origins.toVector.sortBy(_._1.dotted)
            for
              _ <- Kyo.foreachDiscard(sources)((key, origin) =>
                Emit.value[HostEvent](HostEvent.Source(app, key, origin))
              )
              _ <- Emit.value[HostEvent](HostEvent.Started(app))
              result <- Abort.run[CommandError](command(bound.value))
              _ <- Emit.value[HostEvent](HostEvent.Stopping(app))
              _ <- Emit.value[HostEvent](HostEvent.Stopped(app))
            yield if result.isSuccess then Exit.Success else Exit.CommandFailed
        }
end Host
