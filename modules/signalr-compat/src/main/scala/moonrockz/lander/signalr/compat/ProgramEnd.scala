package moonrockz.lander.signalr.compat

/** How a program of the suite ends, with the exit code of a process. */
enum ProgramEnd(val code: Int) derives CanEqual:
  /** Each check passed. */
  case Passed extends ProgramEnd(0)

  /** A check failed, or the program met a defect. */
  case Failed extends ProgramEnd(1)

  /** The arguments cannot be read. */
  case BadArguments extends ProgramEnd(2)

object ProgramEnd:
  /** How a client ends that wrote these lines. */
  def of(lines: Iterable[ReportLine]): ProgramEnd =
    val failed = lines.exists {
      case _: ReportLine.Failed => true
      case _ => false
    }
    if failed then Failed else Passed
