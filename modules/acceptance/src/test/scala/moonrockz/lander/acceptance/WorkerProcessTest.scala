package moonrockz.lander.acceptance

import java.io.BufferedReader
import java.nio.file.{Files, Path}
import java.util.concurrent.{CompletableFuture, TimeUnit}
import kyo.{<, Abort, Fiber, Sync}
import kyo.test.*
import moonrockz.lander.Worker
import moonrockz.lander.config.ConfigError
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** Only child processes install real handlers or exercise immediate termination. */
object ProbeWorker:
  /** A mode `raise=TERM,INT` sends these signals to its own process: the first from the command and
    * the second from a stop hook that never ends. This works on Windows too, where one process
    * cannot send a signal to another.
    */
  private def raised(mode: String): List[String] =
    mode match
      case s"raise=$names" => names.split(",").toList
      case _ => Nil
  private def raise(name: String) = Sync.defer(sun.misc.Signal.raise(new sun.misc.Signal(name)))

  private val received = new java.util.concurrent.atomic.AtomicBoolean

  def main(args: Array[String]): Unit =
    val mode = args.head
    val signalled = raised(mode)
    def mark(text: String) = Sync.defer(println(text))
    val service = Service[Worker.State](
      must(ServiceName.parse("probe")),
      Map(
        Phase.Stop -> (ctx =>
          ctx.reason.map { reason =>
            mode match
              case "usage" | "report" | "configuration" | "status" =>
                Abort.fail(HostedCommandError.Failed())
              case "late" | "escalate" | "timeout" =>
                mark(reason.toString).map(_ => Fiber.never.map(_.get))
              case _ if signalled.sizeIs > 1 =>
                mark(reason.toString)
                  .map(_ => raise(signalled(1)))
                  .map(_ => Fiber.never.map(_.get))
              case _ => ctx.state.logger.info(reason.toString)
          }
        ),
        Phase.Stopped -> (ctx =>
          if mode == "escalate" then mark("Final hook") else ctx.state.logger.info("Final hook")
        )
      )
    )
    val plan = ServicePlan.empty[Worker.State].add(service).getOrElse(sys.error("fixture"))
    val command: Worker.Command = ctx =>
      mode match
        case "usage" | "report" => Abort.fail(HostedCommandError.Usage())
        case "configuration" => Abort.fail(HostedCommandError.Configuration(ConfigError.LoadFailed))
        case "late" => Abort.fail(HostedCommandError.Failed())
        case "status" => ctx.exit(must(ExitCode.from(3)))
        case "success" => ()
        // The command only polls, so no other work of its fiber can see the signal.
        case "poll" => mark("Ready").map(_ => while !ctx.stopRequestedNow() do ())
        // It never looks for a stop request. It only waits until the host has the first signal.
        case s"busy=$name" =>
          mark("Ready")
            .map(_ => raise(name))
            .map(_ => while !received.get do ())
            .map(_ => raise(name))
            .map(_ => while true do ())
        case _ if signalled.nonEmpty =>
          mark("Ready").map(_ => raise(signalled.head)).map(_ => Fiber.never.map(_.get))
        case _ => mark("Ready").map(_ => Fiber.never.map(_.get))
    val signals: Signals =
      if mode == "report" then gateReports()
      else
        (receive: SignalKind => Unit < Sync) =>
          ProcessSignals.platform.install(kind => receive(kind).map(_ => received.set(true)))
    sys.exit(Worker.launch(Vector.empty, signals, plan, command))
  end main
  // Hold the first machine diagnostic until a real TERM has reached the stop token.
  private def gateReports(): Signals =
    val received = new java.util.concurrent.CountDownLatch(1)
    System.setErr(new java.io.PrintStream(System.err):
      override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
        if received.getCount > 0 then
          System.out.println("Reporting")
          require(received.await(10, TimeUnit.SECONDS))
        super.write(bytes, offset, length))
    receive => ProcessSignals.platform.install(kind => receive(kind).map(_ => received.countDown()))

end ProbeWorker

