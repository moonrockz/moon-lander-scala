package moonrockz.lander.hosting

import kyo.Result
import moonrockz.lander.config.{KeyPath, OptionName, Override, Value}
import moonrockz.lander.core.AppName
import scala.annotation.tailrec

/** Reads the arguments of one invocation. An option is looked up among the ones that the selected
  * command can read, so an option of a command that is not selected is unknown.
  */
private object CommandParser:
  /** The selected command and the options that it can read. */
  final private case class Level(
      path: Vector[CommandName],
      spec: CommandSpec,
      inherited: Vector[CliOption[?]]
  ):
    val options: Vector[CliOption[?]] = inherited ++ spec.shared ++ spec.options
    def below(command: Subcommand): Level =
      Level(path :+ command.name, command.spec, inherited ++ spec.shared)
    def named(name: Spelling): Option[CliOption[?]] =
      options.find(_.spellings.contains(name))

  /** An option that has a text in the arguments. */
  private type Valued = CliOption.Single[?] | CliOption.Repeated[?]

  /** What the arguments say, before any text is read as a value. */
  final private case class Written(
      flags: Map[CliOption.Flag, Boolean] = Map.empty,
      counts: Map[CliOption.Count, Occurrences] = Map.empty,
      texts: Map[Valued, Vector[String]] = Map.empty
  ):
    def flag(option: CliOption.Flag, on: Boolean): Written = copy(flags.updated(option, on))
    def count(option: CliOption.Count): Written =
      copy(counts = counts.updated(option, counts.getOrElse(option, Occurrences.none).next))
    def text(option: Valued, text: String): Written =
      copy(texts = texts.updated(option, texts.getOrElse(option, Vector.empty) :+ text))

  def parse(app: AppName, line: CommandLine, invocation: Invocation): Either[Exit, Parsed] =
    val root = Level(Vector.empty, line.root, Vector.empty)
    val total = invocation.args.size

    def page(at: Level) = HelpPage(app, at.path, at.spec, at.options)

    /** @param rest
      *   the arguments that are not read yet
      * @param declared
      *   the options from the root to the selected command, each one time
      */
    @tailrec
    def loop(
        rest: List[String],
        at: Level,
        declared: Vector[CliOption[?]],
        written: Written
    ): Either[Exit, Parsed] =
      def wrong(problem: UsageProblem) = Left(Exit.Usage(UsageError(problem, page(at))))
      def unexpected(left: List[String]) =
        wrong(UsageProblem.UnexpectedArgument(ArgumentPosition.after(total - left.size)))
      rest match
        case Nil | "--" :: Nil =>
          at.spec.subcommands match
            case Subcommands.Required(_, _) => wrong(UsageProblem.MissingCommand)
            case Subcommands.Optional(_) =>
              resolve(page(at), declared, written, invocation.variables).left
                .map(problem => Exit.Usage(UsageError(problem, page(at))))
        case "--" :: more => unexpected(more)
        case ("-h" | "--help") :: _ => Left(Exit.Help(page(at)))
        case arg :: more if arg.startsWith("-") && arg != "-" =>
          val read =
            if arg.startsWith("--") then long(arg, more, at, written)
            else short(arg.toList.drop(1), more, at, written)
          read match
            case Read.Next(left, next) => loop(left, at, declared, next)
            case Read.Version(text) => Left(Exit.Version(text))
            case Read.Help => Left(Exit.Help(page(at)))
            case Read.Wrong(problem) => wrong(problem)
            case Read.NoOption => unexpected(rest)
        case arg :: more =>
          at.spec.subcommands.all.find(_.name.value == arg) match
            case Some(command) =>
              val own = command.spec.shared ++ command.spec.options
              loop(more, at.below(command), declared ++ own, written)
            case None => unexpected(rest)
      end match
    end loop

    loop(invocation.args.toList, root, root.options, Written())
  end parse

  /** What one argument that starts with a hyphen does. */
  private enum Read:
    case Next(rest: List[String], written: Written)
    case Help
    case Version(text: String)
    case Wrong(problem: UsageProblem)
    case NoOption

  /** Read an option by its long name. */
  private def long(arg: String, rest: List[String], at: Level, written: Written): Read =
    val text = arg.stripPrefix("--")
    val (word, inline) = text.indexOf('=') match
      case -1 => (text, None)
      case i => (text.take(i), Some(text.drop(i + 1)))
    OptionName.parse(word) match
      case Result.Success(name) =>
        val plain = Spelling.Long(name)
        val negated = Option
          .when(word.startsWith("no-"))(word.drop(3))
          .flatMap(OptionName.parse(_).toMaybe.toOption)
          .map(Spelling.Negated(_))
        val answer = word match
          case "help" => Some(Read.Help)
          case "version" => at.spec.version.map(Read.Version(_))
          case _ => None
        answer match
          case Some(found) =>
            if inline.isEmpty then found else Read.Wrong(UsageProblem.UnexpectedValue(plain))
          case None =>
            (Vector(plain) ++ negated)
              .flatMap(spelling => at.named(spelling).map(spelling -> _))
              .headOption match
              case Some((spelling, option)) =>
                take(spelling, option, inline, rest, written)
              case None => Read.Wrong(UsageProblem.UnknownOption(plain))
      case _ => Read.NoOption
    end match
  end long

  /** Read a group of short names, such as `-vvv`, or a short name and its value, such as `-p80`. */
  @tailrec
  private def short(letters: List[Char], rest: List[String], at: Level, written: Written): Read =
    letters match
      case Nil => Read.Next(rest, written)
      case 'h' :: _ => Read.Help
      case 'V' :: _ if at.spec.version.isDefined => Read.Version(at.spec.version.getOrElse(""))
      case letter :: more =>
        ShortName.parse(letter) match
          case Result.Success(name) =>
            val spelling = Spelling.Short(name)
            at.named(spelling) match
              case None => Read.Wrong(UsageProblem.UnknownOption(spelling))
              case Some(option: (CliOption.Flag | CliOption.Count)) =>
                take(spelling, option, None, rest, written) match
                  case Read.Next(left, next) => short(more, left, at, next)
                  case other => other
              case Some(option) =>
                val inline = Option.when(more.nonEmpty)(more.mkString.stripPrefix("="))
                take(spelling, option, inline, rest, written)
          case _ => Read.NoOption
  end short

  /** Take one use of `option`, with the value in the same argument or the next one. */
  private def take(
      spelling: Spelling,
      option: CliOption[?],
      inline: Option[String],
      rest: List[String],
      written: Written
  ): Read =
    def bare(next: => Written): Read =
      if inline.isEmpty then Read.Next(rest, next)
      else Read.Wrong(UsageProblem.UnexpectedValue(spelling))
    def valued(option: Valued): Read = (inline, rest) match
      case (Some(text), _) => Read.Next(rest, written.text(option, text))
      // `--name=-1` is clear, and `--name -1` can be a value that the user forgot.
      case (None, text :: more) if !text.startsWith("-") || text == "-" =>
        Read.Next(more, written.text(option, text))
      case _ => Read.Wrong(UsageProblem.MissingValue(spelling))
    option match
      case flag: CliOption.Flag =>
        bare(
          written.flag(
            flag,
            spelling match
              case Spelling.Negated(_) => false
              case Spelling.Long(_) | Spelling.Short(_) => true
          )
        )
      case count: CliOption.Count => bare(written.count(count))
      case single: CliOption.Single[?] =>
        if written.texts.contains(single) then Read.Wrong(UsageProblem.GivenTwice(spelling))
        else valued(single)
      case repeated: CliOption.Repeated[?] => valued(repeated)
    end match
  end take

  /** The value of one option, and the configuration value that it gives. */
  final private case class Entry[A](found: Found[A], setting: Option[Override])

  private def resolve(
      page: HelpPage,
      declared: Vector[CliOption[?]],
      written: Written,
      variables: Map[String, String]
  ): Either[UsageProblem, Parsed] =
    val start: Either[UsageProblem, Parsed] = Right(Parsed(page, Vector.empty, Map.empty))
    declared.foldLeft(start)((all, option) =>
      for
        parsed <- all
        entry <- value(option, written, variables)
      yield parsed.add(option, entry.found, entry.setting)
    )

  /** Read the texts of `option` with its reader, each one time. */
  private def value[A](
      option: CliOption[A],
      written: Written,
      variables: Map[String, String]
  ): Either[UsageProblem, Entry[A]] =
    val argument = ValueSource.Argument(Spelling.Long(option.long))
    val variable =
      option.described.variable.flatMap(name => variables.get(name.value).map(name -> _))

    /** The explicit value: the one of the arguments, or else the one of the variable. */
    def explicit[B, C, R](fromArguments: Option[B], fromVariable: String => B)(
        target: Target[C],
        default: Found[R]
    )(read: B => Result[PublicText, R])(
        write: (R, C => Result[PublicText, Value]) => Result[PublicText, Value]
    ): Either[UsageProblem, Entry[R]] =
      def entry(source: ValueSource, raw: B, found: R => Found[R]) =
        for
          result <- refused(source, None)(read(raw))
          setting <- target match
            case Target.Program(_) => Right(None)
            case Target.Key(name, key, convert) =>
              refused(source, Some(key))(write(result, convert))
                .map(value => Some(Override(name, key, value)))
        yield Entry(found(result), setting)
      (fromArguments, variable) match
        case (Some(raw), _) => entry(argument, raw, Found.Argument(_))
        case (None, Some((name, text))) =>
          entry(ValueSource.Variable(name), fromVariable(text), Found.Variable(name, _))
        case (None, None) => Right(Entry(default, None))
    end explicit

    def default[B](value: Option[B]): Found[B] = value.fold(Found.Absent)(Found.Default(_))

    option match
      case flag @ CliOption.Flag(target, _, _) =>
        explicit(
          written.flags.get(flag).map(on => Result.succeed[PublicText, Boolean](on)),
          switch
        )(target, Found.Absent)(identity)((on, write) => write(on))
      case count @ CliOption.Count(target, _) =>
        explicit(
          written.counts.get(count).map(times => Result.succeed[PublicText, Occurrences](times)),
          times
        )(target, Found.Absent)(identity)((times, write) => write(times))
      case single @ CliOption.Single(reader, target, _, value) =>
        explicit(written.texts.get(single).flatMap(_.headOption), identity)(
          target,
          default(value)
        )(reader.read)((one, write) => write(one))
      case repeated @ CliOption.Repeated(reader, target, _, values) =>
        explicit(written.texts.get(repeated), Vector(_))(
          target,
          default(Option.when(values.nonEmpty)(values))
        )(each(_)(reader.read))((items, write) => each(items)(write).map(Value.Elements(_)))
    end match
  end value

  private def refused[A](source: ValueSource, key: Option[KeyPath])(
      result: Result[PublicText, A]
  ): Either[UsageProblem, A] = result match
    case Result.Success(value) => Right(value)
    case Result.Failure(rule) => Left(UsageProblem.Refused(source, key, rule))
    case Result.Panic(error) => throw error

  private def each[A, B](items: Vector[A])(
      change: A => Result[PublicText, B]
  ): Result[PublicText, Vector[B]] =
    items.foldLeft(Result.succeed[PublicText, Vector[B]](Vector.empty))((all, item) =>
      all.flatMap(done => change(item).map(done :+ _))
    )

  /** The words for a flag in a variable. */
  private def switch(text: String): Result[PublicText, Boolean] = text match
    case "1" | "true" | "yes" | "on" => Result.succeed(true)
    case "0" | "false" | "no" | "off" => Result.succeed(false)
    case _ => Result.fail(PublicText("expected one of: 1, 0, true, false, yes, no, on, off"))

  private def times(text: String): Result[PublicText, Occurrences] =
    text.toIntOption.map(Occurrences.from) match
      case Some(Result.Success(count)) => Result.succeed(count)
      case _ => Result.fail(PublicText("expected a non-negative integer"))
end CommandParser
