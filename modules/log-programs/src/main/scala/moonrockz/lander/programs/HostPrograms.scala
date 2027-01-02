package moonrockz.lander.programs

import kyo.{ExitCode as _, Stream as _, *}
import moonrockz.lander.config.ConfigError
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.hosting.logging.{Child, HostLog, LoggedHost}
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must

/** The programs of `tests/logging-sinks-scenarios` of `moonrockz/moon-lander` that run a host with
  * a log session. A condition inside a hook that does not hold is a fault of that hook, so the
  * process ends with 1.
  */
final private class HostPrograms[P](machine: Machine[P]):
  import HostPrograms.*
  import machine.{file, plainConsole, say}

  def run(scenario: HostScenario, directory: LogDirectory): ExitCode < Async = scenario match
    case HostScenario.Clean => hosted(directory, Variant.Clean)
    case HostScenario.Usage => hosted(directory, Variant.Usage)
    case HostScenario.ConfigFailure => hosted(directory, Variant.ConfigFailure)
    case HostScenario.StartFailure => hosted(directory, Variant.StartFailure)
    case HostScenario.Timeout => hosted(directory, Variant.Timeout)
    case HostScenario.FileFailure => hosted(below(directory), Variant.Clean)
    case HostScenario.Probe => probe(directory)
    case HostScenario.ProbeFailure => probe(below(directory))
    case HostScenario.SessionOrdered => session(directory, Closing.Ordered)
    case HostScenario.SessionLateFailure => session(directory, Closing.LateFailure)
    case HostScenario.SessionStartFailure => session(directory, Closing.StartFailure)
    case HostScenario.SessionSkipped => session(directory, Closing.Skipped)
    case HostScenario.SessionTimedStop => session(directory, Closing.TimedStop)
    case HostScenario.SessionSignal => session(directory, Closing.Signal)
    case HostScenario.Wait => hosted(directory, Variant.Wait)
    case HostScenario.SlowStop => hosted(directory, Variant.SlowStop)
    case HostScenario.Busy => hosted(directory, Variant.Busy)
    case HostScenario.SessionPoll => session(directory, Closing.Poll)

  private def log(console: Destination, directory: LogDirectory, stem: Stem): HostLog =
    HostLog(
      Vector(console, file(directory, FileSet(stem, FileFormat.Text, RollingPolicy.default))),
      machine.console,
      limits = LogPrograms.patient
    )

  /** No fiber runs on the thread of a signal, so this writes without the console of the program. */
  private def announce(): Unit =
    println("signal=taken")
    scala.Console.out.flush()

  /** The signals of `source`. The program says when the host has taken the first one. */
  private def announced(source: SignalSource): SignalSource = source match
    case SignalSource.Installed(owner) =>
      SignalSource.Installed(receive =>
        owner.install(kind => receive(kind).andThen(Sync.defer(announce())))
      )
    case other => other

  /** Two services whose hooks log their names. */
  private def hosted(directory: LogDirectory, variant: Variant): ExitCode < Async =
    val limit = if variant == Variant.Timeout then ShortLimit else Shutdown.default
    val signals = variant match
      case Variant.Wait | Variant.SlowStop => machine.signals
      case Variant.Busy => announced(machine.signals)
      case _ => SignalSource.Quiet
    LoggedHost
      .run(
        app("logging-host"),
        log(plainConsole, directory, Stems.host),
        signals,
        timeout = limit
      ) { open =>
        val logger = open.logger
        def hook(name: String, more: Work = ()): Hook[Unit] =
          _ => logger.info("hook={Name}", Arg(name)).andThen(more)
        val a = service(
          "a",
          Phase.Starting -> hook("a.starting"),
          Phase.Start -> hook(
            "a.start",
            if variant == Variant.StartFailure then Abort.fail(HostedCommandError.Failed()) else ()
          ),
          Phase.Started -> hook("a.started"),
          Phase.Stopping -> hook("a.stopping"),
          Phase.Stop -> hook("a.stop"),
          Phase.Stopped -> hook("a.stopped")
        )
        val slow: Work =
          logger.info("slow").andThen(Async.sleep(LongWait)).andThen(logger.info("b.stop.end"))
        val b = service(
          "b",
          Phase.Stopping -> hook("b.stopping"),
          Phase.Stop -> hook(
            "b.stop",
            variant match
              case Variant.Timeout | Variant.SlowStop => slow
              case _ => ()
          ),
          Phase.Stopped -> hook("b.stopped")
        )
        val command: Work = variant match
          case Variant.Usage => Abort.fail(HostedCommandError.Usage())
          case Variant.Wait | Variant.SlowStop =>
            logger
              .info("ready")
              .andThen(Async.sleep(LongWait))
              .andThen(logger.info("command must be cancelled"))
          case Variant.Busy => say("busy").andThen(Sync.defer(while true do ()))
          case _ => logger.info("command")
        if variant == Variant.ConfigFailure then
          Abort.fail(Fault.Configuration(ConfigError.LoadFailed))
        else Child((), plan(a, b), _ => command)
      }
      .map(_.selected)
  end hosted

  /** A parent keeps the signals, and the command reads them without giving up its thread. */
  private def probe(directory: LogDirectory): ExitCode < Async =
    PendingSignal.init.map { pending =>
      LoggedHost
        .run(
          app("legacy-probe"),
          log(plainConsole, directory, Stems.legacy),
          SignalSource.External(pending)
        ) { open =>
          val logger = open.logger
          val diagnostic = service(
            "diagnostic",
            Phase.Stop -> (ctx =>
              ctx.reason.map(reason => logger.info("reason={Reason}", Arg(text(reason))))
            )
          )
          Child(
            (),
            plan(diagnostic),
            ctx =>
              logger
                .info("legacy.accepted")
                .andThen(pending.raise(SignalKind.Interrupt))
                .andThen(poll(ctx))
          )
        }
        .map(_.selected)
    }

  /** The service `diagnostic` closes the session in its `stop` hook, before the `telemetry` stops.
    */
  private def session(directory: LogDirectory, closing: Closing): ExitCode < Async =
    // A late failure cannot go through the closed session, also not to a console on standard error.
    val console = closing match
      case Closing.LateFailure =>
        ConsoleOutput.destination(ConsoleSettings(Stream.Stderr), machine.console)
      case _ => plainConsole
    val limit = closing match
      case Closing.Skipped | Closing.TimedStop => ShortLimit
      case _ => Shutdown.default
    for
      pending <- PendingSignal.init
      sawStop <- Fiber.Promise.init[Unit, Any]
      result <- LoggedHost.run(
        app("session-host"),
        log(console, directory, Stems.session),
        if closing == Closing.Poll then machine.signals else SignalSource.External(pending),
        timeout = limit
      ) { open =>
        val logger = open.logger
        val telemetry = service(
          "telemetry",
          Phase.Start -> (_ => say("telemetry=start").andThen(logger.info("telemetry.start"))),
          Phase.Stop -> (ctx =>
            stopTelemetry(open, closing).andThen(sayReason(ctx)).andThen {
              say("telemetry=stop").andThen {
                if closing == Closing.LateFailure then Abort.fail(HostedCommandError.Failed())
                else ()
              }
            }
          )
        )
        val diagnostic = service(
          "diagnostic",
          Phase.Start -> (_ =>
            logger.info("diagnostic.start").andThen(say("diagnostic=start")).andThen {
              if closing == Closing.StartFailure then Abort.fail(HostedCommandError.Failed())
              else ()
            }
          ),
          Phase.Stop -> (ctx =>
            for
              _ <- say("diagnostic=stop")
              _ <- sayReason(ctx)
              _ <-
                if closing == Closing.Poll then sawStop.get.andThen(say("polled=true"))
                else Kyo.unit
              _ <- logger.info("diagnostic.last")
              _ <- if closing == Closing.TimedStop then Async.sleep(LongWait) else Kyo.unit
              first <- open.close
              second <- open.close
              _ = hold(first == second && first.phase == SessionPhase.Closed, first)
              _ = hold(first.failures.isEmpty, first)
              // The session rejects an event that comes to it after its close, and counts it.
              _ <- logger.receive(LogEvent.bind(Level.Information, None, "late-after-close", Nil))
              _ <- say("diagnostic=closed")
            yield ()
          ),
          Phase.Stopped -> (_ => logger.info("late-stopped"))
        )
        val blocker = service(
          "blocker",
          Phase.Stop -> (_ =>
            logger
              .info("blocker.stop")
              .andThen(say("blocker=stop"))
              .andThen(Async.sleep(LongWait))
          )
        )
        val services =
          Vector(telemetry, diagnostic) ++ Option.when(closing == Closing.Skipped)(blocker)
        Child(
          (),
          plan(services*),
          ctx =>
            logger.info("command").andThen {
              closing match
                case Closing.Signal => pending.raise(SignalKind.Terminate).andThen(poll(ctx))
                case Closing.Poll =>
                  // The stop also interrupts this fiber, maybe between the loop and its record.
                  Async.uninterruptible(
                    machine.ready.andThen(poll(ctx)).andThen(sawStop.completeUnitDiscard)
                  )
                case _ => ()
            }
        )
      }
    yield result.selected
    end for
  end session

  /** The telemetry finds each accepted record written, when the hook before it closed the session.
    */
  private def stopTelemetry(open: Session, closing: Closing): Unit < Async = closing match
    case Closing.Ordered | Closing.LateFailure | Closing.Signal | Closing.Poll =>
      open.status.map { report =>
        hold(report.phase == SessionPhase.Closed && report.failures.isEmpty, report)
        hold(report.destinations.forall(_.counts.confirmed == report.accepted), report)
        hold(report.rejected == 1, report)
        say("telemetry=flushed-after-drain")
      }
    case Closing.StartFailure | Closing.Skipped | Closing.TimedStop => ()

  private def sayReason(ctx: RunContext[Unit]): Unit < Async =
    ctx.reason.map(reason => say(s"reason=${text(reason)}"))
