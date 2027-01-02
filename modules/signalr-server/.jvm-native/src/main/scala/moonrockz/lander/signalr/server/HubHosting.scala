package moonrockz.lander.signalr.server

import kyo.{Hub as _, *}
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.hosting.*
import moonrockz.lander.hubs.{DrainReport, Hub}

/** A hub server as a hosted service of a Moon-Lander host, on the JVM and on Scala Native for
  * Linux.
  */
object HubHosting:
  /** Make the service `name` that serves `hub` at `address`.
    *
    * The start hook binds the server in the scope of the host run, so the listener ends with the
    * run. When the host starts to stop, the service drains the hub within `drainLimit`: new
    * requests get `503`, open invocations finish or are cancelled at the limit, and each client
    * gets a Close message. Give a `drainLimit` below the shutdown time limit of the host, which
    * bounds the whole stop.
    *
    * When the bind fails, the service gives `ServerEvent.BindFailed`, which names the address, to
    * `options.onEvent`, and the host start fails with `Fault.Hook(name, Phase.Start)`, which names
    * the service.
    *
    * @param started
    *   Gets the bound server, whose `address` holds the port that the operating system chose for
    *   port 0.
    * @param drained
    *   Gets the report of the drain.
    */
  def service[S](
      name: ServiceName,
      address: BindAddress,
      hub: Hub,
      options: ServerOptions,
      drainLimit: TimeLimit,
      listener: ListenerOptions = ListenerOptions(),
      started: HubServer => Unit < Sync = _ => (),
      drained: DrainReport => Unit < Sync = _ => ()
  ): Service[S] =
    def bindFailed(error: ServerError): Unit < Sync =
      val detail = error match
        case ServerError.BindFailed(_, text) => text
        case other => other.message
      // A failing event handler changes nothing: the start fails with the fault of the hook.
      Abort.run[Nothing](Sync.defer(options.onEvent(ServerEvent.BindFailed(address, detail)))).unit

    def start(ctx: RunContext[S]): Work =
      Abort.run[ServerError](HubServer.bind(address, hub, options, listener)).map {
        case Result.Success(server) =>
          ctx.on(Lifetime.Stopping)(server.stop(drainLimit).map(drained)).andThen(started(server))
        case Result.Failure(error) =>
          bindFailed(error).andThen(Abort.fail(HostedCommandError.Failed()))
        case Result.Panic(cause) => Abort.panic(cause)
      }

    Service(name, Map(Phase.Start -> start))
  end service
end HubHosting
