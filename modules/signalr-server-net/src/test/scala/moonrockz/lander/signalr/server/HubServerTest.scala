package moonrockz.lander.signalr.server

import java.io.File
import java.net.{InetAddress, ServerSocket}
import kyo.{Hub as _, *}
import moonrockz.lander.hubs.Hub
import moonrockz.lander.signalr.testkit.{Contracts, Names}
import moonrockz.lander.testkit.{OwnThread, Waits, must}
import scala.scalanative.meta.LinktimeInfo

/** The listener on Scala Native: the cases of both targets on Linux, and a refusal elsewhere
  * (`R670`).
  */
class HubServerTest extends HubServerContract:
  protected def descriptors: Option[Long] < Sync =
    Sync.defer {
      // Without the count the cases of the contract would check nothing.
      val entries = Option(new File("/proc/self/fd").list())
      Some(entries.getOrElse(sys.error("/proc/self/fd cannot be read")).length.toLong)
    }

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

    "R671 the time limits of a connection run on the clock of the listener, and leave with it" in {
      def queued: Int < Sync = Sync.defer(ServerHost.timers.getQueue.size)
      Scope.run {
        for
          server <- HubServer
            .bind(must(BindAddress.of("127.0.0.1", 0)), empty, ServerOptions(Names.path("/empty")))
          before <- queued
          // It sends nothing, so the listener waits for its request.
          silent <- Scope.acquireRelease(OwnThread.run(RawClient.connect(server.address.port)))(c =>
            Sync.defer(c.close())
          )
          waiting <- Waits.poll(queued)(_ > before)
          _ <- Sync.defer(silent.close())
          after <- Waits.poll(queued)(_ <= before)
        yield assert(waiting > before && after <= before)
      }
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
