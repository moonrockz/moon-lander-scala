package moonrockz.lander.config

import kyo.Result

/** Internal parser representation preserving `Null` through duplicate-key detection, secret
  * validation, and overlay merging so null fields never leak into public `Value` or `ConfigNode`.
  */
private[config] enum ParsedValue:
  case Null
  case Text(value: String)
  case Whole(value: Long)
  case Decimal(value: Double)
  case Flag(value: Boolean)
  case Elements(items: Vector[ParsedValue])
  case Table(fields: Map[String, ParsedValue])
  case Secret(ref: SecretRef)
  case Other

private[config] object ParsedValue:
  private val secretFields = Set("env", "file", "command", "keyring")

  /** True for `Null` and non-empty tables whose entries are all recursively null. Explicit empty
    * tables `{}` return `false` so empty tables remain preserved.
    */
  def isAllNull(value: ParsedValue): Boolean = value match
    case ParsedValue.Null => true
    case ParsedValue.Table(entries) if entries.nonEmpty => entries.values.forall(isAllNull)
    case _ => false

  def fromValue(value: Value): ParsedValue = value match
    case Value.Text(s) => ParsedValue.Text(s)
    case Value.Whole(n) => ParsedValue.Whole(n)
    case Value.Decimal(d) => ParsedValue.Decimal(d)
    case Value.Flag(b) => ParsedValue.Flag(b)
    case Value.Secret(ref) => ParsedValue.Secret(ref)
    case Value.Elements(items) => ParsedValue.Elements(items.map(fromValue))
    case Value.Table(fields) => ParsedValue.Table(fields.view.mapValues(fromValue).toMap)
    case Value.Bool | Value.Integer | Value.Array | Value.Other => ParsedValue.Other

  /** Convert a validated `ParsedValue` to public `Value`, omitting null and null-only subtrees. */
  def toValue(value: ParsedValue): Value = value match
    case ParsedValue.Null => Value.Other
    case ParsedValue.Text(s) => Value.Text(s)
    case ParsedValue.Whole(n) => Value.Whole(n)
    case ParsedValue.Decimal(d) => Value.Decimal(d)
    case ParsedValue.Flag(b) => Value.Flag(b)
    case ParsedValue.Secret(ref) => Value.Secret(ref)
    case ParsedValue.Elements(items) => Value.Elements(items.map(toValue))
    case ParsedValue.Table(fields) =>
      Value.Table(fields.iterator.collect {
        case (k, v) if !isAllNull(v) => k -> toValue(v)
      }.toMap)
    case ParsedValue.Other => Value.Other

  def toValueMap(fields: Map[String, ParsedValue]): Map[String, Value] =
    fields.iterator.collect {
      case (k, v) if !isAllNull(v) => k -> toValue(v)
    }.toMap

  /** Validate and convert single-key secret reference tables under `syntax`. Never turns the
    * document root (depth 0) into a secret reference. Matches upstream `pkgs/config/secret.mbt`: a
    * single-key `{env|file|command: table}` is treated as an ordinary nested table.
    */
  def resolveSecrets(
      fields: Map[String, ParsedValue],
      source: String,
      syntax: SecretSyntax
  ): Result[ConfigError, Map[String, ParsedValue]] =
    syntax match
      case SecretSyntax.None => Result.succeed(fields)
      case SecretSyntax.Standard =>
        fields.toVector
          .sortBy(_._1)
          .foldLeft[Result[ConfigError, Map[String, ParsedValue]]](Result.succeed(Map.empty)) {
            case (acc, (k, v)) =>
              acc.flatMap(m =>
                resolveNode(v, Vector(PathStep.Field(k)), source).map(m.updated(k, _))
              )
          }

  private def resolveNode(
      value: ParsedValue,
      path: Vector[PathStep],
      source: String
  ): Result[ConfigError, ParsedValue] = value match
    case ParsedValue.Table(fields) if fields.size == 1 =>
      val (name, payload) = fields.head
      if secretFields(name) then
        val nestedTable = payload match
          case ParsedValue.Table(_) if name != "keyring" => true
          case _ => false
        if !nestedTable then
          parseSecretRef(name, payload) match
            case Some(ref) => Result.succeed(ParsedValue.Secret(ref))
            case None => Result.fail(ConfigError.InvalidSecret(DecodePath(path), source))
        else resolveTable(fields, path, source)
      else resolveTable(fields, path, source)
    case ParsedValue.Table(fields) => resolveTable(fields, path, source)
    case ParsedValue.Elements(items) =>
      items.zipWithIndex
        .foldLeft[Result[ConfigError, Vector[ParsedValue]]](Result.succeed(Vector.empty)) {
          case (acc, (item, idx)) =>
            acc.flatMap(xs => resolveNode(item, path :+ PathStep.Index(idx), source).map(xs :+ _))
        }
        .map(ParsedValue.Elements(_))
    case other => Result.succeed(other)

  private def resolveTable(
      fields: Map[String, ParsedValue],
      path: Vector[PathStep],
      source: String
  ): Result[ConfigError, ParsedValue] =
    fields.toVector
      .sortBy(_._1)
      .foldLeft[Result[ConfigError, Map[String, ParsedValue]]](Result.succeed(Map.empty)) {
        case (acc, (k, v)) =>
          acc.flatMap(m => resolveNode(v, path :+ PathStep.Field(k), source).map(m.updated(k, _)))
      }
      .map(ParsedValue.Table(_))

  private def parseSecretRef(name: String, payload: ParsedValue): Option[SecretRef] = name match
    case "env" =>
      payload match
        case ParsedValue.Text(s) => SecretRef.env(s).toEither.toOption
        case _ => None
    case "file" =>
      payload match
        case ParsedValue.Text(s) => SecretRef.file(s).toEither.toOption
        case _ => None
    case "command" =>
      payload match
        case ParsedValue.Elements(items) =>
          val parts = items.collect { case ParsedValue.Text(s) => s }
          if parts.size == items.size then SecretRef.command(parts).toEither.toOption else None
        case _ => None
    case "keyring" =>
      payload match
        case ParsedValue.Table(entries) if entries.size == 2 =>
          (entries.get("service"), entries.get("account")) match
            case (Some(ParsedValue.Text(svc)), Some(ParsedValue.Text(acct))) =>
              SecretRef.keyring(svc, acct).toEither.toOption
            case _ => None
        case _ => None
    case _ => None
end ParsedValue
