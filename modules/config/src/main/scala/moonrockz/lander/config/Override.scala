package moonrockz.lander.config

import kyo.Result

/** The name of a command line option that can set a configuration value, without its `--`. It
  * starts with a lowercase ASCII letter and continues with such letters, digits and single hyphens.
  * It is never an option that a host reads itself.
  */
opaque type OverrideOption = String

object OverrideOption:
  given CanEqual[OverrideOption, OverrideOption] = CanEqual.derived

  /** Why a text is no such name. */
  enum Invalid derives CanEqual:
    case Shape(text: String)

    /** The host reads this option itself, so its value is no configuration value. */
    case Reserved(text: String)

  // `isolated`, `project` and `version` belong to the pinned hosts. This host does not read them yet.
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

  def parse(text: String): Result[Invalid, OverrideOption] =
    def letter(c: Char) = c >= 'a' && c <= 'z'
    def word(part: String) =
      part.nonEmpty && part.forall(c => letter(c) || (c >= '0' && c <= '9'))
    if !text.headOption.exists(letter) || !text.split("-", -1).forall(word) then
      Result.fail(Invalid.Shape(text))
    else if reserved(text) then Result.fail(Invalid.Reserved(text))
    else Result.succeed(text)

  extension (option: OverrideOption)
    def name: String = option

    /** The option as a user writes it, such as `--log-level`. */
    def flag: String = "--" + option
end OverrideOption

/** The text that the command line gives to a configuration key. It becomes a value by the rules for
  * the text of an environment variable, and it wins over the files and the variables.
  */
final case class Override(option: OverrideOption, key: KeyPath, text: String)
