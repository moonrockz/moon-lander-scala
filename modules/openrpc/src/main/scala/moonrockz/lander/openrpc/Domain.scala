package moonrockz.lander.openrpc

import kyo.Result

/** Checked OpenRPC document specification version (`1.3.2` or `1.4.<non-neg-int>`).
  *
  * Distinct from `Info.version`, which identifies the API/service version.
  */
final class DocumentVersion private[openrpc] (val value: String):
  def isLegacy132: Boolean = value == "1.3.2"
  def is14x: Boolean = value.startsWith("1.4.")

  override def equals(that: Any): Boolean =
    that match
      case other: DocumentVersion => this.value == other.value
      case _ => false

  override def hashCode: Int = value.hashCode
  override def toString: String = value

object DocumentVersion:
  given CanEqual[DocumentVersion, DocumentVersion] = CanEqual.derived

  val V1_3_2: DocumentVersion = new DocumentVersion("1.3.2")
  val V1_4_0: DocumentVersion = new DocumentVersion("1.4.0")

  def parse(text: String): Result[JsonDiagnostic, DocumentVersion] =
    if text == null || text.isEmpty then
      Result.fail(
        JsonDiagnostic(DiagnosticCode.UnsupportedVersion, "OpenRPC version must not be empty")
      )
    else if text == "1.3.2" then Result.succeed(V1_3_2)
    else if text.startsWith("1.4.") && text.length > 4 then
      val patch = text.substring(4)
      val allDigits = patch.forall(c => c >= '0' && c <= '9')
      val validPatch = allDigits && (patch == "0" || !patch.startsWith("0"))
      if validPatch then Result.succeed(new DocumentVersion(text))
      else
        Result.fail(
          JsonDiagnostic(
            DiagnosticCode.UnsupportedVersion,
            s"Unsupported OpenRPC version '$text' (expected 1.3.2 or 1.4.x)"
          )
        )
    else
      Result.fail(
        JsonDiagnostic(
          DiagnosticCode.UnsupportedVersion,
          s"Unsupported OpenRPC version '$text' (expected 1.3.2 or 1.4.x)"
        )
      )
end DocumentVersion

/** Checked non-empty OpenRPC method name. */
opaque type MethodName = String

object MethodName:
  given CanEqual[MethodName, MethodName] = CanEqual.derived

  def parse(text: String): Result[JsonDiagnostic, MethodName] =
    if text == null || text.isEmpty then
      Result.fail(JsonDiagnostic(DiagnosticCode.InvalidValue, "Method name must not be empty"))
    else Result.succeed(text)

  extension (name: MethodName) def value: String = name

/** OpenRPC component map key.
  *
  * `parse` enforces the OpenRPC 1.3.2 grammar `^[a-zA-Z0-9.\-_]+$`. `fromWire` preserves any
  * non-empty wire key so reading succeeds and version-specific normative/artifact validators
  * diagnose key grammar violations cleanly.
  */
final class ComponentKey private[openrpc] (val value: String, val isConforming: Boolean):
  override def equals(that: Any): Boolean =
    that match
      case other: ComponentKey => this.value == other.value
      case _ => false

  override def hashCode: Int = value.hashCode
  override def toString: String = value

