package moonrockz.lander.programs

import kyo.{ExitCode as _, Stream as _, *}
import moonrockz.lander.hosting.{ExitCode, SignalSource}
import moonrockz.lander.logging.*
import moonrockz.lander.testkit.must
import scala.util.control.NoStackTrace

/** The console and the file system of the process that runs a program. */
trait Machine[P]:
  def console: ConsoleIo

  /** A new file system port. One port serves one writer. */
  def files: FileIo[P]
  def locate(directory: LogDirectory): P

  /** The signals that the system sends to the process. */
  def signals: SignalSource

  /** Tell the parent that the program now waits for a signal. */
  def ready: Unit < Async = say("ready")

  /** The destination of a file set, for each level when it has no filter of its own. */
  final def file(
      directory: LogDirectory,
      set: FileSet,
      retention: Retention = Retention.KeepAll,
      properties: JsonProperties = JsonProperties.OrderedArray,
      context: Boolean = false,
      filter: Option[FilterRules] = Some(Machine.everything)
  ): Destination =
    val name = SinkName.file(must(SinkName.parse(set.stem.value)))
    FileOutput.destination(
      FileSettings(name, locate(directory), set, retention, properties, context, filter),
      files
    )

  /** A console with no styles on standard output for each level, so a test reads the log lines. */
  final def plainConsole: Destination =
    ConsoleOutput.destination(
      ConsoleSettings(Stream.Stdout, Color.Never, filter = Some(Machine.everything)),
      console
    )

  /** Write `line` to standard output, outside of each session. */
  final def say(line: String): Unit < Async =
    console.write(Stream.Stdout, line + "\n").map {
      case Result.Success(_) => ()
      case failed => throw new IllegalStateException(s"no standard output: $failed")
    }
end Machine

object Machine:
  private val everything = FilterRules.fromLevel(Level.Trace)

/** The programs of `tests/logging-sinks-scenarios` and `tests/logging-owner-program` of
  * `moonrockz/moon-lander` that have a log session and no host. The tests start them as processes
  * of their own, and read the output of a process and the files that it left.
  */
