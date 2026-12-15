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
  case ConfigurationFailed(error: ConfigError)

/** A command can signal failure without exposing its inputs. */
enum CommandError:
  case Failed

/** Parse before loading, then surround one command with lifetime events. */
trait Host:
  def execute[A, S](app: AppName, args: Vector[String])(
      load: Selection => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent])

object Host extends Host:
  private def parse(args: Vector[String]): Either[Exit, Selection] =
    def explicit(path: String): Either[Exit, Selection] =
      if path.trim.isEmpty || path.startsWith("-") then Left(Exit.Usage)
      else Right(Selection.ExplicitFile(path))
    args match
      case Vector() => Right(Selection.ImplicitFile)
      case Vector("-h" | "--help") => Left(Exit.Help)
      case Vector("--config", path) => explicit(path)
      case Vector(arg) if arg.startsWith("--config=") => explicit(arg.drop("--config=".length))
      case _ => Left(Exit.Usage)

  def execute[A, S](app: AppName, args: Vector[String])(
      load: Selection => Bound[A] < (S & Abort[ConfigError])
  )(command: A => Unit < (S & Abort[CommandError])): Exit < (S & Emit[HostEvent]) =
    parse(args) match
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
