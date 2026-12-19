package moonrockz.lander.browser

import kyo.{Abort, Async, Result, <}
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.scalajs.js
import scala.util.Try

enum LoadFailure:
  case InvalidMount
  case Http(path: String, status: Int)
  case Transport(path: String)
  case Core(failure: CoreFailure)

final class Hosted private (root: String, base: String, files: Set[String]):
  def bind[A](
      app: AppName,
      binding: Binding[A],
      variables: Map[String, String] = Map.empty
  ): Bound[A] < (Async & Abort[LoadFailure]) =
    val name = app.value + ".toml"
    val path = root.stripSuffix("/") + "/" + name
    def core(error: ConfigError) = LoadFailure.Core(CoreFailure(error))
    def request[B](operation: => js.Promise[B]): B < (Async & Abort[LoadFailure]) =
      Abort
        .run[Throwable](BrowserRuntime.attempt(operation))
        .map(result => Abort.get(result.mapFailure(_ => LoadFailure.Transport(path))))
    val missing = core(ConfigError.File(path, FileProblem.Missing))
    if !files(name) then Abort.fail(missing)
    else
      for
        response <- request(
          js.Dynamic.global
            .fetch(base + name, js.Dynamic.literal(credentials = "omit", redirect = "error"))
            .asInstanceOf[js.Promise[js.Dynamic]]
        )
        status = response.status.asInstanceOf[Int]
        _ <- Abort.when(status == 404)(missing)
        _ <- Abort.when(!response.ok.asInstanceOf[Boolean])(LoadFailure.Http(path, status))
        text <- request(response.text().asInstanceOf[js.Promise[String]])
        document <- Abort.get(BrowserToml.document(path, text).mapFailure(LoadFailure.Core(_)))
        inputs = Inputs(
          app,
          Map.empty,
          Selection.ExplicitFile(path),
          Result.succeed(document),
          variables
        )
        bound <- Abort.get(
          Config.section(inputs, binding.path).flatMap(node => binding.bind(node)).mapFailure(core)
        )
      yield bound
    end if
  end bind
end Hosted

object Hosted:
  def create(root: String, base: String, files: Vector[String]): Result[LoadFailure, Hosted] =
    val valid = Try {
      val url = js.Dynamic.newInstance(js.Dynamic.global.URL)(base)
      Set("http:", "https:")(url.protocol.asInstanceOf[String]) && url.username
        .asInstanceOf[String]
        .isEmpty && url.password.asInstanceOf[String].isEmpty &&
      base.endsWith("/") && !base.exists(c => c == '?' || c == '#') &&
      root.matches("/([a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*)?") &&
      files.distinct.size == files.size && files.forall(_.matches("[a-zA-Z0-9_-]+[.]toml"))
    }.getOrElse(false)
    if valid then Result.succeed(new Hosted(root, base, files.toSet))
    else Result.fail(LoadFailure.InvalidMount)
