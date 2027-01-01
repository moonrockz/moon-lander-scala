package moonrockz.lander.signalr.client

import java.net.{InetAddress, ServerSocket}
import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.testkit.{Names, Tokens}
import moonrockz.lander.signalr.client.NetHost.Ring
import scala.scalanative.meta.LinktimeInfo

/** What the transport takes of Scala Native: the backend of `kyo-net` and the random source
  * (`R613`, `R136`). `kyo-net` chooses its backend one time for a process, so the cases that need a
  * process of their own are in the self-check of the native client program.
  */
class NetHostTest extends Test[Async]:
  private val refused = Present(TransportFailure.Unreachable("UnsupportedNetBackend"))

  "R613 a name decides by itself, and the machine decides where kyo-net knows no such name" in {
    val table = Vector(
      ("epoll", Ring.Ready, Absent),
      ("epoll", Ring.Missing, Absent),
      ("io_uring", Ring.Ready, refused),
      ("io_uring", Ring.Missing, refused),
      ("kqueue", Ring.Missing, refused),
      ("", Ring.Ready, refused),
      ("", Ring.Missing, Absent),
      // `kyo-net` compares the name as it is, so this one forces nothing.
      ("Epoll", Ring.Ready, refused),
      ("Epoll", Ring.Missing, Absent)
    )
    table.foreach((name, ring, expected) =>
      assert(NetHost.judge(name, ring) == expected, s"'$name' with $ring")
    )
  }

  "R613 a name that decides by itself does not ask the machine" in {
    def asked: Ring = throw new IllegalStateException("asked")
    assert(NetHost.judge("epoll", asked) == Absent)
    assert(NetHost.judge("io_uring", asked) == refused)
  }

  "R613 a program that names no backend gets a transport, on Linux by the name epoll" in
    Abort.run[TransportFailure](NetHost.transport).map { result =>
      assert(result.isSuccess)
      val name = Flag.get("kyo.net.backend").collect { case flag: StaticFlag[?] => flag.value }
      assert(!LinktimeInfo.isLinux || name == Some("epoll"))
    }

  "the random source gives each asked length, also above the limit of one system call" in
    Kyo
      .foreach(Chunk(0, 1, 4, 16, 256, 257, 600))(count =>
        NetHost.entropy.bytes(count).map(count -> _)
      )
      .map { drawn =>
        drawn.foreach((count, bytes) => assert(bytes.size == count))
        // Each part that one call fills has to hold random bytes: 64 zero bytes in a row do not come.
        val long = drawn.last._2
        assert(long.grouped(64).filter(_.size == 64).forall(_.exists(_ != 0)))
      }

  "the random source gives other bytes each time" in {
    for
      first <- NetHost.entropy.bytes(16)
      second <- NetHost.entropy.bytes(16)
    yield assert(first != second)
  }

  "R136 a port with no listener is an unreachable server, named by the class of the error only" in {
    val server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress)
    val port = server.getLocalPort
    server.close()
    val url = Names.url(s"http://127.0.0.1:$port/chat?id=abc")
    Abort.run[TransportFailure](new KyoNetTransport().open(url, Some(Tokens.access("t-ana")))).map {
      case Result.Failure(TransportFailure.Unreachable(detail)) =>
        assert(detail.nonEmpty && detail.forall(_.isLetterOrDigit))
      case other => assert(false, s"The open gave $other.")
    }
  }
end NetHostTest
