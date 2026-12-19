package example

import kyo.Abort
import moonrockz.lander.browser.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel
import scala.scalajs.js.JSConverters.*

object Workspace:
  private val app = AppName.parse("acme").getOrElse(sys.error("app"))
  private val server = KeyPath.parse("server").getOrElse(sys.error("key"))
  private def path(name: String) = VirtualPath.parse(name).getOrElse(sys.error("path"))
  private def show(config: ProjectSettings) =
    val fields = config.section(server).toVector.flatMap(_.fields)
    val values = fields
      .map { (key, node) =>
        val value: js.Any = node.value match
          case Value.Whole(n) => n.toInt
          case Value.Text(s) => s
          case _ => false
        key -> value
      }
      .toMap
      .toJSDictionary
    js.Dynamic.literal(
      values = values,
      origins =
        fields.map((k, n) => k -> n.origin.map(_.source).getOrElse("")).toMap.toJSDictionary,
      reports = config.reports.toJSArray,
      profiles = config.profiles.map(_.value).toJSArray
    )
  end show

  @JSExportTopLevel("workspace")
  def workspace(
      files: js.Dictionary[js.Dynamic],
      directory: js.Dynamic,
      disabled: Boolean,
      signal: js.Dynamic
  ) =
    BrowserRuntime.run {
      Abort
        .run[LoadFailure] {
          for
            mount <- Abort.get(if directory == null then
              Selected.create("/workspace", files.iterator.toVector)
            else Directory.create("/workspace", directory))
            options = DiscoveryOptions(
              environments = Some(EnvironmentPolicy()),
              profiles = Some(ProfilePolicy()),
              selection = if disabled then SelectionMode.Disabled else SelectionMode.Unspecified
            )
            config <- BrowserConfig.discover(
              app,
              Vector(mount),
              Some(path("/workspace/src")),
              options = options,
              signal = Option(signal)
            )
          yield show(config)
        }
        .map(_.foldOrThrow(identity, error => js.Dynamic.literal(error = error.toString)))
    }

  @JSExportTopLevel("ordered")
  def ordered(base: String) = BrowserRuntime.run {
    Abort
      .run[LoadFailure] {
        for
          lower <- Abort.get(Hosted.create("/defaults", base + "defaults/", Vector("acme.toml")))
          upper <- Abort.get(Hosted.create("/workspace", base + "workspace/", Vector("acme.toml")))
          settings <- BrowserConfig.discover(
            app,
            Vector(lower, upper),
            cwd = Some(path("/workspace/src")),
            platform = Some(ProjectPlatform.Windows),
            before = Vector(path("/defaults/acme.toml")),
            overrides = Map("server" -> Value.Table(Map("port" -> Value.Whole(9000))))
          )
        yield
          val result = show(settings)
          result.platform = settings.platform.map(_.toString).orNull
          result.cwd = settings.cwd.map(_.value).orNull
          result
      }
      .map(_.foldOrThrow(identity, error => js.Dynamic.literal(error = error.toString)))
  }
end Workspace