object ComponentKey:
  given CanEqual[ComponentKey, ComponentKey] = CanEqual.derived

  def isConformingKey(text: String): Boolean =
    text != null && text.nonEmpty && text.forall { c =>
      (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
      c == '.' || c == '-' || c == '_'
    }

  def parse(text: String): Result[JsonDiagnostic, ComponentKey] =
    if isConformingKey(text) then Result.succeed(new ComponentKey(text, true))
    else
      Result.fail(
        JsonDiagnostic(
          DiagnosticCode.InvalidValue,
          s"Component key '$text' must match ^[a-zA-Z0-9.\\-_]+$$"
        )
      )

  def fromWire(text: String): ComponentKey =
    val safe = if text == null then "" else text
    new ComponentKey(safe, isConformingKey(safe))
end ComponentKey

/** Checked specification extension member name starting with `"x-"`. */
opaque type ExtensionName = String

object ExtensionName:
  given CanEqual[ExtensionName, ExtensionName] = CanEqual.derived

  def parse(text: String): Result[JsonDiagnostic, ExtensionName] =
    if text != null && text.startsWith("x-") then Result.succeed(text)
    else
      Result.fail(
        JsonDiagnostic(DiagnosticCode.InvalidValue, s"Extension name '$text' must start with 'x-'")
      )

  extension (name: ExtensionName) def value: String = name

/** Exact integer OpenRPC error code retaining its original `JsonNumber` spelling.
  *
  * Equality compares exact mathematical integer value (`1000` equals `1e3`) while `number` retains
  * the original JSON token for lossless round-trips.
  */
final class ErrorCode private[openrpc] (val number: JsonNumber):
  def numericKey: String = number.numericKey

  override def equals(that: Any): Boolean =
    that match
      case other: ErrorCode => this.number.numericEqual(other.number)
      case _ => false

  override def hashCode: Int = number.numericKey.hashCode
  override def toString: String = number.token

object ErrorCode:
  given CanEqual[ErrorCode, ErrorCode] = CanEqual.derived

  def fromNumber(number: JsonNumber): Result[JsonDiagnostic, ErrorCode] =
    if number == null || !number.isInteger then
      Result.fail(
        JsonDiagnostic(
          DiagnosticCode.InvalidValue,
          s"Error code must be an integer, found '${
              if number == null then "null" else number.token
            }'"
        )
      )
    else Result.succeed(new ErrorCode(number))

  def fromLong(value: Long): ErrorCode =
    new ErrorCode(JsonNumber.fromLong(value))

  def parse(
      text: String,
      limits: JsonLimits = JsonLimits.Default
  ): Result[JsonDiagnostic, ErrorCode] =
    JsonNumber.parse(text, limits).flatMap(fromNumber)
end ErrorCode

/** Ordered, duplicate-free map of `x-*` specification extensions retaining exact `JsonValue`s. */
final class Extensions private[openrpc] (val entries: Vector[(ExtensionName, JsonValue)]):
  def isEmpty: Boolean = entries.isEmpty
  def nonEmpty: Boolean = entries.nonEmpty
  def get(name: ExtensionName): Option[JsonValue] = entries.find(_._1 == name).map(_._2)

  @scala.annotation.targetName("getByName")
  def get(name: String): Option[JsonValue] = entries.find(_._1.value == name).map(_._2)

  def updated(name: ExtensionName, value: JsonValue): Extensions =
    if entries.exists(_._1 == name) then
      new Extensions(entries.map(kv => if kv._1 == name then (name, value) else kv))
    else new Extensions(entries :+ (name, value))

  override def equals(that: Any): Boolean =
    that match
      case other: Extensions => this.entries == other.entries
      case _ => false

  override def hashCode: Int = entries.hashCode
  override def toString: String = entries.mkString("Extensions(", ", ", ")")
end Extensions

object Extensions:
  given CanEqual[Extensions, Extensions] = CanEqual.derived

  val empty: Extensions = new Extensions(Vector.empty)

  def create(entries: Vector[(ExtensionName, JsonValue)]): Result[JsonDiagnostic, Extensions] =
    val seen = scala.collection.mutable.HashSet.empty[String]
    var i = 0
    while i < entries.length do
      val k = entries(i)._1.value
      if !seen.add(k) then
        return Result.fail(
          JsonDiagnostic(
            DiagnosticCode.DuplicateKey,
            s"Duplicate extension key '$k'",
            path = Vector(k)
          )
        )
      i += 1
    Result.succeed(new Extensions(entries))
  end create

  def of(entries: (ExtensionName, JsonValue)*): Result[JsonDiagnostic, Extensions] =
    create(entries.toVector)

  def fromObject(obj: JsonValue.Obj): Extensions =
    val buf = Vector.newBuilder[(ExtensionName, JsonValue)]
    obj.fields.foreach { case (k, v) =>
      ExtensionName.parse(k) match
        case Result.Success(name) => buf += (name -> v)
        case _ => ()
    }
    new Extensions(buf.result())
end Extensions