end HostPrograms

private object HostPrograms:
  /** What is not clean in a run of the two services. */
  enum Variant derives CanEqual:
    case Clean, Usage, ConfigFailure, StartFailure, Timeout, Wait, SlowStop, Busy

  /** When the session of a run closes, and what goes wrong around it. */
  enum Closing derives CanEqual:
    case Ordered, LateFailure, StartFailure, Skipped, TimedStop, Signal, Poll

  object Stems:
    val host: Stem = must(Stem.parse("host"))
    val legacy: Stem = must(Stem.parse("legacy"))
    val session: Stem = must(Stem.parse("session"))
    val completion: Stem = must(Stem.parse("completion"))

  /** Longer than each test waits. */
  val LongWait: Duration = 60.seconds

  /** A log directory below the regular file `blocker`, which the test makes. */
  def below(directory: LogDirectory): LogDirectory =
    must(LogDirectory.resolve(directory.path, "blocker/logs"))

  def app(name: String): AppName = must(AppName.parse(name))
  def millis(count: Long): TimeLimit = must(TimeLimit.ofMillis(count))

  /** A shutdown limit that runs out in the hook that waits. The pinned programs have 100 and 200
    * ms, which a busy computer can need before it comes to that hook.
    */
  val ShortLimit: TimeLimit = millis(2000)
  def service(name: String, hooks: (Phase, Hook[Unit])*): Service[Unit] =
    Service(must(ServiceName.parse(name)), hooks.toMap)
  def plan(services: Service[Unit]*): ServicePlan[Unit] =
    services.foldLeft(ServicePlan.empty[Unit])((all, one) => must(all.add(one)))

  /** Read the stop request without a step that lets another fiber run. */
  def poll(ctx: RunContext[Unit]): Unit < Sync =
    Sync.defer(while !ctx.stopRequestedNow() do ())

  def text(reason: Option[StopReason]): String = reason.fold("none")(_.toString)

  def hold(condition: Boolean, report: Delivery): Unit =
    if !condition then throw new IllegalStateException(s"unexpected report: $report")

  /** A reader that gives each signal one time. */
  final class PendingSignal private (signal: AtomicRef[Option[SignalKind]]) extends SignalProbe:
    def read: Option[SignalKind] < Sync = signal.getAndSet(None)
    def raise(kind: SignalKind): Unit < Sync = signal.set(Some(kind))
  object PendingSignal:
    def init: PendingSignal < Sync = of(None)
    def of(first: Option[SignalKind]): PendingSignal < Sync =
      AtomicRef.init(first).map(new PendingSignal(_))
end HostPrograms
