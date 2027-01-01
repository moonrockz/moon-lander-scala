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
  case Success, Help, Usage, CommandFailed
  case InvalidOption(error: ConfigError)
  case ConfigurationFailed(error: ConfigError)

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
    invoke(app, Arguments.parse(args, false))(o => load(o.primary))(command)

  def discover[A, S](app: AppName, args: Vector[String], options: DiscoveryOptions)(
      note: String => Unit < S
  )(
      load: DiscoveryOptions => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent]) =
    select(args, options) match
      case Left(exit) => exit
      case Right((selected, warning)) =>
        invoke(app, Right(selected))(o =>
          warning.fold[Bound[A] < (S & Abort[ConfigError])](load(o))(s => note(s).map(_ => load(o)))
        )(command)

  /** Parse deployment selection without announcing readiness.
    *
    * @param overrides
    *   the options of the application and the configuration key that each of them sets. Each option
    *   takes one value, at most one time.
    */
  def select(
      args: Vector[String],
      options: DiscoveryOptions,
      overrides: Map[OverrideOption, KeyPath] = Map.empty
  ): Either[Exit, (DiscoveryOptions, Option[String])] =
    Arguments.parse(args, true, overrides).map { selected =>
      val resolved = options.copy(
        primary =
          if selected.primary == Selection.ImplicitFile then options.primary else selected.primary,
        environment = selected.environment.orElse(options.environment),
        selection = if selected.selection == SelectionMode.Unspecified then options.selection
        else selected.selection,
        overrides = options.overrides ++ selected.overrides
      )
      if options.profiles.isEmpty && selected.selection != SelectionMode.Unspecified then
        (
          resolved.copy(selection = SelectionMode.Unspecified),
          Some("Profile selection ignored because profiles are off")
        )
      else (resolved, None)
    }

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
