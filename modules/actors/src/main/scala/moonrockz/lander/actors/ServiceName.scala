package moonrockz.lander.actors

import kyo.Result
import moonrockz.lander.core.Quoted
import scala.annotation.tailrec

/** The service name rule violated by an input string. */
enum ServiceNameRule derives CanEqual:
  case Empty
  case TooLong
  case FirstNotLetter(codePoint: CodePoint)
  case InvalidCharacter(codePoint: CodePoint)

/** Typed diagnostic returned only by `ServiceName.parse` when an input breaks a service name rule.
  */
final class InvalidServiceName private (val input: String, val rule: ServiceNameRule)
    derives CanEqual:
  def reason: String = rule match
    case ServiceNameRule.Empty => "service name must not be empty"
    case ServiceNameRule.TooLong =>
      s"service name must be at most ${ServiceName.MaxLength} characters"
    case ServiceNameRule.FirstNotLetter(cp) =>
      s"first character ${Quoted.character(cp.value)} must be an ASCII letter"
    case ServiceNameRule.InvalidCharacter(cp) =>
      s"character ${Quoted.character(cp.value)} is not allowed in a service name"

  def message: String = s"Invalid service name ${Quoted.text(input)}: $reason"

  override def equals(other: Any): Boolean = other match
    case that: InvalidServiceName => this.input == that.input && this.rule == that.rule
    case _ => false

  override def hashCode(): Int = 31 * input.hashCode + rule.hashCode

  override def toString: String = s"InvalidServiceName($input, $rule)"
end InvalidServiceName

object InvalidServiceName:
  def unapply(error: InvalidServiceName): Some[(String, ServiceNameRule)] =
    Some((error.input, error.rule))

  private def isAsciiLetter(cp: CodePoint): Boolean =
    val v = cp.value
    (v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z')

  private def isNameChar(cp: CodePoint): Boolean =
    val v = cp.value
    isAsciiLetter(cp) || (v >= '0' && v <= '9') || v == '_' || v == '-' || v == '.'

  @tailrec
  private def firstInvalid(cursor: InvalidActorName.CodePointCursor): Option[CodePoint] =
    val cp = cursor.current
    if !isNameChar(cp) then Some(cp)
    else
      cursor.next match
        case None => None
        case Some(more) => firstInvalid(more)

  private[actors] def validate(text: String): Option[InvalidServiceName] =
    InvalidActorName.CodePointCursor.start(text) match
      case None =>
        Some(new InvalidServiceName(text, ServiceNameRule.Empty))
      case Some(firstCursor) =>
        if text.codePointCount(0, text.length) > ServiceName.MaxLength then
          Some(new InvalidServiceName(text, ServiceNameRule.TooLong))
        else
          val first = firstCursor.current
          if !isAsciiLetter(first) then
            Some(new InvalidServiceName(text, ServiceNameRule.FirstNotLetter(first)))
          else
            firstCursor.next
              .flatMap(firstInvalid)
              .map(bad => new InvalidServiceName(text, ServiceNameRule.InvalidCharacter(bad)))
end InvalidServiceName

/** Checked, case-sensitive service name (1..128 ASCII chars: letter first, then letters, digits,
  * `_`, `-`, or `.`). Zero-allocation opaque wrapper over `String`.
  */
opaque type ServiceName = String

object ServiceName:
  val MaxLength: Int = 128

  given CanEqual[ServiceName, ServiceName] = CanEqual.derived
  given Ordering[ServiceName] = Ordering.String

  def parse(text: String): Result[InvalidServiceName, ServiceName] =
    InvalidServiceName.validate(text) match
      case Some(error) => Result.fail(error)
      case None => Result.succeed(text)

  extension (name: ServiceName) def value: String = name

/** Errors raised when constructing or querying a `ServiceDirectory`. */
sealed trait ServiceError derives CanEqual

object ServiceError:
  final class InvalidName private (val error: InvalidServiceName) extends ServiceError:
    override def equals(other: Any): Boolean = other match
      case that: InvalidName => this.error == that.error
      case _ => false
    override def hashCode(): Int = error.hashCode
    override def toString: String = s"InvalidName($error)"

  object InvalidName:
    def unapply(err: InvalidName): Some[InvalidServiceName] = Some(err.error)

  final class DuplicateService private (val name: ServiceName) extends ServiceError:
    override def equals(other: Any): Boolean = other match
      case that: DuplicateService => this.name == that.name
      case _ => false
    override def hashCode(): Int = name.hashCode
    override def toString: String = s"DuplicateService(${name.value})"

  object DuplicateService:
    def unapply(err: DuplicateService): Some[ServiceName] = Some(err.name)
    private[actors] def create(name: ServiceName): DuplicateService = new DuplicateService(name)

  final class DuplicatePool private (
      val existing: ServiceName,
      val duplicate: ServiceName
  ) extends ServiceError:
    override def equals(other: Any): Boolean = other match
      case that: DuplicatePool =>
        this.existing == that.existing && this.duplicate == that.duplicate
      case _ => false
    override def hashCode(): Int = 31 * existing.hashCode + duplicate.hashCode
    override def toString: String = s"DuplicatePool(${existing.value}, ${duplicate.value})"

  object DuplicatePool:
    def unapply(err: DuplicatePool): Some[(ServiceName, ServiceName)] =
      Some((err.existing, err.duplicate))
    private[actors] def reject(
        existing: ServiceName,
        duplicate: ServiceName
    ): Option[DuplicatePool] =
      if existing == duplicate then None
      else Some(new DuplicatePool(existing, duplicate))

  final class UnknownService private (val name: ServiceName) extends ServiceError:
    override def equals(other: Any): Boolean = other match
      case that: UnknownService => this.name == that.name
      case _ => false
    override def hashCode(): Int = name.hashCode
    override def toString: String = s"UnknownService(${name.value})"

  object UnknownService:
    def unapply(err: UnknownService): Some[ServiceName] = Some(err.name)
    private[actors] def create(name: ServiceName): UnknownService = new UnknownService(name)
end ServiceError

/** Errors raised when dispatching a call through `ServiceDirectory.call`. */
enum ServiceCallError derives CanEqual:
  case UnknownService(name: ServiceName)
  case Pool(error: ManagedPoolError)
