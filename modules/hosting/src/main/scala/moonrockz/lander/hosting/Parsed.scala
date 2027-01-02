package moonrockz.lander.hosting

import moonrockz.lander.config.{ConfigError, KeyPath, Override}

/** Where the value of an option came from. Only an argument and a variable are explicit: a default
  * never sets a configuration value, so it hides no value of a file.
  */
enum Found[+A]:
  case Argument(content: A)
  case Variable(name: VariableName, content: A)
  case Default(content: A)
  case Absent

  def value: Option[A] = this match
    case Argument(content) => Some(content)
    case Variable(_, content) => Some(content)
    case Default(content) => Some(content)
    case Absent => None

/** What the arguments and the variables say.
  *
  * @param page
  *   the help of the selected command
  * @param overrides
  *   the configuration values, from the root to the selected command. A later one wins
  */
final class Parsed private[hosting] (
    val page: HelpPage,
    val overrides: Vector[Override],
    found: Map[CliOption[?], Found[?]]
):
  /** The words of the selected command, without any for the root. */
  def path: Vector[CommandName] = page.path

  /** The value of `option` and its source. It is absent when the selected command is not at or
    * below the one that has the option.
    */
  def find[A](option: CliOption[A]): Found[A] =
    found.get(option) match
      // The parser makes the value of an entry with the option that is its key.
      case Some(value) => value.asInstanceOf[Found[A]]
      case None => Found.Absent

  /** The value of `option`, also when it is the default. */
  def value[A](option: CliOption[A]): Option[A] = find(option).value

  private[hosting] def add[A](
      option: CliOption[A],
      value: Found[A],
      setting: Option[Override]
  ): Parsed = Parsed(page, overrides ++ setting, found.updated(option, value))

  /** True when the arguments select `command` or one below it. */
  def selects(command: CommandName*): Boolean = command.nonEmpty && path.startsWith(command)
end Parsed

/** The place of an argument. The first one is 1. */
opaque type ArgumentPosition = Int

object ArgumentPosition:
  given CanEqual[ArgumentPosition, ArgumentPosition] = CanEqual.derived
  private[hosting] def after(count: Int): ArgumentPosition = count + 1
  extension (position: ArgumentPosition) def value: Int = position

/** Where a wrong value came from. */
enum ValueSource derives CanEqual:
  case Argument(name: Spelling)
  case Variable(name: VariableName)

  def text: String = this match
    case Argument(name) => name.text
    case Variable(name) => s"the variable ${name.value}"

/** What is wrong with the arguments. No case has a text that the user gave as a value, because such
  * a text can be a secret.
  */
enum UsageProblem:
  case UnknownOption(name: Spelling)

  /** No option and no command: a wrong word, or a value that no option takes. */
  case UnexpectedArgument(position: ArgumentPosition)
  case MissingValue(name: Spelling)
  case UnexpectedValue(name: Spelling)
  case GivenTwice(name: Spelling)
  case Conflict(one: Spelling, other: Spelling)
  case MissingCommand

  /** The reader of the option, or of its key, refuses the value. */
  case Refused(source: ValueSource, key: Option[KeyPath], rule: PublicText)

  /** A name that the host checks with the rules of the configuration. */
  case Configuration(error: ConfigError)

  def message: String = this match
    case UnknownOption(name) => s"unexpected argument '${name.text}' found"
    case UnexpectedArgument(position) =>
      s"argument ${position.value} is neither an option nor a command"
    case MissingValue(name) => s"a value is required for '${name.text}' but none was supplied"
    case UnexpectedValue(name) => s"'${name.text}' takes no value"
    case GivenTwice(name) => s"argument '${name.text}' cannot be used multiple times"
    case Conflict(one, other) => s"${one.text} conflicts with ${other.text}"
    case MissingCommand => "a command is required but none was supplied"
    case Refused(source, Some(key), rule) =>
      s"Cannot map ${source.text} to ${key.dotted}: ${rule.value}"
    case Refused(source, None, rule) => s"Cannot read ${source.text}: ${rule.value}"
    case Configuration(error) => error.message
end UsageProblem

/** A wrong use of a command, with the help of that command. */
final case class UsageError(problem: UsageProblem, page: HelpPage)
