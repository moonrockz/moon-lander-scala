package moonrockz.lander

import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.hosting.*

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
    import kyo.AllowUnsafe.embrace.danger
    val trace = System.getenv("MOON_LANDER_TRACE") == "1"
    val program = Host.execute[A, Sync](app, args)(load)(command)
    val exit = Sync.Unsafe.evalOrThrow(Emit.runForeach[HostEvent](program) { event =>
      Sync.defer(if trace then System.err.println(describe(event)))
    })
    val usage = s"Usage: ${app.value} [--config PATH | --config=PATH | -h | --help]"
    exit match
      case Exit.Success => 0
      case Exit.Help =>
        println(usage)
        0
      case Exit.Usage =>
        System.err.println(usage)
        2
      case Exit.ConfigurationFailed(error) =>
        System.err.println(error.message)
        2
      case Exit.CommandFailed =>
        System.err.println("Command failed")
        1
  end run
end Launcher
