package moonrockz.lander

import java.nio.file.Path
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.{AppName, TimeLimit}

/** A checked server port in the inclusive range 1 to 65535. */
opaque type Port = Int
object Port:
  def from(n: Int): Result[DecodeError, Port] =
    if n >= 1 && n <= 65535 then Result.succeed(n)
    else Result.fail(DecodeError("port out of range"))
  extension (port: Port) def value: Int = port

/** Positive inclusive bounds for the number of workers. */
final case class WorkerRange private (minimum: Int, maximum: Int)
object WorkerRange:
  def from(minimum: Int, maximum: Int): Result[DecodeError, WorkerRange] =
    if minimum > 0 && maximum >= minimum then Result.succeed(new WorkerRange(minimum, maximum))
    else Result.fail(DecodeError("inconsistent worker range"))

/** Settings available to the command after all rules pass. */
final case class ServerConfig(port: Port, workers: WorkerRange, shutdownTimeout: TimeLimit)

/** JVM configuration check. The command never opens a socket. */
object Check:
  final private case class ServerFields(
      port: Int,
      minWorkers: Int,
      maxWorkers: Int,
      shutdownTimeout: TimeLimit
  )
  private val app = AppName.parse("check").getOrElse(sys.error("app"))
  private def path(name: String) = KeyPath.parse(name).getOrElse(sys.error("invalid field"))
  private val key = path("server")
  private val defaults =
    ServerFields(8080, 1, 16, TimeLimit.ofSeconds(30).getOrElse(sys.error("timeout")))
  private val decoder = ConfigDecoder
    .derived[ServerFields]
    .aliased(
      Map(
        "minWorkers" -> "min_workers",
        "maxWorkers" -> "max_workers",
        "shutdownTimeout" -> "shutdown_timeout"
      )
    )
    .getOrElse(sys.error("aliases"))
  private val binding = new Binding(key, decoder)

  private def validate(raw: Bound[ServerFields]): Result[ConfigError, Bound[ServerConfig]] =
    Validation.validate(raw) { fields =>
      def at(name: String) =
        val field = path("server." + name)
        Located(field, fields.origins(field))
      val value = fields.value
      val port: Result[ConfigError.Validation, Port] = Port
        .from(value.port)
        .mapFailure(e =>
          ConfigError.Validation(Violation(at("port"), Vector.empty, e.rule), Vector.empty)
        )
      val workers: Result[ConfigError.Validation, WorkerRange] = WorkerRange
        .from(value.minWorkers, value.maxWorkers)
        .mapFailure(e =>
          ConfigError.Validation(
            Violation(at("min_workers"), Vector(at("max_workers")), e.rule),
            Vector.empty
          )
        )
      Validation.combine(port, workers)(ServerConfig(_, _, value.shutdownTimeout))
    }

  def settings(
      file: Result[FileProblem, Map[String, Value]],
      env: Map[String, String],
      selection: Selection = Selection.ImplicitFile
  ): Result[ConfigError, Bound[ServerConfig]] =
    Config
      .section(Inputs(app, Map.empty, selection, file, env), key)
      .flatMap(binding.bind(_, Some(defaults)))
      .flatMap(validate)

  /** Enable both policies for the settings example. */
  val discovery =
    DiscoveryOptions(environments = Some(EnvironmentPolicy()), profiles = Some(ProfilePolicy()))

  /** Validated settings and the exact snapshot supplied to the command. */
  final case class Checked(server: ServerConfig, snapshot: LayeredSnapshot)

  /** Bind and validate once after all selected layers have been applied. */
  def settings(snapshot: LayeredSnapshot): Result[ConfigError, Bound[Checked]] =
    binding.bind(snapshot.section(key), Some(defaults)).flatMap(validate).map { bound =>
      Bound(Checked(bound.value, snapshot), bound.origins)
    }

  def main(args: Array[String]): Unit =
    val base = Path.of("").toAbsolutePath
    val status = Launcher.configured[Checked](app, args.toVector, discovery, base) { options =>
      Sync.defer {
        Abort.get(
          TomlConfig.discover(base, app, options, sys.env).flatMap(settings)
        )
      }
    }(_.snapshot.section(path("logging")))((_, _) => Sync.defer(println("Server settings valid")))
    sys.exit(status)
end Check
