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

  private def reasons(lines: Vector[ReportLine]): Vector[(RunCheck, String)] =
    lines.collect { case ReportLine.Failed(check, reason) => check -> reason }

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
        Driver
          .runSilent(
            checks,
            MuteServer(url(server.mutePort)),
            QuietServer(url(server.quietPort))
          )(_ => ())
          .map(lines => assert(lines == checks.map(ReportLine.Passed(_)), reasons(lines).toString))
      }
    }
  }

  "R158 each silent check fails against the server that is silent in the other way, and says what it met" in {
    val closeWait = TimeLimit.ofMillis(500).getOrElse(sys.error("The close wait is no time limit."))
    given ClientTransport = new KyoNetTransport(closeWait = closeWait)
    Sync.defer(SilentServer.start()).map { server =>
      Sync.ensure(Sync.defer(server.close())) {
        // The two servers change places. Against the server that answers the handshake, the start
        // succeeds where it must fail. Against the server that answers nothing, no connection
        // starts, so there is none that could time out or hold an invocation.
        Driver
          .runSilent(
            SilentCheck.values.toVector,
            MuteServer(url(server.quietPort)),
            QuietServer(url(server.mutePort))
          )(_ => ())
          .map { lines =>
            val met = reasons(lines)
            assert(met.map(_._1) == SilentCheck.values.toVector, lines.toString)
            assert(met.head._2.startsWith("the start ended with"), met.toString)
            // The start of the other two fails at the handshake timeout of two seconds, and not
            // at the limit of a scenario.
            assert(met.tail.forall(_._2.contains("handshake")), met.toString)
          }
      }
    }
  }
end SilentServerTest
