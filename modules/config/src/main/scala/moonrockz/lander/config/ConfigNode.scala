package moonrockz.lander.config

import kyo.Result

/** Read-only decoding view. Children carry the rank-ordered origins of their winning values. */
final class ConfigNode private (
    val value: Value,
    val fields: Map[String, ConfigNode],
    private[config] val rankedOrigins: Vector[(Int, Origin)]
):
  /** The latest winning origin of this node, if any. */
  def origin: Option[Origin] = rankedOrigins.lastOption.map(_._2)

  private[config] def at(path: Vector[String]): Option[ConfigNode] =
    path.foldLeft(Option(this))((node, name) => node.flatMap(_.fields.get(name)))

  /** The node at `path` below this node. A field step may hold any name, also one with a dot, which
    * a `KeyPath` cannot hold. `None` when a step names no field, and for every index step.
    */
  def section(path: DecodePath): Option[ConfigNode] =
    path.steps.foldLeft(Option(this)) {
      case (node, PathStep.Field(name)) => node.flatMap(_.fields.get(name))
      case (_, PathStep.Index(_)) => None
    }

  private def leaves: Iterator[(Int, Origin)] = value match
    case Value.Table(_) => fields.valuesIterator.flatMap(_.leaves)
    case _ => rankedOrigins.iterator

  /** Blame surviving leaves in merge order, or the table itself when it has no leaves. */
  def sources: Vector[Origin] =
    val contributors = leaves.toVector.sortBy(_._1).map(_._2).distinct
    if contributors.isEmpty then rankedOrigins.sortBy(_._1).map(_._2).distinct else contributors

  /** Reconstruct the full immutable `Value` tree represented by this node. */
  def toValue: Value = value match
    case Value.Table(_) => Value.Table(fields.view.mapValues(_.toValue).toMap)
    case other => other

  private[config] def overlay(input: Value, source: Origin, order: Int): ConfigNode =
    input match
      case Value.Table(entries) =>
        val merged = entries.foldLeft(fields) { case (previous, (name, child)) =>
          val base = previous.getOrElse(name, ConfigNode.empty)
          previous.updated(name, base.overlay(child, source, order))
        }
        new ConfigNode(ConfigNode.table, merged, Vector(order -> source))
      case scalar => new ConfigNode(scalar, Map.empty, Vector(order -> source))

  /** Overlay a validated `ParsedValue` honoring null-overlay preservation, secret-ref leaf
    * isolation, list merge policies (`Replace`, `Append`, `MergeByKey`), and rank-ordered origins.
    */
  private[config] def overlayParsed(
      input: ParsedValue,
      source: Origin,
      order: Int,
      options: MergeOptions,
      path: Vector[String]
  ): Result[ConfigError, ConfigNode] =
    input match
      case ParsedValue.Null => Result.succeed(this)
      case ParsedValue.Secret(ref) =>
        Result.succeed(new ConfigNode(Value.Secret(ref), Map.empty, Vector(order -> source)))
      case ParsedValue.Table(entries) =>
        if entries.nonEmpty && entries.values.forall(ParsedValue.isAllNull) then
          Result.succeed(this)
        else
          val nonNull = entries.filterNot(kv => ParsedValue.isAllNull(kv._2))
          val isBaseTable = value match
            case Value.Table(_) => true
            case _ => false
          val startFields = if isBaseTable then fields else Map.empty[String, ConfigNode]
          nonNull.toVector
            .sortBy(_._1)
            .foldLeft[Result[ConfigError, Map[String, ConfigNode]]](Result.succeed(startFields)) {
              case (acc, (name, child)) =>
                acc.flatMap { current =>
                  val existing = current.getOrElse(name, ConfigNode.empty)
                  existing
                    .overlayParsed(child, source, order, options, path :+ name)
                    .map(updated =>
                      if updated eq ConfigNode.empty then current
                      else current.updated(name, updated)
                    )
                }
            }
            .map(merged => new ConfigNode(ConfigNode.table, merged, Vector(order -> source)))
      case ParsedValue.Elements(overlayItems) =>
        val policy = options.policyFor(path)
        val overlayValues = overlayItems.map(ParsedValue.toValue)
        policy match
          case MergePolicy.Replace =>
            Result.succeed(
              new ConfigNode(Value.Elements(overlayValues), Map.empty, Vector(order -> source))
            )
          case MergePolicy.Append =>
            value match
              case Value.Elements(baseItems) =>
                Result.succeed(
                  new ConfigNode(
                    Value.Elements(baseItems ++ overlayValues),
                    Map.empty,
                    rankedOrigins :+ (order -> source)
                  )
                )
              case _ =>
                Result.succeed(
                  new ConfigNode(Value.Elements(overlayValues), Map.empty, Vector(order -> source))
                )
          case MergePolicy.MergeByKey(keyName) =>
            ConfigNode.mergeByKey(
              base = this,
              overlayItems = overlayItems,
              keyName = keyName,
              source = source,
              order = order,
              options = options,
              path = path
            )
        end match
      case other =>
        Result.succeed(
          new ConfigNode(ParsedValue.toValue(other), Map.empty, Vector(order -> source))
        )
