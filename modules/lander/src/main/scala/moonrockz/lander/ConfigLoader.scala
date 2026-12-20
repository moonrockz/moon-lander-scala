package moonrockz.lander

import java.nio.file.{Files, NoSuchFileException, Path}
import kyo.*
import moonrockz.lander.config.*
import moonrockz.lander.core.AppName
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** JVM filesystem boundary for mixed-format (TOML, YAML, JSON/JSON5) configuration loading and
  * ordered format-layer discovery. Keeps `TomlConfig` untouched for single-format TOML callers.
  */
object ConfigLoader:
  /** Load an explicit ordered list of mixed-format files relative to `directory`. */
  def loadFiles(
      directory: Path,
      paths: Vector[String],
      registry: FormatRegistry = Formats.standard,
      options: MergeOptions = MergeOptions(),
      defaults: Map[KeyPath, String] = Map.empty,
      envPrefix: Option[String] = None,
      env: Map[String, String] = Map.empty
  ): MixedConfig < (Sync & Abort[ConfigError]) =
    Sync.defer {
      val read =
        paths.foldLeft[Result[ConfigError, Vector[RawLayer]]](Result.succeed(Vector.empty)) {
          (acc, rel) =>
            acc.flatMap { layers =>
              readText(directory.resolve(rel), rel).map(text => layers :+ RawLayer(rel, text))
            }
        }
      Abort.get(
        read.flatMap(
          MixedConfig.load(_, registry, options, defaults, envPrefix, env)
        )
      )
    }

  /** Discover and merge mixed-format layers in `directory` using exact case-sensitive directory
    * listings across `<app>.<ext>`, `.<app>/<app>.<ext>`, and `.config/<app>/config.<ext>`.
    */
  def discover(
      directory: Path,
      app: AppName,
      registry: FormatRegistry = Formats.standard,
      layers: Option[FormatLayers] = None,
      options: MergeOptions = MergeOptions(),
      defaults: Map[KeyPath, String] = Map.empty,
      env: Map[String, String] = Map.empty
  ): MixedConfig < (Sync & Abort[ConfigError]) =
    Sync.defer {
      // Validate FormatLayers against FormatRegistry before touching the filesystem (R74).
      val preflight = layers.fold[Result[ConfigError, Unit]](Result.succeed(()))(
        _.validateAgainst(registry)
      )
      Abort.get(preflight).map { _ =>
        val dirVirtual = VirtualPath.parse("/").getOrElse(sys.error("root"))
        val rootEntries = listNames(directory)
        val hiddenEntries =
          if rootEntries.contains("." + app.value) then
            listNames(directory.resolve("." + app.value))
          else Vector.empty
        val dotConfigEntries =
          if rootEntries.contains(".config") then
            val cfgDir = directory.resolve(".config")
            if listNames(cfgDir).contains(app.value) then listNames(cfgDir.resolve(app.value))
            else Vector.empty
          else Vector.empty

        val loaded = MixedDiscovery
          .selectCandidates(
            app = app,
            directory = dirVirtual,
            rootEntries = rootEntries,
            hiddenAppEntries = hiddenEntries,
            dotConfigEntries = dotConfigEntries,
            registry = registry,
            layers = layers
          )
          .flatMap { selected =>
            selected
              .foldLeft[Result[ConfigError, Vector[RawLayer]]](Result.succeed(Vector.empty)) {
                (acc, vpath) =>
                  acc.flatMap { raw =>
                    val rel = vpath.value.stripPrefix("/")
                    readText(directory.resolve(rel), rel).map(text => raw :+ RawLayer(rel, text))
                  }
              }
              .flatMap { rawLayers =>
                MixedConfig.load(
                  rawLayers,
                  registry = registry,
                  options = options,
                  defaults = defaults,
                  envPrefix = Some(app.envPrefix),
                  env = env
                )
              }
          }
        Abort.get(loaded)
      }
    }

  private def listNames(dir: Path): Vector[String] =
    if !Files.isDirectory(dir) then Vector.empty
    else
      try Using.resource(Files.list(dir))(_.iterator.asScala.map(_.getFileName.toString).toVector)
      catch case NonFatal(_) => Vector.empty

  private def readText(target: Path, displayPath: String): Result[ConfigError, String] =
    try Result.succeed(Files.readString(target))
    catch
      case _: NoSuchFileException => Result.fail(ConfigError.File(displayPath, FileProblem.Missing))
      case NonFatal(_) => Result.fail(ConfigError.File(displayPath, FileProblem.Unreadable))
end ConfigLoader
