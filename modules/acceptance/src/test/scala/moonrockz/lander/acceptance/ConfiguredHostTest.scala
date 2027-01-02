package moonrockz.lander.acceptance

import java.nio.file.Path
import kyo.{Check as _, ExitCode as _, *}
import kyo.test.*
import moonrockz.lander.{Check, Child, ConfiguredComplete, ConfiguredHost, Worker}
import moonrockz.lander.config.{ConfigError, DiscoveryOptions}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.logging.{
  Delivery,
  Destination,
  Session,
  SinkFault,
  SinkName,
  SinkOperation,
  SinkTarget
}
import moonrockz.lander.testkit.must

/** Probe the real stderr stream without changing the test runner's process-wide settings. */
object NoProfilesWorker:
  def main(args: Array[String]): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val app = must(AppName.parse("worker"))
    val base = Path.of("").toAbsolutePath
    val run = ConfiguredHost.run[Worker.Settings, Unit](
      app,
      args.toVector,
      base,
      DiscoveryOptions(),
      destinations = _ => Vector.empty
    )(
      Worker.bind(_, base, Shutdown.default)
    )((_, _) =>
      Result.succeed(Child((), ServicePlan.empty[Unit], _ => Sync.defer(println("started"))))
    )
    val result = Sync.Unsafe.evalOrThrow(Fiber.initUnscoped(run).map(_.block(Duration.Infinity)))
    sys.exit(result.map(_.selected.value).getOrElse(1))
  end main
end NoProfilesWorker

