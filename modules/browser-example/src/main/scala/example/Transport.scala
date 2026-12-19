package example

import kyo.Abort
import moonrockz.lander.browser.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

object Transport:
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val binding = Binding[Acme.Server](KeyPath.parse("server").getOrElse(sys.error("key")))

  @JSExportTopLevel("hosted")
  def hosted(base: String, limit: Int, files: js.Array[String], signal: js.Dynamic) =
    BrowserRuntime.run {
      Abort
        .run[LoadFailure] {
          for
            mount <- Abort.get(Hosted.create("/defaults", base, files.toVector))
            budgets <- Abort.get(
              Budgets.create(2, limit, 1).mapFailure(_ => LoadFailure.InvalidMount)
            )
            bound <- mount.bind(app, binding, Map.empty, budgets, Option(signal))
          yield bound.value.port.toString
        }
        .map(_.foldOrThrow(identity, _.toString))
    }
end Transport
