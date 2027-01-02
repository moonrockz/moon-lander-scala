package moonrockz.lander.config

import kyo.Result

/** The long name of a command line option, without its `--`. It starts with a lowercase ASCII
  * letter and continues with such letters, digits and single hyphens.
  */
opaque type OptionName = String

object OptionName:
  given CanEqual[OptionName, OptionName] = CanEqual.derived

  /** The text is no such name. */
  final case class Invalid(text: String) derives CanEqual

  def parse(text: String): Result[Invalid, OptionName] =
    def letter(c: Char) = c >= 'a' && c <= 'z'
    def word(part: String) =
      part.nonEmpty && part.forall(c => letter(c) || (c >= '0' && c <= '9'))
    if text.headOption.exists(letter) && text.split("-", -1).forall(word) then Result.succeed(text)
    else Result.fail(Invalid(text))

  extension (option: OptionName)
    def name: String = option

    /** The option as a user writes it, such as `--log-level`. */
    def flag: String = "--" + option

  // Here, because only this file sees that an override option is an option name.
  private[config] def reserve(name: OptionName): Option[OverrideOption] =
    Option.when(!reserved(name))(name)

  // `isolated` and `project` belong to the pinned hosts. This host does not read them yet.
  private val reserved = Set(
    "config",
    "environment",
    "help",
    "isolated",
    "no-profiles",
    "profiles",
    "project",
    "version"
  )
end OptionName

/** The name of an option that can set a configuration value. It is never an option that a host
  * reads itself.
  */
opaque type OverrideOption <: OptionName = OptionName

object OverrideOption:
  given CanEqual[OverrideOption, OverrideOption] = CanEqual.derived

  /** Why a text is no such name. */
  enum Invalid derives CanEqual:
    case Shape(text: String)

    /** The host reads this option itself, so its value is no configuration value. */
    case Reserved(text: String)

  def parse(text: String): Result[Invalid, OverrideOption] =
    OptionName.parse(text) match
      case Result.Success(name) =>
        OptionName.reserve(name) match
          case Some(option) => Result.succeed(option)
          case None => Result.fail(Invalid.Reserved(text))
      case _ => Result.fail(Invalid.Shape(text))
end OverrideOption

/** The value that the command line gives to a configuration key. It wins over the files and the
  * variables, and it has the kind that its option declares. So the text `8080` stays a text.
  */
final case class Override(option: OverrideOption, key: KeyPath, value: Value)
