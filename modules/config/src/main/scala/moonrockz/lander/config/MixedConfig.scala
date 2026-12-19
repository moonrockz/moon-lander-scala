package moonrockz.lander.config

import kyo.Result

/** One raw configuration document with its path (used for format dispatch and origin attribution).
  */
final case class RawLayer(path: String, text: String, origin: Option[Origin] = None):
  def resolvedOrigin: Origin = origin.getOrElse(Origin.File(path))

/** Immutable merged configuration produced from ordered mixed-format layers. */
final class MixedConfig private (
    val root: ConfigNode,
    val layers: Vector[Origin]
):
  /** Look up a nested section or leaf node without consulting external sources. */
  def section(key: KeyPath): Option[ConfigNode] = root.at(key.segments)

  /** Return a redacted display copy of the entire configuration without mutating this snapshot. */
  def redacted(policy: RedactionPolicy = RedactionPolicy.default): Value =
    Redaction.redact(root, policy)

object MixedConfig:
  /** Parse and merge ordered mixed-format layers (YAML, JSON/JSON5, TOML), optional defaults, and
    * optional environment variables with exact scalar/object replacement, null preservation,
    * secret-reference isolation, and rank-ordered provenance.
    */
  def load(
      layers: Vector[RawLayer],
      registry: FormatRegistry = Formats.standard,
      options: MergeOptions = MergeOptions(),
      defaults: Map[KeyPath, String] = Map.empty,
      envPrefix: Option[String] = None,
      env: Map[String, String] = Map.empty
  ): Result[ConfigError, MixedConfig] =
    val initialNode = defaults.foldLeft(ConfigNode.empty) { case (root, (key, text)) =>
      val nested =
        key.segments.foldRight[Value](Value.Text(text))((k, v) => Value.Table(Map(k -> v)))
      root.overlay(nested, Origin.Defaults, 0)
    }

    val mergedFiles = layers.zipWithIndex.foldLeft[
      Result[ConfigError, (ConfigNode, Vector[Origin])]
    ](Result.succeed((initialNode, Vector.empty))) { case (acc, (layer, index)) =>
      acc.flatMap { case (node, origins) =>
        val src = layer.resolvedOrigin
        for
          rawFields <- registry.parseRaw(layer.path, layer.text)
          checked <- ParsedValue.resolveSecrets(rawFields, src.source, options.secretSyntax)
          updated <- node.overlayParsed(
            ParsedValue.Table(checked),
            src,
            index + 1,
            options,
            Vector.empty
          )
        yield (updated, origins :+ src)
      }
    }

    mergedFiles.flatMap { case (node, fileOrigins) =>
      envPrefix match
        case None => Result.succeed(new MixedConfig(node, fileOrigins))
        case Some(prefix) =>
          Environment.layers(prefix, env).flatMap { envLayers =>
            val baseRank = layers.size + 1
            envLayers.zipWithIndex
              .foldLeft[Result[ConfigError, ConfigNode]](Result.succeed(node)) {
                case (acc, ((origin, value), idx)) =>
                  acc.flatMap { current =>
                    val parsed = ParsedValue.fromValue(value) match
                      case ParsedValue.Table(fields) =>
                        ParsedValue
                          .resolveSecrets(fields, origin.source, options.secretSyntax)
                          .map(ParsedValue.Table(_))
                      case other => Result.succeed(other)
                    parsed.flatMap(
                      current.overlayParsed(_, origin, baseRank + idx, options, Vector.empty)
                    )
                  }
              }
              .map(finalRoot => new MixedConfig(finalRoot, fileOrigins ++ envLayers.map(_._1)))
          }
    }
  end load
end MixedConfig

/** Pure display redaction replacing sensitive subtrees with `<redacted>` without mutation. */
object Redaction:
  val redactedText: String = "<redacted>"

  /** Redact a resolved `ConfigNode` tree using its full reconstructed `Value`. */
  def redact(node: ConfigNode, policy: RedactionPolicy = RedactionPolicy.default): Value =
    redactValue(node.toValue, policy)

  /** Redact an immutable `Value` tree across tables and sequences. */
  def redactValue(value: Value, policy: RedactionPolicy = RedactionPolicy.default): Value =
    value match
      case Value.Table(fields) =>
        Value.Table(fields.map { case (k, v) =>
          if policy.isSensitive(k) then k -> Value.Text(redactedText)
          else k -> redactValue(v, policy)
        })
      case Value.Elements(items) =>
        Value.Elements(items.map(redactValue(_, policy)))
      case Value.Secret(_) => Value.Text(redactedText)
      case other => other

  /** Redact an immutable `ConfigValue` tree across records and sequences. */
  def redactConfigValue(
      value: ConfigValue,
      policy: RedactionPolicy = RedactionPolicy.default
  ): ConfigValue =
    value match
      case ConfigValue.Record(fields) =>
        ConfigValue.Record(fields.map { case (k, v) =>
          if policy.isSensitive(k) then k -> ConfigValue.Text(redactedText)
          else k -> redactConfigValue(v, policy)
        })
      case ConfigValue.Sequence(items) =>
        ConfigValue.Sequence(items.map(redactConfigValue(_, policy)))
      case other => other
end Redaction
