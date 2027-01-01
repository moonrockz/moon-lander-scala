package moonrockz.lander.hosting.logging

import kyo.{ExitCode as _, *}
import moonrockz.lander.config.{KeyPath, Origin}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.diagnostics.Diagnostic
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{Arg, Delivery, Logger, Session}

/** The program that a factory builds from its open session. */
final case class Child[S](state: S, plan: ServicePlan[S], command: RunContext[S] => Work)

/** What a factory can do: log, open resources that live as long as the run, and refuse to start
  * with a fault. Work that waits belongs to a `start` hook, which a stop request can skip.
  */
type Build = Scope & Sync & Abort[Fault]

/** Receives the outcome of a run, its code and the final report of its log session. */
type LoggedComplete = (Outcome, ExitCode, Delivery) => Unit < (Async & Abort[ReportingError])

/** Runs a host with a log session on each target.
  *
  * The session opens before the factory builds the program, and stays open through the command, the
  * stop hooks, the last host event and the reports of the faults. Then the host closes it, which
  * writes the accepted records within the drain limit of the session. So the records are written
  * before the caller ends the process, also after a start that failed, a shutdown that timed out or
  * a signal. A hook can close the session earlier. Later events are then rejected and counted, and
  * the close of the host gives the same report again.
  *
  * Each fault of the run goes through the logger. It also goes directly to standard error when no
  * healthy console of the session shows it there. A delivery that failed goes only to standard
  * error, and changes the code 0 to 1. It changes no other code.
  */
object LoggedHost:
  /** Start a run that the scope owns.
    *
    * @param source
    *   the signals of the process, or the reader of a parent that keeps its own listeners
    * @param observe
    *   receives each host event after the session has it
    * @param finalizeRun
    *   can change the code after the close of the session
    * @param complete
    *   receives the result one time, after the close and after `finalizeRun`
    * @param factory
    *   builds the program from the open session. An exception of it closes the session and passes
    *   out without a result.
    */
  def start[S](
      app: AppName,
      log: HostLog,
      source: SignalSource = SignalSource.Quiet,
      origins: Map[KeyPath, Origin] = Map.empty,
      timeout: TimeLimit = Shutdown.default,
      observe: HostEvent => Unit < Async = _ => (),
      finalizeRun: Finalize = code => code,
      complete: LoggedComplete = (_, _, _) => ()
  )(factory: Session => Child[S] < Build): Execution < (Scope & Sync) =
    Enclosing.launch(source) { (control, wake) =>
      for
        session <- Session.open(log.destinations, log.rules, log.limits, log.observer)
        entrusted <- AtomicRef.init(Vector.empty[Diagnostic])
        reporting = Reporting(
          report = outcome =>
            Kyo
              .foreach(outcome.faults.flatMap(HostReports.fault))(offer(session, _))
              .map { offers =>
                entrusted
                  .set(offers.collect { case Offer.Taken(record) => record }.toVector)
                  .andThen(log.direct(offers.collect { case Offer.Refused(record) =>
                    record
                  }.toVector))
              },
          finalizeRun = code =>
            for
              delivery <- session.close
              taken <- entrusted.get
              unseen = if showed(delivery) then Vector.empty else taken
              _ <- log.direct(unseen ++ HostReports.delivery(delivery))
              end <- finalizeRun(
                if !delivery.successful && code.value == 0 then Enclosing.code(1) else code
              )
            yield end,
          complete = (outcome, code) => session.close.map(complete(outcome, code, _))
        )
        outcome <- Abort.run[Fault](Sync.defer(factory(session))).map {
          case Result.Success(child) =>
            Enclosing.lifecycle(
              control,
              wake,
              app,
              child.state,
              child.plan.services,
              origins,
              timeout,
              source,
              event => record(session.logger, event).andThen(observe(event)),
              child.command
            )
          case Result.Failure(fault) =>
            control.finish(StopReason.StartFailed(fault)).andThen(control.outcome)
          case Result.Panic(error) => throw error
        }
        result <- reporting.finish(outcome)
      yield result
    }

  /** As `start`, and wait for the result. */
  def run[S](
      app: AppName,
      log: HostLog,
      source: SignalSource = SignalSource.Quiet,
      origins: Map[KeyPath, Origin] = Map.empty,
      timeout: TimeLimit = Shutdown.default,
      observe: HostEvent => Unit < Async = _ => (),
      finalizeRun: Finalize = code => code,
      complete: LoggedComplete = (_, _, _) => ()
  )(factory: Session => Child[S] < Build): RunResult < Async =
    Scope.run(
      start(app, log, source, origins, timeout, observe, finalizeRun, complete)(factory)
        .map(_.await)
    )

  /** One report line after the logger had it. */
  private enum Offer:
    /** The console of the session on standard error took it, and can still fail to write it. */
    case Taken(record: Diagnostic)

    /** That console does not exist, failed before, or did not take the record. */
    case Refused(record: Diagnostic)

  /** Log `record`, and see if the console of the session on standard error took it. */
  private def offer(session: Session, record: Diagnostic): Offer < Sync =
    session
      .offer(record)
      .map(took =>
        if took.contains(HostLog.stderr) then Offer.Taken(record) else Offer.Refused(record)
      )

  /** True when a console on standard error wrote each record that it took. */
  private def showed(delivery: Delivery): Boolean =
    delivery.destinations.exists(d =>
      d.target == HostLog.stderr && d.counts.lost == 0 && d.counts.unsettled == 0
    )

  /** Log one event of the host, in the category `host`. */
  private[lander] def record(logger: Logger, event: HostEvent): Unit < Sync =
    val host = logger.category("host").withProperty("App", event.app.value)
    event match
      case HostEvent.Source(_, key, origin) =>
        host.debug("Source {Key} {Origin}", Arg(key.dotted), Arg(origin.label))
      case other => host.info(other.productPrefix)
end LoggedHost
