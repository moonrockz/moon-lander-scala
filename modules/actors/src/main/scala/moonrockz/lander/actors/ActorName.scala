package moonrockz.lander.actors

import kyo.Result
import moonrockz.lander.core.Quoted
import scala.annotation.tailrec

/** Typed error for an integer outside the valid Unicode code-point range (`0`..`0x10FFFF`). */
final class InvalidCodePoint private (val input: Int) derives CanEqual:
  override def equals(other: Any): Boolean = other match
    case that: InvalidCodePoint => this.input == that.input
    case _ => false

  override def hashCode(): Int = input

  override def toString: String = s"InvalidCodePoint($input)"

object InvalidCodePoint:
  def unapply(error: InvalidCodePoint): Some[Int] = Some(error.input)

  private[actors] def reject(input: Int): Option[InvalidCodePoint] =
    if Character.isValidCodePoint(input) then None
    else Some(new InvalidCodePoint(input))

/** Zero-allocation checked Unicode code point (`0`..`0x10FFFF`). */
opaque type CodePoint = Int

object CodePoint:
  given CanEqual[CodePoint, CodePoint] = CanEqual.derived

  def of(input: Int): Result[InvalidCodePoint, CodePoint] =
    InvalidCodePoint.reject(input) match
      case Some(error) => Result.fail(error)
      case None => Result.succeed(input)

  def fromChar(c: Char): CodePoint = c.toInt

  extension (cp: CodePoint) def value: Int = cp

/** The actor name rule violated by an input string. */
enum NameRule derives CanEqual:
  case Empty
  case TooLong
  case FirstNotLetter(codePoint: CodePoint)
  case InvalidCharacter(codePoint: CodePoint)

/** Typed diagnostic returned only by `ActorName.parse` when an input breaks a name rule. */
final class InvalidActorName private (val input: String, val rule: NameRule) derives CanEqual:
  def reason: String = rule match
    case NameRule.Empty => "name must not be empty"
    case NameRule.TooLong => s"name must be at most ${ActorName.MaxLength} characters"
    case NameRule.FirstNotLetter(cp) =>
      s"first character ${Quoted.character(cp.value)} must be an ASCII letter"
    case NameRule.InvalidCharacter(cp) =>
      s"character ${Quoted.character(cp.value)} is not allowed in an actor name"

  def message: String = s"Invalid actor name ${Quoted.text(input)}: $reason"

  override def equals(other: Any): Boolean = other match
    case that: InvalidActorName => this.input == that.input && this.rule == that.rule
    case _ => false

  override def hashCode(): Int = 31 * input.hashCode + rule.hashCode

  override def toString: String = s"InvalidActorName($input, $rule)"
end InvalidActorName

object InvalidActorName:
  def unapply(error: InvalidActorName): Some[(String, NameRule)] = Some((error.input, error.rule))

  private def isAsciiLetter(cp: Int): Boolean =
    (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z')

  private def isNameChar(cp: Int): Boolean =
    isAsciiLetter(cp) || (cp >= '0' && cp <= '9') || cp == '_' || cp == '-' || cp == '.'

  private def codePointAt(text: String, index: Int): CodePoint =
    CodePoint.of(text.codePointAt(index)).getOrElse(CodePoint.fromChar(text.charAt(index)))

  @tailrec
  private def firstInvalid(text: String, index: Int): Option[CodePoint] =
    if index >= text.length then None
    else
      val cp = codePointAt(text, index)
      if isNameChar(cp.value) then firstInvalid(text, index + Character.charCount(cp.value))
      else Some(cp)

  private[actors] def validate(text: String): Option[InvalidActorName] =
    if text.isEmpty then Some(new InvalidActorName(text, NameRule.Empty))
    else if text.codePointCount(0, text.length) > ActorName.MaxLength then
      Some(new InvalidActorName(text, NameRule.TooLong))
    else
      val first = codePointAt(text, 0)
      if !isAsciiLetter(first.value) then
        Some(new InvalidActorName(text, NameRule.FirstNotLetter(first)))
      else
        firstInvalid(text, Character.charCount(first.value)).map(bad =>
          new InvalidActorName(text, NameRule.InvalidCharacter(bad))
        )
end InvalidActorName

/** Checked, case-sensitive actor name (1..128 ASCII chars: letter first, then letters, digits, `_`,
  * `-`, or `.`). Zero-allocation opaque wrapper over `String`.
  */
opaque type ActorName = String

object ActorName:
  val MaxLength: Int = 128

  given CanEqual[ActorName, ActorName] = CanEqual.derived
  given Ordering[ActorName] = Ordering.String

  def parse(text: String): Result[InvalidActorName, ActorName] =
    InvalidActorName.validate(text) match
      case Some(error) => Result.fail(error)
      case None => Result.succeed(text)

  extension (name: ActorName) def value: String = name
