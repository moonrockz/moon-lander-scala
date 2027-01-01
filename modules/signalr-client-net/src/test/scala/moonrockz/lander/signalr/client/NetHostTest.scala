package moonrockz.lander.signalr.client

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.client.NetHost.{NamedBackend, Ring}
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
      assert(NetHost.judge(NamedBackend.of(name), ring) == expected, s"'$name' with $ring")
    )
  }

  "R613 each name that kyo-net knows has its own case, and only another text is unknown" in {
    val names = Vector("", "epoll", "io_uring", "kqueue").map(NamedBackend.of)
    assert(names == NamedBackend.values.toVector.filter(_ != NamedBackend.Unknown))
    assert(Vector("Epoll", " epoll", "nio").forall(NamedBackend.of(_) == NamedBackend.Unknown))
  }

  "R613 a name that decides by itself does not ask the machine" in {
    def asked: Ring = throw new IllegalStateException("asked")
    assert(NetHost.judge(NamedBackend.Epoll, asked) == Absent)
    assert(NetHost.judge(NamedBackend.IoUring, asked) == refused)
  }

  "R613 a program that names no backend gets a transport on Linux by the name epoll, and elsewhere a refusal" in
    Abort.run[TransportFailure](NetHost.transport).map { result =>
      val name = Flag.get("kyo.net.backend").collect { case flag: StaticFlag[?] => flag.value }
      if LinktimeInfo.isLinux then assert(result.isSuccess && name == Some("epoll"))
      else assert(result.failure == refused && name.isEmpty)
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
end NetHostTest
