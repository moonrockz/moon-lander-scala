package moonrockz.lander.config

import java.util.Locale
import kyo.Result

/** Controls YAML 1.2 feature restrictions. */
enum YamlProfile:
  /** Expands bounded aliases, allows null and core tags; rejects merge keys and multi-doc streams.
    */
  case Default

  /** Rejects anchors, aliases, null values, non-core tags, merge keys, non-mapping roots, and
    * multi-doc streams.
    */
  case Strict

/** Pure parser for one configuration serialization format. */
trait ConfigFormat:
  def name: String
  def extensions: Vector[FormatExtension]

  /** Parse configuration text into a root table of `Value`s with null mapping fields omitted. */
  def parse(text: String, path: String): Result[ConfigError, Map[String, Value]] =
    parseRaw(text, path).map(ParsedValue.toValueMap)

  /** Internal parse preserving `ParsedValue.Null` for duplicate-key, secret, and overlay checks. */
  private[config] def parseRaw(
      text: String,
      path: String
  ): Result[ConfigError, Map[String, ParsedValue]]

/** Immutable set of registered configuration formats looked up by lowercase file extension. */
final class FormatRegistry private (val formats: Vector[ConfigFormat]):
  private val byExt: Map[String, ConfigFormat] =
    formats.foldLeft(Map.empty[String, ConfigFormat]) { (acc, fmt) =>
      fmt.extensions.foldLeft(acc) { (m, ext) =>
        if m.contains(ext.value) then m else m.updated(ext.value, fmt)
      }
    }

  /** All registered extensions in registration order (deduplicated). */
  def extensions: Vector[FormatExtension] =
    formats.flatMap(_.extensions).distinct

  /** Check whether an extension is handled by any registered format. */
  def supports(ext: FormatExtension): Boolean = byExt.contains(ext.value)

  /** Select the format matching the lowercase file extension of `path`. */
  def formatFor(path: String): Result[ConfigError, ConfigFormat] =
    val slash = math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))
    val fileName = if slash >= 0 then path.drop(slash + 1) else path
    val dot = fileName.lastIndexOf('.')
    if dot > 0 && dot < fileName.length - 1 then
      val rawExt = fileName.drop(dot + 1).toLowerCase(Locale.ROOT)
      byExt.get(rawExt) match
        case Some(fmt) => Result.succeed(fmt)
        case None => Result.fail(ConfigError.UnsupportedFormat(path, extensions))
    else Result.fail(ConfigError.UnsupportedFormat(path, extensions))

  /** Parse `text` using the format selected by `path`'s extension. */
  def parse(path: String, text: String): Result[ConfigError, Map[String, Value]] =
    formatFor(path).flatMap(_.parse(text, path))

  private[config] def parseRaw(
      path: String,
      text: String
  ): Result[ConfigError, Map[String, ParsedValue]] =
    formatFor(path).flatMap(_.parseRaw(text, path))
end FormatRegistry

object FormatRegistry:
  def create(formats: Vector[ConfigFormat]): FormatRegistry =
    new FormatRegistry(formats)

/** Standard portable configuration formats available across JVM, Scala.js, and Scala Native. */
object Formats:
  val toml: ConfigFormat = TomlFormat
  def yaml(profile: YamlProfile = YamlProfile.Default): ConfigFormat = YamlFormat(profile)
  val json5: ConfigFormat = Json5Format
  val standard: FormatRegistry = FormatRegistry.create(Vector(toml, yaml(), json5))