final class LogPrograms[P](machine: Machine[P]):
  import LogPrograms.*
  import machine.{file, plainConsole, say}

  /** Run `program` to its end, and give the code for the end of its process. */
  def run(program: Program): ExitCode < Async = program match
    case Program.Host(scenario, directory) => HostPrograms(machine).run(scenario, directory)
    case Program.Complete(scenario, directory) =>
      CompletionPrograms(machine).run(scenario, directory)
    case Program.Configure(scenario, directory) =>
      ConfiguredPrograms(machine).run(scenario, directory)
    case Program.Own(mode, directory, message) => own(mode, directory, message).andThen(success)
    case Program.Show(scenario, directory) =>
      val shown = scenario match
        case Scenario.Standalone => standalone(directory)
        case Scenario.Fanout => fanout(directory)
        case Scenario.Quiet => quiet(directory)
        case Scenario.Volume => volume(directory)
        case Scenario.Routing => routing(directory)
        case Scenario.Context => context(directory)
      shown.andThen(success)

  private def sayClosed(report: Delivery): Unit < Async =
    val written = report.destinations.map(_.counts.confirmed).mkString(",")
    say(
      s"closed accepted=${report.accepted} queue_full=${report.full} " +
        s"failed=${report.failures.nonEmpty} written=$written"
    )

  /** Open a session, write, close it and print its report. */
  private def session(
      outputs: Vector[Destination],
      rules: FilterRules = FilterRules(),
      limits: Limits = patient
  )(write: Session => Unit < Async): Unit < Async =
    Scope.run {
      Session.open(outputs, rules, limits).map { open =>
        write(open).andThen(open.close).map(sayClosed)
      }
    }

  private def standalone(directory: LogDirectory): Unit < Async =
    session(
      Vector(
        plainConsole,
        file(directory, set(Names.acme, FileFormat.Text)),
        file(directory, set(Names.acme, FileFormat.JsonLines))
      )
    ) { open =>
      val logger = open.logger
      for
        _ <- logger.info("Loaded {Count} files from {Path}", Arg(3), Arg("src"))
        _ <- logger.warn("Unicode {Text}", Arg("é 😀 ✓"))
        _ <- logger.error(CompilerError, "Compilation failed for {File}", Arg("app.mbt"))
      yield ()
    }

  private def quiet(directory: LogDirectory): Unit < Async =
    val never = must(LogDirectory.resolve(directory.path, "never"))
    session(
      Vector(
        plainConsole,
        file(
          never,
          set(Names.acme, FileFormat.Text),
          filter = Some(FilterRules.fromLevel(Level.Error))
        )
      )
    )(_.logger.info("only on the console"))

  private def volume(directory: LogDirectory): Unit < Async =
    session(Vector(plainConsole, file(directory, set(Names.volume, FileFormat.Text)))) { open =>
      // A batch is smaller than the queue, so the session drops no event.
      Kyo.foreachDiscard(volumeLines.grouped(VolumeBatch).toVector) { batch =>
        Kyo
          .foreachDiscard(batch)(line => open.logger.info("{Line}", Arg(line)))
          .andThen(open.drain.unit)
      }
    }

  /** The clock steps from one day to the next. The burst comes while the console waits, so the
    * count of its events that find room in the queue does not depend on the speed of the writer.
    */
  private def fanout(directory: LogDirectory): Unit < Async =
    Clock.withTimeControl { time =>
      for
        _ <- time.set(DayOne)
        console <- SlowConsole.init(machine.console)
        _ <- session(
          Vector(
            ConsoleOutput.destination(ConsoleSettings(Stream.Stdout, Color.Always), console),
            file(
              directory,
              FileSet(
                Names.acme,
                FileFormat.Text,
                RollingPolicy.Size(must(FileByteLimit.bytes(400L)))
              ),
              Retention.KeepNewest(must(RetainedFileCount.count(3))),
              filter = Some(FilterRules.fromLevel(Level.Debug))
            ),
            file(directory, set(Names.acme, FileFormat.JsonLines), filter = None)
          ),
          limits = burstLimits
        ) { open =>
          val logger = open.logger
          for
            _ <- logger.debug("Only in the text file")
            _ <- logger.info("Loaded {Count} files from {Path}", Arg(3), Arg("src"))
            _ <- open.drain
            _ <- time.set(DayTwo)
            _ <- logger.info(
              "Next day {Day} with {Flag} and {Nothing}",
              Arg(28),
              Arg(true),
              Arg(LogValue.empty)
            )
            _ <- open.drain
            _ <- console.holdDuring {
              Kyo.foreachDiscard(0 until BurstEvents)(index =>
                logger.info("burst {Index}", Arg(index))
              )
            }
          yield ()
          end for
        }
      yield ()
    }

  private def routing(directory: LogDirectory): Unit < Async =
    val build = must(CategoryPrefix.parse("morphir.build"))
    val noisy = must(CategoryPrefix.parse("noisy"))
    val muted = FilterRules.fromLevel(Level.Warning).withRule(noisy, LevelFilter.Off)
    Clock.withTimeControl { time =>
      time.set(DayOne).andThen {
        session(
          Vector(
            ConsoleOutput.destination(ConsoleSettings(color = Color.Never), machine.console),
            file(
              directory,
              set(Names.diag, FileFormat.Text),
              filter = Some(
                FilterRules
                  .fromLevel(Level.Information)
                  .withRule(build, LevelFilter.AtLeast(Level.Debug))
                  .withRule(noisy, LevelFilter.Off)
              )
            )
          ),
          muted
        ) { open =>
          val worker = open.logger.category("morphir.build.ir")
          for
            _ <- worker.debug("before switch")
            _ <- open.logger.category("noisy.worker").critical("muted critical")
            _ <- open.drain
            _ <- open.filters.set(muted.withRule(build, LevelFilter.AtLeast(Level.Debug)))
            _ <- worker.debug("after switch")
          yield ()
        }
      }
    }
  end routing

  private def context(directory: LogDirectory): Unit < Async =
    Clock.withTimeControl { time =>
      time.set(DayOne).andThen {
        session(
          Vector(
            ConsoleOutput.destination(
              ConsoleSettings(color = Color.Never, context = true),
              machine.console
            ),
            file(directory, set(Names.plain, FileFormat.Text)),
            file(directory, set(Names.textctx, FileFormat.Text), context = true),
            file(
              directory,
              set(Names.jsonctx, FileFormat.JsonLines),
              properties = JsonProperties.NamedObject
            )
          )
        )(
          _.logger
            .withProperty("Target", "native")
            .withProperty("RequestId", "req-99")
            .info("Built {Target}", Arg("wasm"))
        )
      }
    }

  /** The only writer of `acme`, or one that finds another writer. It prints `written`, or
    * `failed: ` with the error text of the destination.
    */
  private def own(mode: OwnerMode, directory: LogDirectory, message: String): Unit < Async =
    owner(directory, message) { (open, answer) =>
      mode match
        case OwnerMode.Once => say(answer)
        case OwnerMode.Hold => say(answer).andThen(more(open))
        case OwnerMode.Contest =>
          owner(directory, "from a rival")((_, rival) => say(s"$answer, rival $rival"))
            .andThen(more(open))
    }

  /** Open a session for `acme`, write `message`, and give `use` the session and the answer. */
  private def owner(directory: LogDirectory, message: String)(
      use: (Session, String) => Unit < Async
  ): Unit < Async =
    Scope.run {
      for
        open <- Session.open(
          Vector(file(directory, set(Names.acme, FileFormat.Text))),
          limits = patient
        )
        _ <- open.logger.info(message)
        first <- open.drain
        answer =
          first.failures.headOption.fold("written")(failure => s"failed: ${failure.fault.detail}")
        _ <- use(open, answer)
      yield ()
    }

  private def more(open: Session): Unit < Async =
    open.logger
      .info("more")
      .andThen(open.drain)
      .andThen(Async.sleep(1.millis))
      .andThen(more(open))
