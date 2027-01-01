package moonrockz.lander.hosting

import kyo.Result
import moonrockz.lander.config.*

private object Arguments:
  /** @param overrides
    *   the options of the application and the configuration key that each of them sets
    */
  def parse(
      args: Vector[String],
      discovery: Boolean,
      overrides: Map[OverrideOption, KeyPath] = Map.empty
  ): Either[Exit, DiscoveryOptions] =
    /** The option that `flag` names, when it has no value yet. */
    def unset(flag: String, opts: DiscoveryOptions): Option[(OverrideOption, KeyPath)] =
      overrides.find((option, _) =>
        option.flag == flag && !opts.overrides.exists(_.option == option)
      )
    @scala.annotation.tailrec
    def loop(
        rest: List[String],
        opts: DiscoveryOptions,
        help: Boolean
    ): Either[Exit, DiscoveryOptions] = rest match
      case Nil => if help then Left(Exit.Help) else Right(opts)
      case ("-h" | "--help") :: tail if !help && (discovery || args.size == 1) =>
        loop(tail, opts, true)
      case "--no-profiles" :: tail if discovery && opts.selection == SelectionMode.Unspecified =>
        loop(tail, opts.copy(selection = SelectionMode.Disabled), help)
      case arg :: tail =>
        val (flag, value, more) = arg.indexOf('=') match
          case -1 => (arg, tail.headOption.getOrElse(""), tail.drop(1))
          case i => (arg.take(i), arg.drop(i + 1), tail)
        unset(flag, opts) match
          // `--name=-1` is clear, and `--name -1` can be a value that the user forgot.
          case Some((option, key))
              if arg.contains('=') || (value.nonEmpty && !value.startsWith("-")) =>
            val entry = Override(option, key, value)
            loop(more, opts.copy(overrides = opts.overrides :+ entry), help)
          case Some(_) => Left(Exit.Usage)
          case None if value.startsWith("-") || (value.isEmpty && flag != "--environment") =>
            Left(Exit.Usage)
          case None =>
            flag match
              case "--config" if opts.primary == Selection.ImplicitFile && value.trim.nonEmpty =>
                loop(more, opts.copy(primary = Selection.ExplicitFile(value)), help)
              case "--environment" if discovery && opts.environment.isEmpty =>
                EnvironmentName.parse(value) match
                  case Result.Success(name) => loop(more, opts.copy(environment = Some(name)), help)
                  case Result.Failure(error) => Left(Exit.InvalidOption(error))
                  case Result.Panic(_) => Left(Exit.Usage)
              case "--profiles" if discovery && opts.selection != SelectionMode.Disabled =>
                ProfileName.list(value) match
                  case Result.Success(names) =>
                    val combined = opts.selection match
                      case SelectionMode.Selected(previous) => previous ++ names
                      case _ => names
                    loop(more, opts.copy(selection = SelectionMode.Selected(combined)), help)
                  case _ => Left(Exit.Usage)
              case _ => Left(Exit.Usage)
        end match
    loop(args.toList, DiscoveryOptions(), false)
  end parse
end Arguments
