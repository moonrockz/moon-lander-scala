package moonrockz.lander.signalr.compat

import kyo.*
import kyo.test.*

/** The arguments of the load run (`R671`, `R672`). The run itself is `mise run check:signalr-load`.
  */
class LoadCheckTest extends Test[Async]:
  "R671 a heap limit is from 1 to 65536 megabytes" in {
    assert(HeapLimit.of(0).isEmpty && HeapLimit.of(-1).isEmpty && HeapLimit.of(65537).isEmpty)
    assert(HeapLimit.of(1).map(_.megabytes).contains(1))
    assert(HeapLimit.of(65536).map(_.megabytes).contains(65536))
  }

  "R671 with no argument each load runs with the limit of its own" in {
    assert(LoadCheck.parse(Vector.empty) == Right(Load.values.toVector.map(l => l -> l.heap)))
    assert(
      LoadCheck.parse(Vector("messages", "messages")) ==
        Right(Vector(Load.Messages -> Load.Messages.heap))
    )
  }

  "R671 a heap limit of the arguments takes the place of each limit" in {
    val limit = HeapLimit.of(300).getOrElse(fail("300 is a limit"))
    assert(
      LoadCheck.parse(Vector("--heap", "300", "sessions", "negotiations")) ==
        Right(Vector(Load.Sessions -> limit, Load.Negotiations -> limit))
    )
    assert(LoadCheck.parse(Vector("--heap", "300")).map(_.length) == Right(3))
  }

  "R671 an argument that is no load or no limit is refused" in {
    val wrong = Vector(
      Vector("--heap"),
      Vector("--heap", "0"),
      Vector("--heap", "65537"),
      Vector("--heap", "much"),
      Vector("session"),
      Vector("sessions", "--heap", "300")
    )
    wrong.foreach(arguments => assert(LoadCheck.parse(arguments).isLeft, arguments.toString))
  }

  "R671 each message of the load is one masked frame, also with the longest number" in {
    def payload(message: ClientMessage, opcode: Int): String =
      val frame = message.frame
      assert((frame(0) & 0xff) == (0x80 | opcode))
      assert((frame(1) & 0xff) == (0x80 | (frame.length - 6)) && frame.length - 6 < 126)
      assert(frame.slice(2, 6).forall(_ == 0))
      new String(frame.drop(6).toArray, "ISO-8859-1")
    assert(
      payload(ClientMessage.Handshake, 1) == "{\"protocol\":\"json\",\"version\":1}\u001e"
    )
    assert(
      payload(ClientMessage.Add(7), 1) ==
        "{\"type\":1,\"invocationId\":\"7\",\"target\":\"add\",\"arguments\":[7,1]}\u001e"
    )
    assert(payload(ClientMessage.Add(Int.MinValue), 1).endsWith("[-2147483648,1]}\u001e"))
    assert(payload(ClientMessage.Leave, 8) == "\u0003\u00e8")
  }
end LoadCheckTest
