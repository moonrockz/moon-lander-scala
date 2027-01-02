package moonrockz.lander.logging.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.logging.*
import moonrockz.lander.logging.Stream as Target
import moonrockz.lander.testkit.must

/** What the two standard streams took during one run. */
final case class Captured(stdout: String, stderr: String)

/** A console adapter whose streams lead to a place that the test reads without the adapter. */
trait RealConsole:
  /** The text of each stream after `use`. The streams are files or pipes, and no terminal. */
  def captured(use: ConsoleIo => Unit < (Async & Scope)): Captured < (Async & Scope)

  /** Run `use` while no reader is left for standard error. */
  def unread[A](use: ConsoleIo => A < (Async & Scope)): A < (Async & Scope)

/** The console destination on a real adapter. */
abstract class ConsoleIoContract extends Test[Async] with RealConsole:
  // The streams of a process are one resource.
  override def config: RunConfig = super.config.sequential

  private val quiet = ConsoleSettings(color = Color.Never)

  private def events(io: ConsoleIo, settings: ConsoleSettings)(
      use: Logger => Unit < Async
  ): Delivery < (Async & Scope) =
    Session
      .open(Vector(ConsoleOutput.destination(settings, io)), limits = ConsoleIoContract.roomy)
      .map(session => use(session.logger).andThen(session.close))

  /** `line` without its time, which is the only part that the clock decides. */
  private def body(line: String): String = line.replaceFirst("^\\[[0-9:.]{12}Z ", "[")

  "R606 Application output stays separate: the default console writes to standard error" in
    Scope
      .run(captured { io =>
        io.write(Target.Stdout, "{\"count\":1}\n")
          .andThen(events(io, quiet)(_.category("app").info("Loaded {Count}", Arg(3))))
          .unit
      })
      .map { seen =>
        assert(seen.stdout == "{\"count\":1}\n")
        assert(body(seen.stderr) == "[INF] app: Loaded 3\n", seen.stderr)
      }

  "R606 a program can select standard output" in
    Scope
      .run(captured(io => events(io, quiet.copy(stream = Target.Stdout))(_.info("ready")).unit))
      .map(seen => assert(body(seen.stdout) == "[INF] ready\n" && seen.stderr.isEmpty))

  "R606 redirected output is plain for Auto and has styles for Always" in
    Scope
      .run(captured { io =>
        events(io, ConsoleSettings())(_.info("auto"))
          .andThen(events(io, ConsoleSettings(color = Color.Always))(_.info("forced")))
          .unit
      })
      .map { seen =>
        val lines = seen.stderr.split("\n").toVector
        assert(lines.size == 2 && body(lines(0)) == "[INF] auto")
        assert(lines(1).endsWith(" \u001b[37mforced\u001b[0m"))
      }

  "R606 text is UTF-8, and half of a surrogate pair is U+FFFD" in
    Scope
      .run(captured(io => events(io, quiet)(_.info("é € 🌙 {Half}", Arg("a\ud83cb"))).unit))
      .map(seen => assert(body(seen.stderr) == "[INF] é € 🌙 a\ufffdb\n", seen.stderr))

  "R606 a large volume is complete and in order" in {
    val count = 2000
    Scope
      .run(captured { io =>
        events(io, quiet) { logger =>
          Kyo.foreachDiscard(1 to count)(n => logger.info("event {N}", Arg(n)))
        }.map(report => assert(report.written == count && report.successful))
      })
      .map { seen =>
        val lines = seen.stderr.split("\n").toVector.map(body)
        assert(lines == Vector.tabulate(count)(n => s"[INF] event ${n + 1}"))
      }
  }

  "R606 two sessions of a process write whole events" in {
    val size = 20000
    val count = 40
    Scope
      .run(captured { io =>
        Async
          .foreach(List("a", "b")) { name =>
            Scope.run(events(io, quiet) { logger =>
              Kyo.foreachDiscard(1 to count)(n => logger.info(s"$n " + name * size))
            })
          }
          .unit
      })
      .map { seen =>
        val lines = seen.stderr.split("\n").toVector.map(body)
        assert(lines.size == 2 * count)
        List("a", "b").foreach { name =>
          val own = Vector.tabulate(count)(n => s"[INF] ${n + 1} " + name * size)
          assert(lines.filter(_.endsWith(name)) == own, name)
        }
      }
  }

  "R606 texts that are written at the same time stay whole" in {
    // Longer than a pipe holds, so a write must wait for the reader while the others start.
    val size = 200000
    val names = ('a' to 'h').toVector
    Scope
      .run(captured { io =>
        Async
          .foreach(names)(name => io.write(Target.Stderr, name.toString * size + "\n"))
          .map(results => assert(results.forall(_.isSuccess)))
      })
      .map { seen =>
        val lines = seen.stderr.split("\n").toVector
        assert(lines.size == names.size)
        assert(lines.sortBy(_.head) == names.map(_.toString * size))
      }
  }

  "R606 a console without a reader stops, and another destination goes on" in
    Scope
      .run(unread { io =>
        for
          kept <- AtomicRef.init(Vector.empty[String])
          other = Destination(
            SinkTarget.Custom(must(SinkName.parse("memory"))),
            _.event.message,
            (_, text) => kept.updateAndGet(_ :+ text).unit
          )
          first <- io.write(Target.Stderr, "direct\n")
          session <- Session.open(Vector(ConsoleOutput.destination(quiet, io), other))
          _ <- session.logger.info("one")
          _ <- session.drain
          _ <- session.logger.info("two")
          report <- session.close
          texts <- kept.get
        yield (first, report, texts)
      })
      .map { (first, report, texts) =>
        assert(first.failure.exists(_.nonEmpty), first.toString)
        val detail = first.failure.getOrElse("")
        assert(
          report.failures == Vector(
            SinkFailure(
              SinkTarget.Console(Target.Stderr),
              SinkFault(SinkOperation.Write, None, detail)
            )
          )
        )
        assert(report.messages == Vector(s"logging: write failed for stderr: $detail"))
        assert(report.counts(SinkName.console) == SinkCounts(0, 2, 0))
        assert(texts == Vector("one", "two"))
      }
end ConsoleIoContract

object ConsoleIoContract:
  private val roomy: Limits = must(Limits.create(4096, 64L * 1024 * 1024, 1024 * 1024, 30.seconds))

  /** Let a use of `real` fail, and give the results of a write to standard output and to standard
    * error after that. Each is a failure when the streams of the test are closed.
    */
  def afterFailure(real: RealConsole): List[Result[String, Unit]] < (Async & Scope) =
    for
      kept <- AtomicRef.init(Option.empty[ConsoleIo])
      run <- Abort.run[Throwable](
        real.captured(io => kept.set(Some(io)).andThen(Abort.panic(new Exception("the use fails"))))
      )
      _ = assert(run.isPanic)
      io <- kept.get
      writes <- Kyo.foreach(
        io.toList.flatMap(io => List(Target.Stdout, Target.Stderr).map(io -> _))
      )((io, stream) => io.write(stream, "late"))
    yield writes.toList
end ConsoleIoContract
