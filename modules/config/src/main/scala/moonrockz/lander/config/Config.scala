package moonrockz.lander.config

import kyo.Result

/** Adapter input. Integer and Bool are legacy kind markers with no recoverable payload. */
enum Value:
  case Text(value: String)
  case Table(fields: Map[String, Value])
  case Elements(items: Vector[Value])
  case Whole(value: Long)
  case Decimal(value: Double)
  case Flag(value: Boolean)
  case Secret(ref: SecretRef)
  case Bool, Integer, Array, Other

  def marker: Value = this match
    case Elements(_) => Array
    case Whole(_) => Integer
    case Decimal(_) => Other
    case Flag(_) => Bool
    case Secret(_) => Other
    case Table(children) => Table(children.view.mapValues(_.marker).toMap)
    case other => other
end Value

/** A snapshot only retains declared keys. Bindings never consult process state. */
trait Config:
  def lookup(key: KeyPath): Option[Located[Value]]

  final def text(key: KeyPath): Result[ConfigError, Located[String]] =
    lookup(key) match
      case None => Result.fail(ConfigError.Missing(key))
      case Some(Located(Value.Text(value), source)) => Result.succeed(Located(value, source))
      case Some(entry) => Result.fail(ConfigError.WrongType(key, entry.origin))

/** Resolve a section without reading process state. None means no input supplied the path. */
trait TypedProvider:
  def section(input: Inputs, key: KeyPath): Result[ConfigError, Option[ConfigNode]]

object Config extends ConfigProvider with TypedProvider:
  final private class Snapshot(entries: Map[KeyPath, Located[Value]]) extends Config:
    def lookup(key: KeyPath) = entries.get(key)

  def defaults(values: Map[KeyPath, String]): Config =
    new Snapshot(values.map((key, text) => key -> Located(Value.Text(text), Origin.Defaults)))

  def resolve(input: Inputs): Result[ConfigError, Config] =
    tree(input).map { root =>
      val keys = input.defaults.keySet ++ input.required
      new Snapshot(keys.iterator.flatMap { key =>
        root
          .at(key.segments)
          .flatMap(node => node.origin.map(o => key -> Located(node.value.marker, o)))
      }.toMap)
    }

  def section(input: Inputs, key: KeyPath): Result[ConfigError, Option[ConfigNode]] =
    tree(input).map(_.at(key.segments))

  private def tree(input: Inputs): Result[ConfigError, ConfigNode] =
    val path = input.selection.path(input.app)
    val primary = input.file match
      case Result.Failure(FileProblem.Missing) if input.selection == Selection.ImplicitFile =>
        Result.succeed(Map.empty[String, Value])
      case other => other.mapFailure(ConfigError.File(path, _))
    primary.flatMap(file =>
      Environment.layers(input.app.envPrefix, input.env).map { variables =>
        merge(input.defaults, Vector(Origin.File(path) -> Value.Table(file)) ++ variables)
      }
    )

  private[config] def merge(
      defaults: Map[KeyPath, String],
      layers: Vector[(Origin, Value)]
  ): ConfigNode =
    val initial = defaults.foldLeft(ConfigNode.empty) { case (root, (key, text)) =>
      val nested =
        key.segments.foldRight[Value](Value.Text(text))((k, v) => Value.Table(Map(k -> v)))
      root.overlay(nested, Origin.Defaults, 0)
    }
    layers.zipWithIndex.foldLeft(initial) { case (root, ((source, value), index)) =>
      root.overlay(value, source, index + 1)
    }
end Config