end LogPrograms

object LogPrograms:
  /** The events of the burst of `Scenario.Fanout`. */
  val BurstEvents: Int = 500

  /** The queue limit of `Scenario.Fanout`, in events. */
  val BurstLimit: Int = 64

  /** The messages of `Scenario.Volume` in their order: 4000 lines of 72 characters. */
  val volumeLines: Vector[String] =
    Vector.tabulate(4000)(index => f"line=$index%06d ${"x" * 60}")
  private val VolumeBatch = 500

  private val DayOne = Instant.parse("2026-10-27T23:59:58Z").getOrThrow
  private val DayTwo = Instant.parse("2026-10-28T00:00:01Z").getOrThrow
  private val success = must(ExitCode.from(0))
  private def unhurried(events: Int): Limits =
    val standard = Limits.standard
    must(Limits.create(events, standard.bytes, standard.record, 30.seconds))

  /** The standard limits with more time for the drain. A busy computer can need more than the
    * standard 5 seconds for a few records, and no program here is about that limit.
    */
  private[programs] val patient: Limits = unhurried(Limits.standard.events)
  private val burstLimits = unhurried(BurstLimit)

  /** The names of the file sets. */
  private object Names:
    private def stem(text: String): Stem = must(Stem.parse(text))
    val acme: Stem = stem("acme")
    val volume: Stem = stem("volume")
    val diag: Stem = stem("diag")
    val plain: Stem = stem("plain")
    val textctx: Stem = stem("textctx")
    val jsonctx: Stem = stem("jsonctx")

  private def set(stem: Stem, format: FileFormat): FileSet =
    FileSet(stem, format, RollingPolicy.default)

  private object CompilerError extends Exception with NoStackTrace:
    override def toString: String =
      "CompilerError: Unknown identifier calculate_total\n  at app.mbt:42"
end LogPrograms

/** A console that a program can hold: a write that starts in that time waits for the release. */
final private class SlowConsole(io: ConsoleIo, held: AtomicRef[Option[SlowConsole.Gate]])
    extends ConsoleIo:
  def terminal(stream: Stream): TerminalCapability = io.terminal(stream)
  def hint: ColorHint = io.hint
  def write(stream: Stream, text: String): Result[String, Unit] < Async =
    held.get.map {
      case None => io.write(stream, text)
      case Some(gate) => gate.get.andThen(io.write(stream, text))
    }

  /** Run `body`, and let the held writes go on at its end, also when it fails. */
  def holdDuring(body: Unit < Async): Unit < Async =
    Promise.init[Unit, Any].map { gate =>
      val release = held.set(None).andThen(gate.completeUnitDiscard)
      Sync.ensure(release)(held.set(Some(gate)).andThen(body))
    }
end SlowConsole

private object SlowConsole:
  type Gate = Promise[Unit, Any]
  def init(io: ConsoleIo): SlowConsole < Sync =
    AtomicRef.init(Option.empty[Gate]).map(new SlowConsole(io, _))
