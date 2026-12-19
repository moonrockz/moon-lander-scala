import kyo.{Abort, Scope}
import moonrockz.lander.browser.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.logging.{Arg, Logger, Session}
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

object Acme:
  final case class Server(port: Int)
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val binding = Binding[Server](KeyPath.parse("server").getOrElse(sys.error("key")))

  private def describe(error: LoadFailure): js.Dynamic = error match
    case LoadFailure.Core(
          CoreFailure(ConfigError.File(source, FileProblem.InvalidToml), Some(pos))
        ) =>
      js.Dynamic.literal(kind = "syntax", source = source, line = pos.line, column = pos.column)
    case LoadFailure.Core(CoreFailure(ConfigError.Decode(path, _, sources), _)) =>
      js.Dynamic.literal(
        kind = "binding",
        path = path.dotted,
        source = sources.headOption.map(_.source).getOrElse("unknown")
      )
    case _ => js.Dynamic.literal(kind = "unavailable")

  @JSExportTopLevel("runAcme")
  def runAcme(overridePort: Boolean, queued: Boolean) = BrowserRuntime.run {
    val env = if overridePort then Map("ACME_SERVER__PORT" -> "9090") else Map.empty[String, String]
    Scope.run {
      Abort
        .run[LoadFailure] {
          for
            hosted <- Abort.get(
              Hosted.create(
                "/defaults",
                js.Dynamic.global.location.origin.asInstanceOf[String] + "/private/",
                Vector("acme.toml")
              )
            )
            settings <- hosted.bind(app, binding, env)
            written <-
              def emit(logger: Logger) =
                logger.info("Loaded {Count} settings", Arg(settings.origins.size))
              if queued then
                for
                  session <- Session.open(Vector(BrowserConsole.destination()))
                  _ <- emit(session.logger)
                  report <- session.drain
                  closed <- session.close
                yield report.written == 1 && closed.successful
              else emit(BrowserConsole.logger()).map(_ => true)
          yield
            val source = settings.origins.values.head match
              case Origin.Environment(variable) => variable
              case other => other.source
            if written then js.Dynamic.literal(port = settings.value.port, origin = source)
            else js.Dynamic.literal(kind = "delivery")
        }
        .map(_.foldOrThrow(identity, describe))
    }
  }
end Acme
