package moonrockz.lander.signalr.compat

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.client.{ClientTransport, KyoNetTransport}

/** Writes the lines that the runner reads. Each line is flushed, because the runner waits for it.
  */
private[compat] object Lines:
  def write(line: ReportLine): Unit < Sync =
    Sync.defer {
      java.lang.System.out.println(ReportLine.render(line))
      java.lang.System.out.flush()
    }

  def exit(code: Int): Unit < Sync = Sync.defer(java.lang.System.exit(code))

/** The client of this port as a program of the JVM and of Scala Native. Its arguments are `<hub URL> <short hub URL> <peer> <run
  * key> <scenario>…`, as for each client of the suite, and it writes one result line for each
  * scenario.
  */
object ClientProgram extends KyoApp:
  /** The socket of `KyoNetTransport` waits for the Close frame of the server before it ends. The silent
    * server sends none, so a silent run waits only this long.
    */
  private val SilentCloseWait: TimeLimit =
    TimeLimit.ofMillis(500).getOrElse(sys.error("The close wait is no time limit."))

  private def ended(lines: Vector[ReportLine]): Unit < Sync =
    val failed = lines.exists {
      case _: ReportLine.Failed => true
      case _ => false
    }
    Lines.exit(if failed then 1 else 0)

  run {
    ClientArguments.parse(args.toVector) match
      case Left(problem) =>
        Sync.defer(java.lang.System.err.println(problem)).andThen(Lines.exit(2))
      case Right(ClientTask.Scenarios(target, scenarios)) =>
        given ClientTransport = new KyoNetTransport()
        Driver.runAll(scenarios, target)(Lines.write).map(ended)
      case Right(ClientTask.Silent(mute, quiet, checks)) =>
        given ClientTransport = new KyoNetTransport(closeWait = SilentCloseWait)
        Driver.runSilent(checks, mute, quiet)(Lines.write).map(ended)
  }
end ClientProgram
