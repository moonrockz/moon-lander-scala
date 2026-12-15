package moonrockz.lander.config

import kyo.Result

/** Structural input for text binding. Only text and table members carry payloads. */
enum Value:
  case Text(value: String)
  case Table(fields: Map[String, Value])
  case Bool, Integer, Array, Other

/** A snapshot only retains declared keys. Bindings never consult process state. */
trait Config:
  def lookup(key: KeyPath): Option[Located[Value]]

  final def text(key: KeyPath): Result[ConfigError, Located[String]] =
    lookup(key) match
      case None => Result.fail(ConfigError.Missing(key))
      case Some(Located(Value.Text(value), source)) => Result.succeed(Located(value, source))
      case Some(entry) => Result.fail(ConfigError.WrongType(key, entry.origin))

object Config extends ConfigProvider:
  private type Entries = Map[KeyPath, Located[Value]]

  final private class Snapshot(entries: Entries) extends Config:
    def lookup(key: KeyPath) = entries.get(key)

  def defaults(values: Map[KeyPath, String]): Config = new Snapshot(initial(values))

  private def initial(values: Map[KeyPath, String]): Entries =
    values.map((key, text) => key -> Located[Value](Value.Text(text), Origin.Defaults))

  def resolve(input: Inputs): Result[ConfigError, Config] =
    val path = input.selection.path(input.app)
    val primary = input.file match
      case Result.Failure(FileProblem.Missing) if input.selection == Selection.ImplicitFile =>
        Result.succeed(Map.empty[String, Value])
      case other => other.mapFailure(ConfigError.File(path, _))
    for
      file <- primary
      variables <- Environment.layers(input.app.envPrefix, input.env)
    yield
      val keys = input.defaults.keySet ++ input.required
      val layers = (Origin.File(path), Value.Table(file)) +: variables
      val entries = layers.foldLeft(initial(input.defaults)) { case (previous, (source, root)) =>
        keys.foldLeft(previous) { (current, key) =>
          overlay(current, key, source, root, key.segments)
        }
      }
      new Snapshot(entries)
  end resolve

  // An absent member leaves the old value intact. A non-object ancestor clears it.
  @scala.annotation.tailrec
  private def overlay(
      entries: Entries,
      key: KeyPath,
      source: Origin,
      value: Value,
      remaining: Vector[String]
  ): Entries =
    if remaining.isEmpty then
      val leaf = value match
        case Value.Table(_) => Value.Table(Map.empty)
        case other => other
      entries.updated(key, Located(leaf, source))
    else
      value match
        case Value.Table(fields) =>
          fields.get(remaining.head) match
            case None => entries
            case Some(child) => overlay(entries, key, source, child, remaining.tail)
        case _ => entries.removed(key)
end Config