class ConfiguredHostTest extends Test[Async]:
  "R26 disabled profiles warn once before discovery and keep JSONL clean" in HelloProcess
    .inDirectory { base =>
      val main = "moonrockz.lander.acceptance.NoProfilesWorker"
      val selection = Vector("--profiles", "metrics")
      val missing = selection ++ Vector("--config", "missing.toml")
      val warning = "Profile selection ignored because profiles are off"
      val success = HelloProcess(base, selection, main = main)
      val failure = HelloProcess(base, missing, main = main)
      val machine = HelloProcess(base, missing, Map("MOON_LANDER_DIAGNOSTICS" -> "jsonl"), main)
      assert(
        success.status == 0 && success.out.trim == "started" && success.err.linesIterator.toList == List(
          warning
        ),
        success.toString
      )
      val lines = failure.err.linesIterator.toList
      assert(
        failure.status == 2 && failure.out.isEmpty && lines.size == 2 && lines.head == warning,
        failure.toString
      )
      assert(
        machine.status == 2 && machine.err.linesIterator
          .map(line => ujson.read(line)("code").str)
          .toList == List("config.load"),
        machine.toString
      )
    }

  private val app = must(AppName.parse("worker"))
  private val shutdownLimit = must(TimeLimit.ofMillis(100))
  private val dir = Path.of("").toAbsolutePath.resolve("missing-child-test-directory")
  private val sink = SinkTarget.Custom(must(SinkName.parse("test")))
  private val pending = SignalSource.External(new SignalProbe:
    def read = Some(SignalKind.Interrupt))
  private type Factory = Session => Result[Fault, Child[Unit]]
  private def child(command: RunContext[Unit] => Work): Child[Unit] =
    Child((), ServicePlan.empty[Unit], command)
  private def launch(
      complete: ConfiguredComplete,
      args: Vector[String] = Vector.empty,
      source: SignalSource = SignalSource.Quiet,
      finalizeRun: Finalize = code => code,
      outputs: () => Vector[Destination]
  )(factory: Factory) =
    ConfiguredHost.run[Worker.Settings, Unit](
      app,
      args,
      dir,
      Check.discovery,
      Map.empty,
      source,
      finalizeRun,
      complete,
      _ => outputs()
    )(
      Worker.bind(_, dir, shutdownLimit)
    )((_, session) => factory(session))

  "R47 preflight preserves its reason under a pending signal and does not open logging" in {
    val cases = Vector(
      Vector("--help"),
      Vector("--unknown"),
      Vector("--environment=Local"),
      Vector("--config=absent.toml")
    )
    Kyo
      .foreach(cases.zipWithIndex) { (args, i) =>
        Kyo.foreach(List(false, true)) { signal =>
          for
            trace <- AtomicRef.init(Vector.empty[String])
            result <- launch(
              (o, c, s) => trace.updateAndGet(_ :+ s"${o.reason.productPrefix} ${c.value} $s").unit,
              args,
              if signal then pending else SignalSource.Quiet,
              c => trace.updateAndGet(_ :+ s"finalize ${c.value}").map(_ => c),
              () => sys.error("unexpected session")
            )(_ => sys.error("unexpected factory"))
            seen <- trace.get
          yield
            val reason = if i == 0 then "Requested" else "StartFailed"
            val status = if i == 0 then 0 else 2
            result.selected.value == status && seen == Vector(
              s"finalize $status",
              s"$reason $status None"
            )
        }
      }
      .map(rows => assert(rows.forall(_.forall(identity))))
  }

  "R47 construction and installation exceptions release the session without completion" in
    Kyo
      .foreach(List(true, false)) { construction =>
        val error = new IllegalStateException("deliberate")
        val source = SignalSource.Installed(_ => throw error)
        for
          events <- AtomicRef.init(Vector.empty[String])
          result <- Abort.run[Throwable](
            launch(
              (_, _, _) => events.updateAndGet(_ :+ "callback").unit,
              source = source,
              outputs = () =>
                Vector(
                  Destination(
                    sink,
                    _.event.message,
                    (_, _) => (),
                    () => events.updateAndGet(_ :+ "close").unit
                  )
                )
            )(_ => if construction then throw error else Result.succeed(child(_ => ())))
          )
          seen <- events.get
        yield
          val propagated = result match
            case Result.Panic(e) => e eq error
            case Result.Failure(e) => e eq error
            case _ => false
          propagated && seen == Vector("close")
        end for
      }
      .map(rows => assert(rows.forall(identity)))

  private enum Mode:
    case Normal, Owner, Usage, Binding, Pending, Refused, Factory, Startup, Early, Delivery,
      Maintenance,
      Timeout

  Mode.values.foreach { mode =>
    s"R47 configured callback after $mode" in Clock.withTimeControl { time =>
      Scope.run {
        for
          entries <- AtomicRef.init(Vector.empty[(Outcome, Int, Option[Delivery])])
          releases <- AtomicInt.init
          dispatch <- AtomicInt.init
          gate <- Fiber.Promise.init[Unit, Any]
          source = mode match
            case Mode.Pending => pending
            case Mode.Refused => SignalSource.Installed(_ => false)
            case _ => SignalSource.Quiet
          dest = Destination(
            sink,
            _.event.message,
            (_, _) =>
              mode match
                case Mode.Delivery => sys.error("write")
                case Mode.Maintenance =>
                  Emit.value(SinkFault(SinkOperation.DeleteOldFile, Some("old.log"), "EBUSY"))
                case _ => (),
            () => releases.incrementAndGet.unit
          )
          run <- Fiber.init(
            launch(
              (o, c, s) => entries.updateAndGet(_ :+ ((o, c.value, s))).unit,
              source = source,
              outputs = () => Vector(dest)
            ) { session =>
              val name = must(ServiceName.parse("one"))
              val service = Service[Unit](
                name,
                Map(
                  Phase.Start -> (_ =>
                    if mode == Mode.Startup then Abort.fail(HostedCommandError.Failed()) else ()
                  ),
                  Phase.Stop -> (_ =>
                    if mode == Mode.Timeout then gate.completeUnitDiscard.andThen(Async.never[Unit])
                    else ()
                  )
                )
              )
              val plan = ServicePlan.empty[Unit].add(service).getOrElse(fail("register"))
              if mode == Mode.Factory then Result.fail(Fault.Command())
              else
                Result.succeed(
                  Child(
                    (),
                    plan,
                    ctx =>
                      dispatch.incrementAndGet.andThen {
                        mode match
                          case Mode.Owner =>
                            ctx.control.stopFromEmbedder(
                              Some(must(ExitCode.from(7)))
                            )
                          case Mode.Usage => Abort.fail(HostedCommandError.Usage())
                          case Mode.Binding =>
                            Abort.fail(HostedCommandError.Configuration(ConfigError.LoadFailed))
                          case Mode.Early => session.close.unit
                          case _ => ()
                      }
                  )
                )
              end if
            }
          )
          _ <-
            if mode == Mode.Timeout then
              gate.get
                .andThen(time.awaitPendingSleepers(1))
                .andThen(time.advance(100.millis, Duration.Zero))
            else Kyo.unit
          result <- run.get
          seen <- entries.get
          closed <- releases.get
          calls <- dispatch.get
        yield
          val (reason, status, count) = mode match
            case Mode.Factory | Mode.Refused | Mode.Startup => ("StartFailed", 1, 0)
            case Mode.Usage | Mode.Binding => ("Failed", 2, 1)
            case Mode.Pending => ("Signal", 0, 0)
            case Mode.Owner => ("Embedder", 7, 1)
            case Mode.Delivery | Mode.Timeout => ("Completed", 1, 1)
            case _ => ("Completed", 0, 1)
          assert(
            result.outcome.reason.productPrefix == reason && result.selected.value == status && calls == count
          )
          assert(
            seen.size == 1 && seen.head._1 == result.outcome && seen.head._2 == status && closed == 1
          )
          // A fault that lost no record is in the report and does not change the exit code.
          assert(seen.head._3.exists(_.warnings.nonEmpty) == (mode == Mode.Maintenance))
          assert(seen.head._3.forall(_.successful) == (mode != Mode.Delivery))
          assert(
            result.outcome.faults.contains(Fault.Timeout(shutdownLimit)) == (mode == Mode.Timeout)
          )
      }
    }
  }
  "R47 completion can observe an unacknowledged close before physical release" in Clock
    .withTimeControl { time =>
      Scope.run {
        for
          entered <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          observed <- AtomicRef.init(Vector.empty[Option[Delivery]])
          dest = Destination(
            sink,
            _.event.message,
            (_, _) => (),
            () => entered.completeUnitDiscard.andThen(release.get)
          )
          run <- Fiber.init(
            launch(
              (_, _, snapshot) => observed.updateAndGet(_ :+ snapshot).unit,
              outputs = () => Vector(dest)
            )(_ => Result.succeed(child(_ => ())))
          )
          _ <- entered.get
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(5.seconds, Duration.Zero)
          result <- run.get
          seen <- observed.get
          _ <- release.completeUnitDiscard
        yield
          assert(result.selected.value == 1 && seen.size == 1)
          val report = seen.head
          assert(report.exists(_.timedOut), report.toString)
          assert(report.map(_.counts(sink.name).unsettled) == Some(0L))
      }
    }
end ConfiguredHostTest
