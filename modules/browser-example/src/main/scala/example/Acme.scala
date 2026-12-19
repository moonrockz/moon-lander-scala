package example

import kyo.Abort
import moonrockz.lander.browser.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import moonrockz.lander.logging.Arg
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

object Acme:
  final case class Server(port: Int)
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val binding = Binding[Server](KeyPath.parse("server").getOrElse(sys.error("key")))

  @JSExportTopLevel("runAcme")
  def runAcme(overridePort: Boolean) = BrowserRuntime.run {
    val env = if overridePort then Map("ACME_SERVER__PORT" -> "9090") else Map.empty[String, String]
    Abort
      .run[LoadFailure] {
        for
          hosted <- Abort.get(
            Hosted.create(
              "/defaults",
              js.Dynamic.global.location.origin.asInstanceOf[String] + "/",
              Vector("acme.toml")
            )
          )
          settings <- hosted.bind(app, binding, env)
          _ <- BrowserConsole.logger().info("Loaded {Count} settings", Arg(settings.origins.size))
        yield
          val source = settings.origins.values.head match
            case Origin.Environment(variable) => variable
            case other => other.source
          js.Dynamic.literal(port = settings.value.port, origin = source)
      }
      .map(_.foldOrThrow(identity, error => js.Dynamic.literal(error = error.toString)))
  }
end Acme
