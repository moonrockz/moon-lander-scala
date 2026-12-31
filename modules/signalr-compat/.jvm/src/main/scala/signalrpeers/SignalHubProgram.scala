package signalrpeers

import kyo.*
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.{Callbacks, ProcessSignals, ServiceName, ServicePlan}
import moonrockz.lander.signalr.compat.{HubMemory, Port, ReportLine, ScenarioHub}
import moonrockz.lander.signalr.server.{BindAddress, HubHosting, HubServer, ServerOptions}

/** The scenario hub as a service of a Moon-Lander host that owns the signals of its process. This
  * is the program that a user of the port writes, so it is outside the packages of the port and
  * uses public names only.
  *
  * It serves the hub on a free port of the loopback address and writes `ready <port> <port>`. A
  * SIGINT or a SIGTERM stops the host: the hub service drains, each client gets a Close message,
  * and the program ends with the status of the outcome, which is 0 for a stop with no fault. The
  * end of the standard input asks for the same stop, so the program does not outlive a runner that
  * was killed.
  */
object SignalHubProgram extends KyoApp:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The signal hub program has a value that is not valid: $result"))

  private val app: AppName = must(AppName.parse("signal-hub"))
  private val service: ServiceName = must(ServiceName.parse("hub"))
  private val loopback: BindAddress = must(BindAddress.of("127.0.0.1", 0))

  /** Most time that the stop waits for open invocations. */
  private val drainLimit: TimeLimit = must(TimeLimit.ofSeconds(2))

  /** The runner waits for each line, so each line is flushed. */
  private def say(line: String): Unit < Sync =
    Sync.defer {
      java.lang.System.out.println(line)
      java.lang.System.out.flush()
    }

  /** The program has one hub, so both ports of the line are its port. */
  private def ready(server: HubServer): Unit < Sync =
    val port = Port
      .parse(server.address.port.toString)
      .getOrElse(sys.error("The bound port is not a port."))
    say(ReportLine.render(ReportLine.Ready(port, port)))

  /** Ask for a stop when the standard input ends. The read blocks, so it has a thread of its own,
    * and that thread has no Kyo task: it asks through the callbacks of the run control.
    */
  private def stopWithInput(callbacks: Callbacks): Unit < Sync =
    Sync.defer {
      val work: Runnable = () =>
        try while java.lang.System.in.read() >= 0 do ()
        catch case _: java.io.IOException => ()
        finally callbacks.requestStop()
      val thread = new Thread(work, "standard-input")
      thread.setDaemon(true)
      thread.start()
    }

  run {
    for
      memory <- HubMemory.init
      hub = HubHosting.service[Unit](
        service,
        loopback,
        ScenarioHub.hub(memory),
        ServerOptions(ScenarioHub.endpoint),
        drainLimit,
        started = ready
      )
      plan = must(ServicePlan.empty[Unit].add(hub))
      outcome <- plan.run(app, (), signals = ProcessSignals.platform)(_ => ()) { ctx =>
        stopWithInput(ctx.control.callbacks).andThen(ctx.awaitStop)
      }
      _ <- Sync.defer(java.lang.System.exit(outcome.status))
    yield ()
  }
end SignalHubProgram
