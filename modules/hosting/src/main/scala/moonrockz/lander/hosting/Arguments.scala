package moonrockz.lander.hosting

import kyo.Result
import moonrockz.lander.config.*

private object Arguments:
  def parse(args: Vector[String], discovery: Boolean): Either[Exit, DiscoveryOptions] =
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
        if value.startsWith("-") || (value.isEmpty && flag != "--environment") then Left(Exit.Usage)
        else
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
        end if
    loop(args.toList, DiscoveryOptions(), false)
  end parse
end Arguments
