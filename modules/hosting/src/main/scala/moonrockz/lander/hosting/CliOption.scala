package moonrockz.lander.hosting

import kyo.Result
import moonrockz.lander.config.{KeyPath, OptionName, OverrideOption, Value}

/** The one-letter name of an option, such as the `v` of `-v`: an ASCII letter or digit. */
opaque type ShortName = Char

object ShortName:
  given CanEqual[ShortName, ShortName] = CanEqual.derived

  /** The character is no such name. */
  final case class Invalid(character: Char) derives CanEqual

  def parse(character: Char): Result[Invalid, ShortName] =
    val valid = (character >= 'a' && character <= 'z') || (character >= 'A' && character <= 'Z') ||
      (character >= '0' && character <= '9')
    if valid then Result.succeed(character) else Result.fail(Invalid(character))

  extension (name: ShortName)
    /** The option as a user writes it, such as `-v`. */
    def flag: String = s"-$name"

/** The name of an environment variable, which is not empty and has no `=` and no NUL. */
opaque type VariableName = String

object VariableName:
  given CanEqual[VariableName, VariableName] = CanEqual.derived

  /** The text is no such name. */
  final case class Invalid(text: String) derives CanEqual

  def parse(text: String): Result[Invalid, VariableName] =
    if text.isEmpty || text.exists(c => c == '=' || c == '\u0000') then Result.fail(Invalid(text))
    else Result.succeed(text)

  extension (name: VariableName) def value: String = name

/** How often an option is written, which is never below zero. */
opaque type Occurrences = Int

object Occurrences:
  given CanEqual[Occurrences, Occurrences] = CanEqual.derived
  given Ordering[Occurrences] = Ordering.Int

  /** The number is below zero. */
  final case class Negative(number: Int) derives CanEqual

  val none: Occurrences = 0

  def from(number: Int): Result[Negative, Occurrences] =
    if number >= 0 then Result.succeed(number) else Result.fail(Negative(number))

  extension (count: Occurrences)
    def value: Int = count

    /** One more, up to the largest number. */
    def next: Occurrences = if count == Int.MaxValue then count else count + 1
end Occurrences

/** Turns the text of an option into a value of the program, or says which rule the text breaks. The
  * rule goes to standard error, so it must not repeat the text.
  */
trait Reader[A]:
  def read(text: String): Result[PublicText, A]

object Reader:
  /** Each text, also the empty one. */
  val text: Reader[String] = Result.succeed(_)

  /** A whole number in decimal digits, with an optional sign. */
  val whole: Reader[Long] = text =>
    text.toLongOption match
      case Some(number) => Result.succeed(number)
      case None => Result.fail(PublicText("expected a whole number"))

/** How a value of the program looks in a configuration. */
trait Setting[A]:
  def value(from: A): Value

object Setting:
  given Setting[String] = Value.Text(_)
  given Setting[Long] = Value.Whole(_)
  given Setting[Int] = number => Value.Whole(number.toLong)
  given Setting[Double] = Value.Decimal(_)
  given Setting[Boolean] = Value.Flag(_)
  given Setting[Occurrences] = count => Value.Whole(count.value.toLong)

/** Who reads the value of an option. */
enum Target[A]:
  /** Only the program. The value is not in the configuration. */
  case Program[V](name: OptionName) extends Target[V]

  /** The program, and the configuration at `key`. */
  case Key[V](option: OverrideOption, key: KeyPath, write: V => Result[PublicText, Value])
      extends Target[V]

  def long: OptionName = this match
    case Program(name) => name
    case Key(option, _, _) => option

object Target:
  /** Set `key` to the value of the option. */
  def key[A](option: OverrideOption, key: KeyPath)(using setting: Setting[A]): Target[A] =
    Target.Key(option, key, value => Result.succeed(setting.value(value)))

/** What help says about an option, and its other names.
  *
  * @param variable
  *   the environment variable that gives the value when the arguments do not
  */
final case class Details(
    about: Option[String] = None,
    short: Option[ShortName] = None,
    variable: Option[VariableName] = None
)

/** Whether a flag can be turned off in the arguments. */
enum Negation derives CanEqual:
  case Refused

  /** `--no-cache` turns the flag `--cache` off. */
  case Allowed

/** One option of a command line. Its case says how often and with what it is written, and `A` is
  * the value that the program gets.
  */
enum CliOption[A]:
  /** `--cache`, which is on, or `--no-cache` when `negation` allows it. */
  case Flag(
      target: Target[Boolean],
      details: Details = Details(),
      negation: Negation = Negation.Refused
  ) extends CliOption[Boolean]

  /** `-vvv`, whose value is how often it is written. */
  case Count(target: Target[Occurrences], details: Details = Details())
      extends CliOption[Occurrences]

  /** `--port 8080` or `--port=8080`, at most one time. */
  case Single[V](
      reader: Reader[V],
      target: Target[V],
      details: Details = Details(),
      default: Option[V] = None
  ) extends CliOption[V]

  /** `--item a --item b`, whose value is a list, also with one item. `target` and `reader` are for
    * one item.
    */
  case Repeated[V](
      reader: Reader[V],
      target: Target[V],
      details: Details = Details(),
      default: Vector[V] = Vector.empty
  ) extends CliOption[Vector[V]]

  def long: OptionName = this match
    case Flag(target, _, _) => target.long
    case Count(target, _) => target.long
    case Single(_, target, _, _) => target.long
    case Repeated(_, target, _, _) => target.long

  /** What help says about this option, its short name and its variable. */
  def described: Details = this match
    case Flag(_, details, _) => details
    case Count(_, details) => details
    case Single(_, _, details, _) => details
    case Repeated(_, _, details, _) => details

  /** Each way to write the name of this option. */
  private[hosting] def spellings: Vector[Spelling] =
    val negated = this match
      case Flag(_, _, Negation.Allowed) => Some(Spelling.Negated(long))
      case _ => None
    described.short.map(Spelling.Short(_)).toVector ++ Vector(Spelling.Long(long)) ++ negated
end CliOption

/** The name of an option as a user writes it. */
enum Spelling derives CanEqual:
  case Short(name: ShortName)
  case Long(name: OptionName)
  case Negated(name: OptionName)

  def text: String = this match
    case Short(name) => name.flag
    case Long(name) => name.flag
    case Negated(name) => "--no-" + name.name
