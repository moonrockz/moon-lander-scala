package moonrockz.lander.signalr.net

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.net.NetBackend.{NamedBackend, Refusal, Ring}
import scala.scalanative.meta.LinktimeInfo

/** What the client and the server take of Scala Native: the backend of `kyo-net` and the random
  * source (`R613`, `R670`, `R136`). `kyo-net` chooses its backend one time for a process, so the
  * cases that need a process of their own are in the self-check of the program of the compatibility
  * suite.
  */
class NetBackendTest extends Test[Async]:
  private val named = Present(Refusal.OtherName)
  private val chosen = Present(Refusal.RingChosen)

  "R613 R670 a name decides by itself, and the machine decides where kyo-net knows no such name" in {
    val table = Vector(
      ("epoll", Ring.Ready, Absent),
      ("epoll", Ring.Missing, Absent),
      ("io_uring", Ring.Ready, named),
      ("io_uring", Ring.Missing, named),
      ("kqueue", Ring.Missing, named),
      ("", Ring.Ready, chosen),
      ("", Ring.Missing, Absent),
      // `kyo-net` compares the name as it is, so this one forces nothing.
      ("Epoll", Ring.Ready, chosen),
      ("Epoll", Ring.Missing, Absent)
    )
    table.foreach((name, ring, expected) =>
      assert(NetBackend.judge(NamedBackend.of(name), ring) == expected, s"'$name' with $ring")
    )
  }

  "R613 each name that kyo-net knows has its own case, and only another text is unknown" in {
    val names = Vector("", "epoll", "io_uring", "kqueue").map(NamedBackend.of)
    assert(names == NamedBackend.values.toVector.filter(_ != NamedBackend.Unknown))
    assert(Vector("Epoll", " epoll", "nio").forall(NamedBackend.of(_) == NamedBackend.Unknown))
  }

  "R613 a name that decides by itself does not ask the machine" in {
    def asked: Ring = throw new IllegalStateException("asked")
    assert(NetBackend.judge(NamedBackend.Epoll, asked) == Absent)
    assert(NetBackend.judge(NamedBackend.IoUring, asked) == named)
  }

  "R613 R670 a program that names no backend gets a transport on Linux by the name epoll, and elsewhere a refusal" in
    Abort.run[Refusal](NetBackend.transport).map { result =>
      val name = Flag.get("kyo.net.backend").collect { case flag: StaticFlag[?] => flag.value }
      if LinktimeInfo.isLinux then assert(result.isSuccess && name == Some("epoll"))
      else assert(result.failure == Present(Refusal.OtherSystem) && name.isEmpty)
    }

  "the random source gives each asked length, also above the limit of one system call" in
    Kyo
      .foreach(Chunk(0, 1, 4, 16, 256, 257, 600))(count =>
        SystemEntropy.bytes(count).map(count -> _)
      )
      .map { drawn =>
        drawn.foreach((count, bytes) => assert(bytes.size == count))
        // Each part that one call fills has to hold random bytes: 64 zero bytes in a row do not come.
        val long = drawn.last._2
        assert(long.grouped(64).filter(_.size == 64).forall(_.exists(_ != 0)))
      }

  "the random source gives other bytes each time" in {
    for
      first <- SystemEntropy.bytes(16)
      second <- SystemEntropy.bytes(16)
    yield assert(first != second)
  }
end NetBackendTest