class WorkerProcessTest extends Test[Any]:
  // Concurrent child JVM startups can exhaust the signal handshake deadline on small CI runners.
  override def config: RunConfig = super.config.sequential

  private val machine = Map("MOON_LANDER_DIAGNOSTICS" -> "jsonl", "MOON_LANDER_TRACE" -> "1")
  private val main = "moonrockz.lander.Worker"
  private val probe = "moonrockz.lander.acceptance.ProbeWorker"
  private val toml = """[logging.console]
enabled=false
[logging.files.audit]
directory="."
rolling="size"
format="jsonl"
"""
  private def codes(out: Output) =
    out.err.linesIterator.map(line => ujson.read(line)("code").str).toVector
  private def messages(dir: Path) = Files
    .readString(dir.resolve("audit.jsonl"))
    .linesIterator
    .map(line => ujson.read(line)("message").str)
    .toVector

  "R40 invalid shutdown limit precedes logging and every hook" in HelloProcess.inDirectory { dir =>
    Files.writeString(dir.resolve("worker.toml"), "server.shutdown_timeout='0s'\n" + toml)
    val out = HelloProcess(dir, env = machine, main = main)
    assert(
      out.status == 2 && codes(out) == Vector("config.decode") && !out.err.contains(
        "0s"
      ) && out.out.isEmpty,
      out.toString
    )
    assert(
      !Files.exists(dir.resolve("audit.jsonl")) && !Files.exists(dir.resolve("audit.jsonl.lock"))
    )
  }
  "R42 usage and configuration outrank failed cleanup, which outranks application status" in {
    for (mode, expected, status) <- Vector(
        ("usage", Vector("command.usage", "host.hook"), 2),
        ("configuration", Vector("config.load", "host.hook"), 2),
        ("status", Vector("host.hook"), 1)
      )
    do
      HelloProcess.inDirectory { dir =>
        Files.writeString(dir.resolve("worker.toml"), toml)
        val out = HelloProcess(dir, Vector(mode), machine, probe)
        assert(out.status == status && codes(out) == expected && out.out.isEmpty, out.toString)
        val log = messages(dir)
        assert(
          log.take(4) == Vector("Started", "Stopping", "Final hook", "Stopped") && log
            .drop(4)
            .map(_.takeWhile(_ != ' ')) == expected,
          log.toString
        )
      }
  }
  "R42 delivery failure changes only success to one" in HelloProcess.inDirectory { dir =>
    Files.writeString(dir.resolve("blocked"), "file")
    Files.writeString(dir.resolve("worker.toml"), toml.replace("\".\"", "\"blocked\""))
    val out = HelloProcess(dir, Vector("success"), machine, probe)
    assert(out.status == 1 && codes(out) == Vector("logging.delivery"), out.toString)
    val other = HelloProcess(dir, Vector("usage"), machine, probe)
    assert(other.status == 2 && codes(other).last == "logging.delivery")
  }

  private def expect(reader: BufferedReader, expected: String): Unit =
    val line = CompletableFuture.supplyAsync(() => reader.readLine()).get(15, TimeUnit.SECONDS)
    require(line == expected, s"Expected $expected, saw $line")
  private def signal(child: Process, kind: String): Unit =
    require(child.isAlive)
    val sender = new ProcessBuilder("kill", "-" + kind, child.pid().toString).start()
    try require(sender.waitFor(5, TimeUnit.SECONDS) && sender.exitValue() == 0)
    finally
      if sender.isAlive then
        val _ = sender.destroyForcibly()

  "R364 Explicit signal ownership" - {
    // Each leaf runs on Linux, macOS and Windows.
    "a signal of the process stops the worker, which ends with 0" in {
      for (kind, name, status) <- Vector(("TERM", "Terminate", 0), ("INT", "Interrupt", 0)) do
        HelloProcess.inDirectory { dir =>
          Files.writeString(dir.resolve("worker.toml"), toml)
          val out = HelloProcess(dir, Vector(s"raise=$kind"), machine, probe)
          assert(out.status == status && out.err.isEmpty, out.toString)
          assert(
            messages(dir) == Vector(
              "Started",
              "Stopping",
              s"Some(Signal($name))",
              "Final hook",
              "Stopped"
            )
          )
        }
    }

    "R652 Second signal during synchronous native code" in {
      for (name, status) <- Vector(("INT", 130), ("TERM", 143)) do
        HelloProcess.inDirectory { dir =>
          Files.writeString(dir.resolve("worker.toml"), toml)
          val out = HelloProcess(dir, Vector(s"busy=$name"), machine, probe)
          assert(out.status == status && out.err.isEmpty, out.toString)
          assert(out.out.linesIterator.toVector == Vector("Ready"), out.toString)
        }
    }

    // The second signal cuts the stop short, so the process ends with the status of that signal.
    "Existing default signal policy" in {
      for (first, second, name, status) <- Vector(
          ("TERM", "INT", "Terminate", 130),
          ("INT", "TERM", "Interrupt", 143),
          ("INT", "INT", "Interrupt", 130)
        )
      do
        HelloProcess.inDirectory { dir =>
          Files.writeString(dir.resolve("worker.toml"), toml)
          val out = HelloProcess(dir, Vector(s"raise=$first,$second"), machine, probe)
          assert(out.status == status && out.err.isEmpty, out.toString)
          assert(
            out.out.linesIterator.toVector == Vector("Ready", s"Some(Signal($name))"),
            out.toString
          )
        }
    }
  }

  if !sys.props.get("os.name").exists(_.startsWith("Windows")) then
    "R41 Linux and macOS process signals" - {
      "a command that only polls sees the signal" in HelloProcess.inDirectory { dir =>
        Files.writeString(dir.resolve("worker.toml"), toml)
        val out = HelloProcess(
          dir,
          Vector("poll"),
          machine,
          probe,
          Some { (p, r) =>
            expect(r, "Ready")
            signal(p, "TERM")
          }
        )
        assert(out.status == 0 && out.err.isEmpty, out.toString)
      }
      "rejects inherited ignored signals before announcing readiness" in {
        for sig <- Vector("INT", "TERM") do
          HelloProcess.inDirectory { dir =>
            Files.writeString(dir.resolve("worker.toml"), toml)
            val out = HelloProcess(
              dir,
              Vector("success"),
              machine,
              probe,
              prefix = Vector("sh", "-c", s"trap '' $sig; exec \"$$@\"", "sh")
            )
            assert(out.status == 1 && codes(out) == Vector("host.signals"), out.toString)
            assert(messages(dir).forall(_.startsWith("host.signals")))
          }
      }
      "R42 retains both diagnostics when TERM arrives after Stopped" in HelloProcess.inDirectory {
        dir =>
          Files.writeString(dir.resolve("worker.toml"), toml)
          val out = HelloProcess(
            dir,
            Vector("report"),
            machine,
            probe,
            Some { (p, r) =>
              expect(r, "Reporting")
              signal(p, "TERM")
            }
          )
          assert(
            out.status == 2 && codes(out) == Vector("command.usage", "host.hook"),
            out.toString
          )
          assert(
            messages(dir).takeRight(3).map(_.takeWhile(_ != ' ')) == Vector(
              "Stopped",
              "command.usage",
              "host.hook"
            )
          )
      }
      "gracefully closes the real inbox on TERM and INT" in {
        for (kind, status) <- Vector(("TERM", 0), ("INT", 0)) do
          HelloProcess.inDirectory { dir =>
            Files.writeString(dir.resolve("worker.toml"), toml)
            val out = HelloProcess(
              dir,
              env = machine,
              main = main,
              interact = Some { (p, r) =>
                expect(r, "Ready")
                signal(p, kind)
              }
            )
            assert(out.status == status && out.err.isEmpty, out.toString)
            assert(messages(dir) == Vector("Opened", "Started", "Stopping", "Closed", "Stopped"))
          }
      }
      "escalates a second distinct signal during a blocked stop hook" in HelloProcess.inDirectory {
        dir =>
          Files.writeString(dir.resolve("worker.toml"), toml)
          val out = HelloProcess(
            dir,
            Vector("escalate"),
            machine,
            probe,
            Some { (p, r) =>
              expect(r, "Ready")
              signal(p, "TERM")
              expect(r, "Some(Signal(Terminate))")
              signal(p, "INT")
            }
          )
          assert(out.status == 130 && out.err.isEmpty, out.toString)
          assert(!out.out.contains("Final hook"))
      }
      "R42 a late TERM keeps the status of the failure, and the timeout stays visible" in HelloProcess
        .inDirectory { dir =>
          Files.writeString(dir.resolve("worker.toml"), "server.shutdown_timeout='2s'\n" + toml)
          val out = HelloProcess(
            dir,
            Vector("late"),
            machine,
            probe,
            Some { (p, r) =>
              expect(r, "Some(Failed(Command(None)))")
              signal(p, "TERM")
            }
          )
          assert(
            out.status == 1 && codes(out) == Vector("command.failed", "host.timeout"),
            out.toString
          )
          assert(messages(dir).take(3) == Vector("Started", "Stopping", "Stopped"))
        }
      "R42 a timeout and a delivery failure after a signal give 1" in HelloProcess.inDirectory {
        dir =>
          Files.writeString(dir.resolve("blocked"), "file")
          // Allow the real JVM to reach the blocked hook under load. ServiceContract checks
          // the exact 99/100 ms boundary using Kyo virtual time.
          Files.writeString(
            dir.resolve("worker.toml"),
            "server.shutdown_timeout='2s'\n" + toml.replace("\".\"", "\"blocked\"")
          )
          val out = HelloProcess(
            dir,
            Vector("timeout"),
            machine,
            probe,
            Some { (p, r) =>
              expect(r, "Ready")
              signal(p, "TERM")
              expect(r, "Some(Signal(Terminate))")
            }
          )
          assert(
            out.status == 1 && codes(out) == Vector("host.timeout", "logging.delivery"),
            out.toString
          )
      }
    }
  end if
end WorkerProcessTest
