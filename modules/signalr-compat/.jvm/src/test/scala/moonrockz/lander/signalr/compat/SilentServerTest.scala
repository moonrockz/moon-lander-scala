package moonrockz.lander.signalr.compat

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.signalr.HubUrl
import moonrockz.lander.signalr.client.{ClientTransport, KyoNetTransport}

/** The silent server, and the three silent checks of the JVM client against it (`R158`). The checks
  * measure real time, as they do in a silent run.
  */
class SilentServerTest extends Test[Async]:
  private def url(port: Int): HubUrl =
    HubUrl.parse(s"http://127.0.0.1:$port/silent").getOrElse(sys.error("The URL is not valid."))

  "R158 the silent server answers the upgrade with the accept value of RFC 6455" in {
    // The example of RFC 6455, section 1.3.
    assert(SilentServer.acceptOf("dGhlIHNhbXBsZSBub25jZQ==") == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")
    val head =
      "GET /silent HTTP/1.1\r\nHost: x\r\nsec-websocket-key:  abc== \r\nUpgrade: websocket\r\n\r\n"
    assert(SilentServer.keyOf(head) == Some("abc=="))
    assert(SilentServer.keyOf("GET / HTTP/1.1\r\nHost: x\r\n\r\n").isEmpty)
  }

  "R158 the JVM client passes the three silent checks: a start that fails at the handshake timeout, a connection that ends at the server timeout, and a cancel that ends at once" in {
    val closeWait = TimeLimit.ofMillis(500).getOrElse(sys.error("The close wait is no time limit."))
    given ClientTransport = new KyoNetTransport(closeWait = closeWait)
    val checks = SilentCheck.values.toVector
    Sync.defer(SilentServer.start()).map { server =>
      Sync.ensure(Sync.defer(server.close())) {
        Driver.runSilent(checks, url(server.mutePort), url(server.quietPort))(_ => ()).map { lines =>
          assert(lines == checks.map(ReportLine.Passed(_)))
        }
      }
    }
  }

  "R158 a silent check fails against a server that is not silent in its way" in {
    val closeWait = TimeLimit.ofMillis(500).getOrElse(sys.error("The close wait is no time limit."))
    given ClientTransport = new KyoNetTransport(closeWait = closeWait)
    Sync.defer(SilentServer.start()).map { server =>
      Sync.ensure(Sync.defer(server.close())) {
        // The two servers change places: the start succeeds where it must fail, and the client
        // that waits for a handshake answer never connects where it must time out.
        Driver
          .runSilent(
            Vector(SilentCheck.MuteStart, SilentCheck.QuietTimeout),
            url(server.quietPort),
            url(server.mutePort)
          )(_ => ())
          .map { lines =>
            val failed = lines.collect { case ReportLine.Failed(check, _) => check }
            assert(failed == Vector(SilentCheck.MuteStart, SilentCheck.QuietTimeout))
          }
      }
    }
  }
end SilentServerTest
