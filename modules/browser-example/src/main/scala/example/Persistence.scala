package example

import kyo.Abort
import moonrockz.lander.browser.*
import moonrockz.lander.config.*
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

object Persistence:
  @JSExportTopLevel("openStore")
  def openStore(name: String, root: String) = BrowserRuntime.run {
    Abort
      .run[LoadFailure](Store.open(name, root))
      .map(
        _.foldOrThrow(
          store =>
            val save: js.Function2[String, String, js.Promise[String]] = (path, text) =>
              BrowserRuntime.run {
                Abort
                  .run[LoadFailure] {
                    Abort
                      .get(RelativePath.parse(path).mapFailure(_ => LoadFailure.InvalidMount))
                      .map(store.writeText(_, text))
                  }
                  .map(_.foldOrThrow(_ => "saved", _.toString))
              }
            val remove: js.Function1[String, js.Promise[String]] = path =>
              BrowserRuntime.run {
                Abort
                  .run[LoadFailure] {
                    Abort
                      .get(RelativePath.parse(path).mapFailure(_ => LoadFailure.InvalidMount))
                      .map(store.remove(_))
                  }
                  .map(_.foldOrThrow(_.toString, _.toString))
              }
            val read: js.Function0[js.Promise[String]] = () =>
              BrowserRuntime.run {
                val app = moonrockz.lander.core.AppName.parse("acme").getOrElse(sys.error("app"))
                Abort
                  .run[LoadFailure](BrowserConfig.discover(app, Vector(store.mount)))
                  .map(
                    _.foldOrThrow(
                      settings =>
                        val port = settings
                          .section(KeyPath.parse("server.port").getOrElse(sys.error("key")))
                          .get
                        port.value.toString + " " + port.origin.get.source
                      ,
                      _.toString
                    )
                  )
              }
            js.Dynamic.literal(save = save, remove = remove, read = read)
          ,
          error => js.Dynamic.literal(error = error.toString)
        )
      )
  }
end Persistence
