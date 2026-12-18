package moonrockz.lander

import kyo.{System as _, *}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Logger, Session, Arg}
import java.nio.file.Path

/** Small JVM application with a strict text greeting and a single command. */
object Hello:
  private val app = AppName.parse("hello").getOrElse(sys.error("invalid example name"))
  private val key = KeyPath.parse("greeting.name").getOrElse(sys.error("invalid example key"))
  final case class Greeting(name: String)

  def main(args: Array[String]): Unit =
    val status = Launcher.run[Greeting](app, args.toVector) { selection =>
      TomlConfig.load(app, selection, Map(key -> "world")).map { config =>
        Abort.get(config.text(key)).map { entry =>
          Bound(Greeting(entry.value), Map(key -> entry.origin))
        }
      }
    } { greeting =>
      Sync.defer {
        // A process with a C locale can have ASCII stdout even when TOML is UTF-8.
        val line = s"Hello, ${greeting.name}!${System.lineSeparator()}"
        System.out.write(line.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        System.out.flush()
      }
    }
    sys.exit(status)
  end main
end Hello

/** JVM interpreter for a single configured command. */
object Launcher:
  private def describe(event: HostEvent): String =
    val detail = event match
      case HostEvent.Source(_, key, origin) => s"${key.dotted} ${origin.label}"
      case other => other.productPrefix
    s"${event.app.value} $detail"

  /** Interpret Kyo once, at the JVM process boundary. */
  def run[A](app: AppName, args: Vector[String])(
      load: Selection => Bound[A] < (Sync & Abort[ConfigError])
  )(command: A => Unit < (Sync & Abort[CommandError])): Int =
    interpret(app, false, Host.execute[A, Sync](app, args)(load)(command))

  /** Run a selector-aware command using the same interpreter as the greeting. */
  def discover[A](app: AppName, args: Vector[String], options: DiscoveryOptions)(
      load: DiscoveryOptions => Bound[A] < (Sync & Abort[ConfigError])
  )(command: A => Unit < (Sync & Abort[CommandError])): Int =
    interpret(
      app,
      true,
      Host.discover[A, Sync](app, args, options)(msg =>
        Sync.defer(if !Reports.machine then System.err.println(msg))
      )(load)(
        command
      )
    )

  private def interpret(
      app: AppName,
      discovery: Boolean,
      program: Exit < (Sync & Emit[HostEvent])
  ): Int =
    import kyo.AllowUnsafe.embrace.danger
    val trace = !Reports.machine && System.getenv("MOON_LANDER_TRACE") == "1"
    val exit = Sync.Unsafe.evalOrThrow(Emit.runForeach[HostEvent](program) { event =>
      Sync.defer(if trace then System.err.println(describe(event)))
    })
    finish(app, discovery, exit)

  private[lander] def finish(app: AppName, discovery: Boolean, exit: Exit): Int =
    val extra =
      if discovery then " [--environment NAME] [--profiles LIST ... | --no-profiles]" else ""
    val usage = s"Usage: ${app.value} [--config PATH | --config=PATH | -h | --help]$extra"
    exit match
      case Exit.Success => 0
      case Exit.Help =>
        println(usage)
        0
      case Exit.InvalidOption(error) =>
        Reports.report(error.message, Reports.configuration(error))
        Reports.report(usage, Vector(Reports.diagnostic("command.usage", usage)))
        2
      case Exit.Usage =>
        Reports.report(usage, Vector(Reports.diagnostic("command.usage", usage)))
        2
      case Exit.ConfigurationFailed(error) =>
        Reports.report(error.message, Reports.configuration(error))
        2
      case Exit.CommandFailed =>
        Reports.report(
          "Command failed",
          Vector(Reports.diagnostic("command.failed", "Command failed"))
        )
        1
    end match
  end finish

  /** Load and validate once. Opening the optional session occurs before the first source event. */
  def configured[A](app: AppName, args: Vector[String], options: DiscoveryOptions, base: Path)(
      load: DiscoveryOptions => Bound[A] < (Sync & Abort[ConfigError])
  )(logging: A => Option[ConfigNode])(
      command: (A, Logger) => Unit < (Async & Abort[CommandError])
  ): Int =
    import kyo.AllowUnsafe.embrace.danger
    val run = Scope.run {
      var current = Option.empty[Session]
      def logger: Logger = current.fold(Logger.silent)(_.logger)
      val trace = !Reports.machine && System.getenv("MOON_LANDER_TRACE") == "1"
      val program = Host.discover[A, Scope & Async](app, args, options)(s =>
        Sync.defer(if !Reports.machine then System.err.println(s))
      ) { selected =>
        load(selected).map { bound =>
          logging(bound.value) match
            case None => bound
            case Some(section) =>
              Abort.get(JvmLogging.bind(Some(section), base)).map { settings =>
                Session
                  .open(
                    JvmLogging.outputs(settings, Reports.machine),
                    settings.rules,
                    settings.limits
                  )
                  .map { session =>
                    current = Some(session)
                    bound
                  }
              }
        }
      }(value => Async.defer(command(value, logger)))
      Emit
        .runForeach[HostEvent](program)(event => record(logger, trace, event))
        .map { exit =>
          val status = finish(app, true, exit)
          current match
            case None => status
            case Some(session) =>
              val finalError = if exit == Exit.CommandFailed then
                session.logger.diagnostic(Reports.diagnostic("command.failed", "Command failed"))
              else Sync.defer(())
              finalError.map(_ => session.close).map { result =>
                if result.successful then status
                else
                  Reports.report(
                    "Log delivery failed",
                    Vector(Reports.diagnostic("logging.delivery", "Log delivery failed"))
                  )
                  if status == 0 then 1 else status
              }
          end match
        }
    }
    Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run).map(_.block(Duration.Infinity))).getOrElse(1)
  end configured
  private[lander] def record(logger: Logger, trace: Boolean, event: HostEvent): Unit < Async =
    Sync.defer {
      if trace then System.err.println(describe(event))
      val host = logger.category("host").withProperty("App", event.app.value)
      event match
        case HostEvent.Source(_, key, origin) =>
          host.debug("Source {Key} {Origin}", Arg(key.dotted), Arg(origin.label))
        case other => host.info(other.productPrefix)
    }
end Launcher
