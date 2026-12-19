package moonrockz.lander.config

import kyo.Result
import moonrockz.lander.core.AppName

/** Format alternatives sharing one precedence step. At most one candidate may exist in a group. */
final case class FormatGroup private (extensions: Vector[FormatExtension])
object FormatGroup:
  def create(extensions: Vector[FormatExtension]): Result[ConfigError, FormatGroup] =
    if extensions.isEmpty then
      Result.fail(ConfigError.ConventionPolicy("format group", ConventionRule.EmptyFormatGroup))
    else
      val seen = scala.collection.mutable.Set.empty[String]
      extensions.find(ext => !seen.add(ext.value)) match
        case Some(dup) =>
          Result.fail(ConfigError.ConventionPolicy(dup.value, ConventionRule.DuplicateExtension))
        case None => Result.succeed(new FormatGroup(extensions))

/** Explicit precedence order of format groups. Later groups win shared keys regardless of parser
  * registration order.
  */
final case class FormatLayers private (groups: Vector[FormatGroup]):
  def extensions: Vector[FormatExtension] = groups.flatMap(_.extensions)

  /** Validate every declared extension is registered in `registry` before any I/O occurs. */
  def validateAgainst(registry: FormatRegistry): Result[ConfigError, Unit] =
    extensions.find(ext => !registry.supports(ext)) match
      case Some(missing) =>
        Result.fail(
          ConfigError.ConventionPolicy(missing.value, ConventionRule.UnregisteredExtension)
        )
      case None => Result.succeed(())

object FormatLayers:
  def create(groups: Vector[FormatGroup]): Result[ConfigError, FormatLayers] =
    if groups.isEmpty then
      Result.fail(ConfigError.ConventionPolicy("format order", ConventionRule.EmptyFormatOrder))
    else
      val seen = scala.collection.mutable.Set.empty[String]
      groups.flatMap(_.extensions).find(ext => !seen.add(ext.value)) match
        case Some(dup) =>
          Result.fail(ConfigError.ConventionPolicy(dup.value, ConventionRule.DuplicateExtension))
        case None => Result.succeed(new FormatLayers(groups))

/** Pure mixed-format candidate discovery and ordered loading across the three standard layouts:
  * `<app>.<ext>`, `.<app>/<app>.<ext>`, and `.config/<app>/config.<ext>`.
  */
object MixedDiscovery:
  private def childPath(dir: VirtualPath, rel: String): VirtualPath =
    dir.child(RelativePath.parse(rel).getOrElse(sys.error("checked convention path")))

  /** Select ordered candidate files in deterministic layout-then-extension order.
    *
    * Without `layers`, all registered extensions share one candidate pool and multiple matches fail
    * with `ConfigError.Ambiguous`. With `layers`, each `FormatGroup` allows at most one candidate
    * across all three layouts and matching groups are returned in declared group order.
    */
  def selectCandidates(
      app: AppName,
      directory: VirtualPath,
      rootEntries: Vector[String],
      hiddenAppEntries: Vector[String] = Vector.empty,
      dotConfigEntries: Vector[String] = Vector.empty,
      registry: FormatRegistry = Formats.standard,
      layers: Option[FormatLayers] = None
  ): Result[ConfigError, Vector[VirtualPath]] =
    val rootSet = rootEntries.toSet
    val hiddenSet = hiddenAppEntries.toSet
    val dotConfigSet = dotConfigEntries.toSet

    def candidatesFor(exts: Vector[FormatExtension]): Vector[VirtualPath] =
      val rootMatches = exts.flatMap { ext =>
        val file = s"${app.value}.${ext.value}"
        Option.when(rootSet.contains(file))(childPath(directory, file))
      }
      val hiddenMatches = exts.flatMap { ext =>
        val file = s"${app.value}.${ext.value}"
        Option.when(hiddenSet.contains(file))(childPath(directory, s".${app.value}/$file"))
      }
      val dotConfigMatches = exts.flatMap { ext =>
        val file = s"config.${ext.value}"
        Option.when(dotConfigSet.contains(file))(
          childPath(directory, s".config/${app.value}/$file")
        )
      }
      rootMatches ++ hiddenMatches ++ dotConfigMatches
    end candidatesFor

    layers match
      case None =>
        val found = candidatesFor(registry.extensions)
        if found.size > 1 then Result.fail(ConfigError.Ambiguous(found.map(_.value)))
        else Result.succeed(found)
      case Some(formatLayers) =>
        formatLayers.validateAgainst(registry).flatMap { _ =>
          formatLayers.groups.foldLeft[Result[ConfigError, Vector[VirtualPath]]](
            Result.succeed(Vector.empty)
          ) { (acc, group) =>
            acc.flatMap { chosen =>
              val found = candidatesFor(group.extensions)
              if found.size > 1 then Result.fail(ConfigError.Ambiguous(found.map(_.value)))
              else Result.succeed(chosen ++ found)
            }
          }
        }
    end match
  end selectCandidates

  /** Pure end-to-end mixed-format discovery and merge over an in-memory file map. */
  def load(
      app: AppName,
      directory: VirtualPath,
      rootEntries: Vector[String],
      hiddenAppEntries: Vector[String] = Vector.empty,
      dotConfigEntries: Vector[String] = Vector.empty,
      files: Map[VirtualPath, String],
      registry: FormatRegistry = Formats.standard,
      layers: Option[FormatLayers] = None,
      options: MergeOptions = MergeOptions(),
      defaults: Map[KeyPath, String] = Map.empty,
      env: Map[String, String] = Map.empty
  ): Result[ConfigError, MixedConfig] =
    selectCandidates(
      app,
      directory,
      rootEntries,
      hiddenAppEntries,
      dotConfigEntries,
      registry,
      layers
    ).flatMap { paths =>
      paths
        .foldLeft[Result[ConfigError, Vector[RawLayer]]](Result.succeed(Vector.empty)) {
          (acc, path) =>
            acc.flatMap { raw =>
              files.get(path) match
                case Some(text) => Result.succeed(raw :+ RawLayer(path.value, text))
                case None => Result.fail(ConfigError.File(path.value, FileProblem.Missing))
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
end MixedDiscovery
