package moonrockz.lander.signalr.testkit

import kyo.*
import kyo.test.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.Codec
import scala.compiletime.testing.typeChecks

/** The Object Mothers build the messages that their names say, and refuse a value that is not valid
  * with the place of the test.
  */
class SignalRTestkitTest extends Test[Any]:
  import Names.{invocation, method, stream}

  private val first = invocation("1")
  private val upload = stream("up")

  /** The JSON of a message, as the hub protocol writes it. */
  private def wire(message: HubMessage): String = message.toJsonText

  "a call holds its ID, its target, and its arguments, and a post holds no ID" in {
    assert(
      wire(Messages.invoke(first, method("add"), HubValue.Int64(1), HubValue.Str("b"))) ==
        """{"type":1,"invocationId":"1","target":"add","arguments":[1,"b"]}"""
    )
    assert(
      wire(Messages.post(method("log"), HubValue.Bool(true))) ==
        """{"type":1,"target":"log","arguments":[true]}"""
    )
    assert(
      wire(Messages.invokeWithUploads(first, method("sum"), upload)).contains(
        """"streamIds":["up"]"""
      )
    )
  }

  "a stream opens, gives items, and ends, and an upload uses the same messages under its own ID" in {
    assert(wire(Messages.openStream(first, method("count"))).startsWith("""{"type":4,"""))
    assert(wire(Messages.item(first, HubValue.Int64(7))).startsWith("""{"type":2,"""))
    assert(wire(Messages.cancel(first)).startsWith("""{"type":5,"""))
    assert(
      Messages.uploadItem(upload, HubValue.Int64(7)) == Messages.item(
        invocation("up"),
        HubValue.Int64(7)
      )
    )
    assert(Messages.uploadDone(upload) == Messages.done(invocation("up")))
    assert(Messages.uploadFailed(upload, "no") == Messages.failed(invocation("up"), "no"))
  }

  "a close says whether the client can come back" in {
    assert(!wire(Messages.close).contains("true"))
    assert(wire(Messages.closeForNow).contains(""""allowReconnect":true"""))
  }

  "a batch holds one frame for each message, and a frame gives its message back" in {
    val done = Messages.done(first)
    val batch = FrameBatch.of(done, Messages.close)
    assert(FrameBuffer.Empty.push(batch.text)._2 == Vector(wire(done), wire(Messages.close)))
    assert(Frames.message(done.toFrame) == done)
  }

  "a batch does not take the place of the JSON of a message or of one frame" in {
    assert(typeChecks("""(batch: FrameBatch) => FrameBuffer.Empty.push(batch.text)"""))
    assert(!typeChecks("""(batch: FrameBatch) => HubMessage.parse(batch)"""))
    assert(!typeChecks("""(batch: FrameBatch) => Frames.message(batch)"""))
  }

  "a contract holds its methods in order" in {
    val add = HubMethod.call(method("add"), Arguments.args2(Codec.int, Codec.int), Codec.int)
    val count = HubMethod.stream(method("count"), Arguments.args0, Codec.int)
    val contract = Contracts.serving(Names.hub("chat"), add, count)
    assert(contract.hubMethods.map(_.name) == Vector(add.name, count.name))
  }

  "a name that breaks its rule throws with the rule and the place of the test" in {
    val text =
      try
        val _ = Names.hub("1hub")
        ""
      catch case error: IllegalStateException => error.getMessage
    assert(text.contains("SignalRTestkitTest.scala"))
  }

  "a limit has the size that its name says" in {
    assert(Limits.seconds(2) == Limits.millis(2000))
    assert(Limits.count(3).toInt == 3)
    assert(SizeLimit.bytes(16) == Result.succeed(Limits.bytes(16)))
  }
end SignalRTestkitTest