end ConfigNode

object ConfigNode:
  private val table = Value.Table(Map.empty)
  private[config] val empty = new ConfigNode(table, Map.empty, Vector.empty)

  /** Materialize an immutable `ConfigValue` into an origin-free `ConfigNode`. */
  def fromValue(value: ConfigValue): ConfigNode =
    value match
      case ConfigValue.Record(fields) =>
        new ConfigNode(table, fields.view.mapValues(fromValue).toMap, Vector.empty)
      case ConfigValue.Sequence(items) =>
        new ConfigNode(Value.Elements(items.map(toRawValue)), Map.empty, Vector.empty)
      case ConfigValue.Text(s) => new ConfigNode(Value.Text(s), Map.empty, Vector.empty)
      case ConfigValue.Whole(n) => new ConfigNode(Value.Whole(n), Map.empty, Vector.empty)
      case ConfigValue.Decimal(d) => new ConfigNode(Value.Decimal(d), Map.empty, Vector.empty)
      case ConfigValue.Flag(b) => new ConfigNode(Value.Flag(b), Map.empty, Vector.empty)
      case ConfigValue.Null => new ConfigNode(Value.Other, Map.empty, Vector.empty)

  private def toRawValue(value: ConfigValue): Value = value match
    case ConfigValue.Record(fields) => Value.Table(fields.view.mapValues(toRawValue).toMap)
    case ConfigValue.Sequence(items) => Value.Elements(items.map(toRawValue))
    case ConfigValue.Text(s) => Value.Text(s)
    case ConfigValue.Whole(n) => Value.Whole(n)
    case ConfigValue.Decimal(d) => Value.Decimal(d)
    case ConfigValue.Flag(b) => Value.Flag(b)
    case ConfigValue.Null => Value.Other

  /** Materialize a raw `Value` (such as a list element) into a `ConfigNode` retaining ranked
    * origins.
    */
  private[config] def fromRawWithOrigins(
      value: Value,
      rankedOrigins: Vector[(Int, Origin)]
  ): ConfigNode = value match
    case Value.Table(fields) =>
      new ConfigNode(
        table,
        fields.view.mapValues(fromRawWithOrigins(_, rankedOrigins)).toMap,
        rankedOrigins
      )
    case other => new ConfigNode(other, Map.empty, rankedOrigins)

  private[config] def fromValueWithDefaultOrigin(value: ConfigValue): ConfigNode =
    fromRawWithOrigins(toRawValue(value), Vector(0 -> Origin.BindingDefault))

  private[config] def tableWith(
      fields: Map[String, ConfigNode],
      rankedOrigins: Vector[(Int, Origin)]
  ): ConfigNode =
    new ConfigNode(table, fields, rankedOrigins)

  private enum ScalarKey:
    case Str(s: String)
    case IntKey(n: Long)
    case DecKey(d: Double)
    case BoolKey(b: Boolean)

  private def extractKey(
      item: Value,
      keyName: String,
      path: Vector[String],
      index: Int,
      source: String
  ): Result[ConfigError, ScalarKey] =
    def failKey =
      Result.fail(ConfigError.MergeKey(DecodePath(path.map(PathStep.Field(_))), index, source))
    item match
      case Value.Table(fields) =>
        fields.get(keyName) match
          case Some(Value.Text(s)) => Result.succeed(ScalarKey.Str(s))
          case Some(Value.Whole(n)) => Result.succeed(ScalarKey.IntKey(n))
          case Some(Value.Decimal(d)) if !d.isNaN => Result.succeed(ScalarKey.DecKey(d))
          case Some(Value.Flag(b)) => Result.succeed(ScalarKey.BoolKey(b))
          case _ => failKey
      case _ => failKey
  end extractKey

  private def mergeByKey(
      base: ConfigNode,
      overlayItems: Vector[ParsedValue],
      keyName: MergeKeyName,
      source: Origin,
      order: Int,
      options: MergeOptions,
      path: Vector[String]
  ): Result[ConfigError, ConfigNode] =
    val decodePath = DecodePath(path.map(PathStep.Field(_)))
    val baseItems = base.value match
      case Value.Elements(items) => items
      case _ => Vector.empty
    val baseSource = base.origin.map(_.source).getOrElse(source.source)

    // Validate base items and build index map.
    val indexedBase = baseItems.zipWithIndex.foldLeft[
      Result[ConfigError, (Vector[Value], Map[ScalarKey, Int])]
    ](Result.succeed((Vector.empty, Map.empty))) { case (acc, (item, idx)) =>
      acc.flatMap { case (items, indexMap) =>
        extractKey(item, keyName.value, path, idx, baseSource).flatMap { k =>
          if indexMap.contains(k) then
            Result.fail(ConfigError.MergeKey(decodePath, idx, baseSource))
          else Result.succeed((items :+ item, indexMap.updated(k, items.size)))
        }
      }
    }

    indexedBase.flatMap { case (initialItems, initialIndex) =>
      overlayItems.zipWithIndex
        .foldLeft[
          Result[ConfigError, (Vector[Value], Map[ScalarKey, Int], Set[ScalarKey])]
        ](Result.succeed((initialItems, initialIndex, Set.empty))) {
          case (acc, (overlayParsed, idx)) =>
            acc.flatMap { case (items, indexMap, seenOverlay) =>
              val overlayRaw = ParsedValue.toValue(overlayParsed)
              extractKey(overlayRaw, keyName.value, path, idx, source.source).flatMap { k =>
                if seenOverlay.contains(k) then
                  Result.fail(ConfigError.MergeKey(decodePath, idx, source.source))
                else
                  indexMap.get(k) match
                    case Some(pos) =>
                      val existingNode = fromRawWithOrigins(items(pos), base.rankedOrigins)
                      existingNode
                        .overlayParsed(overlayParsed, source, order, options, path)
                        .map { mergedNode =>
                          (
                            items.updated(pos, mergedNode.toValue),
                            indexMap,
                            seenOverlay + k
                          )
                        }
                    case None =>
                      Result.succeed(
                        (
                          items :+ overlayRaw,
                          indexMap.updated(k, items.size),
                          seenOverlay + k
                        )
                      )
              }
            }
        }
        .map { case (mergedItems, _, _) =>
          val origins =
            if base.value.isInstanceOf[Value.Elements] then base.rankedOrigins :+ (order -> source)
            else Vector(order -> source)
          new ConfigNode(Value.Elements(mergedItems), Map.empty, origins)
        }
    }
  end mergeByKey
end ConfigNode
