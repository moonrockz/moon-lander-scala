package moonrockz.lander.programs

import java.nio.file.{Files, Path}
import kyo.{Path as _, *}
import kyo.test.*
import moonrockz.lander.hosting.SignalKind
import moonrockz.lander.logging.FileFormat

/** The tests of `tests/logging-sinks-acceptance` of `moonrockz/moon-lander` whose program runs a
  * host with a log session, with their pinned names. They need no signal of the operating system
  * and no configuration file.
  *
  * A run that a signal stopped with no fault ends with 0, as each host of this library. The pinned
  * programs end with the code of the signal.
  */
abstract class HostProgramsContract extends ProcessContract:
  import HostProgramsContract.*
  import ProcessContract.*

  /** The signals that the program can receive on Linux and macOS. */
  def signals: Vector[SignalKind] = SignalKind.values.toVector

  /** The program for a command that polls and never gives up its thread. */
  def poller: Launcher = program

  private def host(scenario: HostScenario, directory: Path, code: Int)(using
      AssertScope
  ): Ran < Async = meet(program, scenario, directory, code)(_ => ())

  /** As `host`, and do `steps` with the started program before its end. */
  private def meet(launcher: Launcher, scenario: HostScenario, directory: Path, code: Int)(
      steps: Running => Unit < Async
  )(using AssertScope): Ran < Async =
    Scope
      .run {
        launcher
          .start(Program.Host(scenario, portable(directory)))
          .map(running => steps(running).andThen(running.ended))
      }
      .map { ran =>
        assert(ran.code == code, ran.toString)
        ran
      }

  private def blocked(directory: Path): Path =
    Files.writeString(directory.resolve("blocker"), "a file, not a directory\n")

  /** The console and the file `host` have each of `expected`, in this order. */
  private def assertLogged(ran: Ran, directory: Path, expected: Vector[String])(using
      AssertScope
  ): Unit =
    assertSuffixes(ran.out, expected)
    assertSuffixes(read(directory, "host", FileFormat.Text), expected)

  "R620 a hosted run logs every hook and drains before the driver ends the process" in
    inDirectory { directory =>
      host(HostScenario.Clean, directory, 0).map { ran =>
        assertLogged(ran, directory, startHooks ++ Vector("INF] command") ++ stopHooks)
        assert(ran.err.isEmpty, ran.err)
        assertNoOwner(directory)
      }
    }

  "R620 the default report goes through the logger before the final drain" in
    inDirectory { directory =>
      host(HostScenario.Usage, directory, 2).map { ran =>
        val report = "ERR] command.usage Invalid command usage"
        assertLogged(ran, directory, startHooks ++ stopHooks :+ report)
        // The console of this program is on standard output, so the host writes the line too.
        assert(lines(ran.err) == Vector("Invalid command usage"), ran.err)
        assertNoOwner(directory)
      }
    }

  "R620 a configuration failure before any hook still reaches the final drain" in
    inDirectory { directory =>
      host(HostScenario.ConfigFailure, directory, 2).map { ran =>
        assert(!ran.out.contains("hook="), ran.out)
        assert(lines(ran.out).exists(_.contains("ERR] config.load ")), ran.out)
        val text = read(directory, "host", FileFormat.Text)
        assert(text.contains("ERR] config.load "), text)
        assertNoOwner(directory)
      }
    }

  "R620 a start failure still reaches the final drain" in inDirectory { directory =>
    host(HostScenario.StartFailure, directory, 1).map { ran =>
      assertLogged(
        ran,
        directory,
        startHooks.take(2) :+ "ERR] host.hook a Start failed"
      )
      assert(!ran.out.contains("INF] command"), ran.out)
      assertNoOwner(directory)
    }
  }

  "R620 a shutdown timeout skips hooks but not the final drain" in inDirectory { directory =>
    host(HostScenario.Timeout, directory, 1).map { ran =>
      assertLogged(
        ran,
        directory,
        Vector("INF] slow", "ERR] host.timeout Shutdown timed out after 2s")
      )
      assert(!ran.out.contains("b.stop.end") && !ran.out.contains("hook=a.stopped"), ran.out)
      assertNoOwner(directory)
    }
  }

  "R620 a failed file destination keeps the console and gives exit code 1" in
    inDirectory { directory =>
      val _ = blocked(directory)
      host(HostScenario.FileFailure, directory, 1).map { ran =>
        assertSuffixes(ran.out, startHooks ++ Vector("INF] command") ++ stopHooks)
        assert(
          lines(ran.err) == Vector("Log delivery failed", "  file.host: create directory"),
          ran.err
        )
      }
    }

  "R621 the logger-only bridge forwards a consuming probe through its final drain" in
    inDirectory { directory =>
      host(HostScenario.Probe, directory, 0).map { _ =>
        assertSuffixes(
          read(directory, "legacy", FileFormat.Text),
          Vector("legacy.accepted", "reason=Signal(Interrupt)")
        )
        assertNoOwner(directory)
      }
    }

  "R621 post-close failure reports bypass the logger and signal codes survive sink failures" in
    inDirectory { directory =>
      for
        late <- host(HostScenario.SessionLateFailure, directory, 1)
        _ =
          assertSuffixes(
            late.out,
            Vector("diagnostic=closed", "telemetry=flushed-after-drain", "telemetry=stop")
          )
          assert(lines(late.err).count(_ == "telemetry Stop failed") == 1, late.err)
          val text = read(directory, "session", FileFormat.Text)
          assert(text.contains("diagnostic.last"), text)
          assert(!text.contains("telemetry Stop failed"), text)
          assertNoOwner(directory)
          val _ = blocked(directory)
        // The signal stays the reason, and the delivery that failed gives the code.
        probed <- host(HostScenario.ProbeFailure, directory, 1)
      yield
        assert(probed.err.contains("file.legacy: create directory"), probed.err)
        assert(probed.out.contains("reason=Signal(Interrupt)"), probed.out)
      end for
    }

  for scenario <- Vector(HostScenario.SessionOrdered, HostScenario.SessionSignal) do
    s"R622 hosted session close drains before telemetry and remains idempotent: ${scenario.name}" in
      inDirectory { directory =>
        host(scenario, directory, 0).map { ran =>
          assertSuffixes(
            ran.out,
            Vector(
              "telemetry=start",
              "diagnostic=start",
              "diagnostic=stop",
              "diagnostic.last",
              "diagnostic=closed",
              "telemetry=flushed-after-drain",
              "telemetry=stop"
            )
          )
          assert(
            ran.out.contains("reason=Signal(Terminate)") ==
              (scenario == HostScenario.SessionSignal),
            ran.out
          )
          val text = read(directory, "session", FileFormat.Text)
          assertSuffixes(
            text,
            Vector("telemetry.start", "diagnostic.start", "command", "diagnostic.last")
          )
          assert(!text.contains("late-"), text)
          assert(lines(ran.out).count(_ == "diagnostic=closed") == 1, ran.out)
          assertNoOwner(directory)
        }
      }
  end for

  for (scenario, report, reached) <- Vector(
      (HostScenario.SessionStartFailure, "diagnostic Start failed", "diagnostic=start"),
      (HostScenario.SessionSkipped, "Shutdown timed out after 2s", "blocker=stop"),
      (HostScenario.SessionTimedStop, "Shutdown timed out after 2s", "diagnostic=stop")
    )
  do
    s"R622 session-aware finalization drains after startup failure and skipped or timed-out stop hooks: ${scenario.name}" in
      inDirectory { directory =>
        host(scenario, directory, 1).map { ran =>
          val text = read(directory, "session", FileFormat.Text)
          assert(text.contains("diagnostic.start"), text)
          assert(
            text.contains("INF] command") == (scenario != HostScenario.SessionStartFailure),
            text
          )
          assert(lines(ran.out).contains(reached), ran.out)
          assert(
            ran.out.contains("diagnostic=stop") == (scenario == HostScenario.SessionTimedStop),
            ran.out
          )
          assert(!ran.out.contains("diagnostic=closed"), ran.out)
          assert(lines(ran.err) == Vector(report), ran.err)
          assert(text.contains(report), text)
          assertNoOwner(directory)
        }
      }
  end for

  private def completed(scenario: CompletionScenario, code: Int, record: Option[String])(using
      AssertScope
  ) =
    inDirectory { directory =>
      program.run(Program.Complete(scenario, portable(directory))).map { ran =>
        assert(ran.code == code, ran.toString)
        assert(lines(ran.out) == record.toVector, ran.toString)
        val text = read(directory, "completion", FileFormat.Text)
        assert(text.contains("factory.accepted"), text)
        assert(text.contains("command.cleanup") == (scenario == CompletionScenario.Running), text)
        assertNoOwner(directory)
      }
    }

  private def record(reason: String, code: Int, hooks: Int, commands: Int) = Some(
    s"""{"reason":"$reason","exit_code":$code,"hooks":$hooks,"commands":$commands,"closed":true}"""
  )

  for scenario <- Vector(CompletionScenario.EarlyInterrupt, CompletionScenario.EarlyTerminate)
  do
    s"R623 completion reports a pending signal before any hook or command: ${scenario.name}" in
      completed(scenario, 0, record("signal", 0, 0, 0))

  for (scenario, code, printed) <- Vector(
      (CompletionScenario.Startup, 0, record("signal", 0, 1, 0)),
      (CompletionScenario.Running, 0, record("signal", 0, 2, 1)),
      (CompletionScenario.Clean, 0, record("completed", 0, 2, 1)),
      (CompletionScenario.CommandFailure, 1, record("failed", 1, 2, 1)),
      (CompletionScenario.ConfigurationFailure, 2, record("start-failed", 2, 0, 0)),
      (CompletionScenario.ShutdownTimeout, 1, record("completed", 1, 2, 1)),
      (CompletionScenario.AlreadyClosed, 0, record("completed", 0, 2, 1)),
      (CompletionScenario.ReporterFailure, 1, record("completed", 0, 2, 1)),
      (CompletionScenario.ReporterFailureInterrupt, 1, record("signal", 0, 0, 0)),
      (CompletionScenario.ReporterFailureTerminate, 1, record("signal", 0, 0, 0))
    )
  do
    s"R623 completion retains real lifecycle outcomes and closes before reporting: ${scenario.name}" in
      completed(scenario, code, printed)
  end for

  for scenario <- Vector(
      CompletionScenario.UnreportedInterrupt,
      CompletionScenario.UnreportedTerminate
    )
  do
    s"R623 omitting completion preserves empty stdout and final drain on early signals: ${scenario.name}" in
      completed(scenario, 0, None)

  // Windows cannot send a signal to one process. The tests of R364 show its console events.
  if !windows then
    "R625 a first signal stops gracefully and the stop hook logs reach the outputs" in
      Kyo.foreachDiscard(signals) { kind =>
        inDirectory { directory =>
          meet(program, HostScenario.Wait, directory, 0) { running =>
            running.await("INF] ready").andThen(running.signal(kind))
          }.map { ran =>
            assertLogged(ran, directory, startHooks ++ Vector("INF] ready") ++ stopHooks)
            assert(!ran.out.contains("command must be cancelled"), ran.out)
            assertNoOwner(directory)
          }
        }
      }

    "R625 a second signal still ends the process at once" in
      Kyo.foreachDiscard(signals) { kind =>
        inDirectory { directory =>
          meet(program, HostScenario.SlowStop, directory, kind.haltStatus) { running =>
            for
              _ <- running.await("INF] ready")
              _ <- running.signal(kind)
              _ <- running.await("INF] slow")
              _ <- running.signal(kind)
            yield ()
          }.map { ran =>
            assert(!ran.out.contains("b.stop.end") && !ran.out.contains("hook=a.stopped"), ran.out)
          }
        }
      }

    // JavaScript has one thread, so Node.js cannot handle a signal while a command computes.
    program match
      case _: Launcher.Node => ()
      case _ =>
        "R652 Second signal during synchronous native code" in
          Kyo.foreachDiscard(signals) { kind =>
            inDirectory { directory =>
              meet(program, HostScenario.Busy, directory, kind.haltStatus) { running =>
                for
                  _ <- running.await("busy")
                  _ <- running.signal(kind)
                  _ <- running.await("signal=taken")
                  _ <- running.signal(kind)
                yield ()
              }.map(ran => assert(!ran.out.contains("hook=a.stop"), ran.out))
            }
          }
    end match

    "R625 real parent signals stop a non-yielding logging worker and drain before telemetry" in
      Kyo.foreachDiscard(Vector(SignalKind.Interrupt, SignalKind.Terminate)) { kind =>
        inDirectory { directory =>
          meet(poller, HostScenario.SessionPoll, directory, 0) { running =>
            running.await("ready").andThen(running.signal(kind))
          }.map { ran =>
            val owner = poller match
              case _: Launcher.NodeWorker => Vector("owner-listeners=intact")
              case _ => Vector.empty
            assertSuffixes(
              ran.out,
              Vector(
                "diagnostic=stop",
                s"reason=Signal($kind)",
                "polled=true",
                "diagnostic=closed",
                "telemetry=flushed-after-drain",
                "telemetry=stop"
              ) ++ owner
            )
            assertSuffixes(
              read(directory, "session", FileFormat.Text),
              Vector("INF] command", "INF] diagnostic.last")
            )
            assertNoOwner(directory)
          }
        }
      }
  end if
end HostProgramsContract

object HostProgramsContract:
  private def hooks(names: String*) = names.toVector.map(name => s"INF] hook=$name")
  private val startHooks = hooks("a.starting", "a.start", "a.started")
  private val stopHooks =
    hooks("b.stopping", "a.stopping", "b.stop", "a.stop", "b.stopped", "a.stopped")
