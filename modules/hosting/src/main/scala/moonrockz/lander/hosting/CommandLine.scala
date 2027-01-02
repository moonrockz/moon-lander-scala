package moonrockz.lander.hosting

import kyo.Result
import moonrockz.lander.config.{OptionName, ProfileName}

/** The word that selects a command below another one: lowercase words with single hyphens, as in an
  * option name.
  */
opaque type CommandName = OptionName

object CommandName:
  given CanEqual[CommandName, CommandName] = CanEqual.derived
  def parse(text: String): Result[OptionName.Invalid, CommandName] = OptionName.parse(text)
  extension (command: CommandName) def value: String = OptionName.name(command)

/** What a command takes from its arguments.
  *
  * @param version
  *   the answer to `--version` and `-V`, which are unknown options without it
  * @param options
  *   the options that come before the word of a subcommand
  * @param shared
  *   the options that can also come after the word of a subcommand
  */
final case class CommandSpec(
    about: Option[String] = None,
    version: Option[String] = None,
    options: Vector[CliOption[?]] = Vector.empty,
    shared: Vector[CliOption[?]] = Vector.empty,
    subcommands: Subcommands = Subcommands.Optional(Vector.empty)
)

/** A command below another one. */
final case class Subcommand(name: CommandName, spec: CommandSpec)

/** The commands below a command. */
enum Subcommands:
  case Optional(commands: Vector[Subcommand])

  /** The arguments must select one of them. */
  case Required(first: Subcommand, rest: Vector[Subcommand])

  def all: Vector[Subcommand] = this match
    case Optional(commands) => commands
    case Required(first, rest) => first +: rest

/** An option that the host reads itself. */
enum StandardFlag derives CanEqual:
  /** `--config PATH` */
  case Config

  /** `--environment NAME` */
  case Environment

  /** `--profiles LIST` and `--no-profiles` */
  case Profiles

  private[hosting] def options: Vector[CliOption[?]] = this match
    case Config => Vector(Standard.config)
    case Environment => Vector(Standard.environment)
    case Profiles => Vector(Standard.profiles, Standard.noProfiles)

/** The options that a host reads itself. A program takes one out to use its name. */
final case class StandardFlags private (flags: Set[StandardFlag]) derives CanEqual:
  def contains(flag: StandardFlag): Boolean = flags.contains(flag)

  /** This set without `flag`. */
  def without(flag: StandardFlag): StandardFlags = new StandardFlags(flags - flag)

  /** The options of this set, always in the same order. */
  def options: Vector[CliOption[?]] =
    StandardFlag.values.toVector.filter(flags.contains).flatMap(_.options)

object StandardFlags:
  val all: StandardFlags = new StandardFlags(StandardFlag.values.toSet)
  val none: StandardFlags = new StandardFlags(Set.empty)

private object Standard:
  private def name[A](text: String): Target[A] =
    Target.Program(OptionName.parse(text).getOrElse(sys.error("invalid internal option")))
  private def about(text: String) = Details(about = Some(text))

  val config: CliOption[String] = CliOption.Single(
    text =>
      if text.isBlank then Result.fail(PublicText("expected a path")) else Result.succeed(text),
    name("config"),
    about("The primary configuration file.")
  )
  // The host checks the name, because its error is one of the configuration.
  val environment: CliOption[String] = CliOption.Single(
    Reader.text,
    name("environment"),
    about("The environment name, for example Staging.")
  )
  val profiles: CliOption[Vector[Vector[ProfileName]]] =
    CliOption.Repeated(
      ProfileName
        .list(_)
        .mapFailure(_ => PublicText("expected profile names with commas between them")),
      name("profiles"),
      about("Select ordered configuration profiles, separated by commas.")
    )
  val noProfiles: CliOption[Boolean] =
    CliOption.Flag(name("no-profiles"), about("Disable configuration profiles."))
end Standard

/** The checked description of all arguments of a program: no two options that a command can read
  * have one name, and no two commands at one place have one name.
  */
final class CommandLine private (
    private[hosting] val root: CommandSpec,
    val standard: StandardFlags
)

object CommandLine:
  /** Why a description does not work. `path` has the words of the command. */
  enum Invalid derives CanEqual:
    /** Two options of one command have this name, or the host answers it itself. */
    case RepeatedOption(path: Vector[CommandName], name: Spelling)
    case RepeatedCommand(path: Vector[CommandName], name: CommandName)

  /** Describe a program by its root command.
    *
    * @param standard
    *   the options that the host reads itself. They can come after each subcommand
    */
  def of(
      root: CommandSpec,
      standard: StandardFlags = StandardFlags.all
  ): Result[Invalid, CommandLine] =
    val complete = root.copy(shared = standard.options ++ root.shared)
    problem(Vector.empty, complete, Vector.empty, Vector.empty) match
      case Some(invalid) => Result.fail(invalid)
      case None => Result.succeed(new CommandLine(complete, standard))

  /** A program with the standard options only. */
  def of(standard: StandardFlags): CommandLine =
    new CommandLine(CommandSpec(shared = standard.options), standard)

  /** A program with each standard option and no other. */
  val standard: CommandLine = of(StandardFlags.all)

  private def spelled(text: String) =
    Spelling.Long(OptionName.parse(text).getOrElse(sys.error("invalid internal option")))
  private def spelled(character: Char) =
    Spelling.Short(ShortName.parse(character).getOrElse(sys.error("invalid internal option")))
  private val answered =
    Set[Spelling](spelled("help"), spelled("version"), spelled('h'), spelled('V'))

  /** The first problem of a command and the ones below it.
    *
    * @param inherited
    *   the shared options of the commands above
    * @param above
    *   all options of the commands above
    */
  private def problem(
      path: Vector[CommandName],
      spec: CommandSpec,
      inherited: Vector[CliOption[?]],
      above: Vector[CliOption[?]]
  ): Option[Invalid] =
    val own = spec.shared ++ spec.options
    val names = (inherited ++ own).flatMap(_.spellings.map(_.text))
    def repeated(option: CliOption[?]) =
      option.spellings.find(name =>
        answered.exists(_.text == name.text) || names.count(_ == name.text) > 1
      )
    val option = own.iterator
      .flatMap(option =>
        // A result is found by its option, so one option has one place on each path.
        repeated(option).orElse(Option.when(above.contains(option))(Spelling.Long(option.long)))
      )
      .nextOption()
    val commands = spec.subcommands.all
    val command = commands.find(one => commands.count(_.name == one.name) > 1)
    option
      .map(Invalid.RepeatedOption(path, _))
      .orElse(command.map(one => Invalid.RepeatedCommand(path, one.name)))
      .orElse(
        commands.iterator
          .flatMap(one =>
            problem(path :+ one.name, one.spec, inherited ++ spec.shared, above ++ own)
          )
          .nextOption()
      )
  end problem
end CommandLine

/** What a program gets from the process or the parent that starts it.
  *
  * @param variables
  *   the environment variables that an option can name. They are not a source of configuration
  */
final case class Invocation(args: Vector[String], variables: Map[String, String])
