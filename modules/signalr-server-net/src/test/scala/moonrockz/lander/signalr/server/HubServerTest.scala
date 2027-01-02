package moonrockz.lander.signalr.server

import java.io.File
import java.net.{InetAddress, ServerSocket}
import kyo.{Hub as _, *}
import moonrockz.lander.hubs.Hub
import moonrockz.lander.signalr.testkit.{Contracts, Names}
import moonrockz.lander.testkit.must
import scala.scalanative.meta.LinktimeInfo

/** The listener on Scala Native: the cases of both targets on Linux, and a refusal elsewhere
  * (`R670`).
  */
class HubServerTest extends HubServerContract:
  protected def descriptors: Option[Long] < Sync =
    Sync.defer(Option(new File("/proc/self/fd").list()).map(_.length.toLong))

  private def empty: Hub = must(Hub.bind(Contracts.serving(Names.hub("empty"))).build)

  if LinktimeInfo.isLinux then
    overTheNetwork()

    "R670 a program that names no backend binds on epoll" in
      Scope.run {
        for
          server <- HubServer
            .bind(must(BindAddress.of("127.0.0.1", 0)), empty, ServerOptions(Names.path("/empty")))
          name = Flag.get("kyo.net.backend").collect { case flag: StaticFlag[?] => flag.value }
        yield assert(server.address.port > 0 && name == Some("epoll"))
      }
  else
    "R670 a system without a backend of this server refuses the bind, and the port stays free" in {
      val free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)
      val port = free.getLocalPort
      free.close()
      Scope.run {
        Abort
          .run[ServerError](
            HubServer
              .bind(
                must(BindAddress.of("127.0.0.1", port)),
                empty,
                ServerOptions(Names.path("/empty"))
              )
          )
          .map { result =>
            new ServerSocket(port, 1, InetAddress.getLoopbackAddress).close()
            result match
              case Result.Failure(ServerError.UnsupportedBackend(detail)) =>
                assert(detail.contains("Linux"))
              case other => fail(s"Expected a refusal, got $other")
          }
      }
    }
  end if
end HubServerTest
