package moonrockz.lander.config

/** Read-only decoding view. Children carry the origins of their winning values. */
final class ConfigNode private (
    val value: Value,
    val fields: Map[String, ConfigNode],
    val origin: Option[Origin],
    private val rank: Int
):
  private[config] def at(path: Vector[String]): Option[ConfigNode] =
    path.foldLeft(Option(this))((node, name) => node.flatMap(_.fields.get(name)))

  private def leaves: Iterator[(Int, Origin)] = value match
    case Value.Table(_) => fields.valuesIterator.flatMap(_.leaves)
    case _ => origin.iterator.map(rank -> _)

  /** Blame surviving leaves in merge order, or the table itself when it has no leaves. */
  def sources: Vector[Origin] =
    val contributors = leaves.toVector.sortBy(_._1).map(_._2).distinct
    if contributors.isEmpty then origin.toVector else contributors

  private[config] def overlay(input: Value, source: Origin, order: Int): ConfigNode =
    input match
      case Value.Table(entries) =>
        val merged = entries.foldLeft(fields) { case (previous, (name, child)) =>
          val base = previous.getOrElse(name, ConfigNode.empty)
          previous.updated(name, base.overlay(child, source, order))
        }
        new ConfigNode(ConfigNode.table, merged, Some(source), order)
      case scalar => new ConfigNode(scalar, Map.empty, Some(source), order)
end ConfigNode

object ConfigNode:
  private val table = Value.Table(Map.empty)
  private[config] val empty = new ConfigNode(table, Map.empty, None, 0)

  def fromValue(value: ConfigValue): ConfigNode =
    value match
      case ConfigValue.Record(fields) =>
        new ConfigNode(table, fields.view.mapValues(fromValue).toMap, None, 0)
      case ConfigValue.Text(s) => new ConfigNode(Value.Text(s), Map.empty, None, 0)
      case ConfigValue.Whole(n) => new ConfigNode(Value.Whole(n), Map.empty, None, 0)
      case ConfigValue.Flag(b) => new ConfigNode(Value.Flag(b), Map.empty, None, 0)
