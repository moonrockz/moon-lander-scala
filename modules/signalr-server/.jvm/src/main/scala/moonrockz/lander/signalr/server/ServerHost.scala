package moonrockz.lander.signalr.server

import kyo.*
import kyo.net.{NetPlatform, Transport}

/** What `HubServer` needs of its target, on the JVM. Scala Native has an object with the same
  * members in `moon-lander-signalr-server-net`.
  */
private[server] object ServerHost:
  /** Class of the `kyo-net` transport of the NIO backend. A test pins this name. */
  val NioTransportClass = "kyo.net.internal.NioTransport"

  /** System property that forces a `kyo-net` backend. */
  val BackendProperty = "kyo.net.backend"

  /** Decide whether the listener runs on the selected `kyo-net` backend.
    *
    * The listener is proven on NIO. It also runs when the program forced `nio` or `epoll` by name.
    * Any other backend, such as `io_uring` selected without a word by a native classifier artifact
    * on the class path, is refused, because the listener cannot confirm a close on it.
    */
  def checkBackend(
      transportClass: String,
      forced: Option[String]
  ): Result[ServerError, Unit] =
    val forcedName = forced.map(_.trim.toLowerCase).filter(_.nonEmpty)
    if transportClass == NioTransportClass then Result.succeed(())
    else if forcedName.contains("nio") || forcedName.contains("epoll") then Result.succeed(())
    else
      Result.fail(
        ServerError.UnsupportedBackend(
          s"The kyo-net transport is $transportClass. The hub server supports the nio backend; " +
            s"set -D$BackendProperty=nio, or force epoll by name."
        )
      )

  /** The transport of `kyo-net`, or the reason why the listener does not run on it. */
  def transport: Transport < (Sync & Abort[ServerError]) =
    Sync.defer(NetPlatform.transport).map { transport =>
      Abort
        .get(checkBackend(transport.getClass.getName, sys.props.get(BackendProperty)))
        .andThen(transport)
    }

  /** The clock of a listener whose caller has `clock`. Here it is the same one. */
  def clockFor(clock: Clock): Clock = clock
end ServerHost
