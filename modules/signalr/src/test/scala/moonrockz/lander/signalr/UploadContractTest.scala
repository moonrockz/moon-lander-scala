package moonrockz.lander.signalr

import kyo.Result
import kyo.test.*

/** A hub method declares the upload streams that it takes, and the contract refuses a call with
  * another number (`R156`).
  */
class UploadContractTest extends Test[Any]:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private def name(text: String): MethodName = must(MethodName.parse(text))

  private val plain = HubMethod.call(name("plain"), Arguments.args0, Codec.unit)
  private val counted = HubMethod.stream(name("counted"), Arguments.args0, Codec.int)
  private val total = UploadMethod.call(name("total"), Arguments.args0, Codec.int, Codec.int)

  private val contract: HubContract =
    must(
      HubContract
        .create(must(HubName.parse("uploads")))
        .server(plain)
        .flatMap(_.server(counted))
        .flatMap(_.server(total.method))
    )

  private def call(target: MethodName, kind: CallKind, streams: Int): Call =
    Call(
      Some(must(InvocationId.parse("1"))),
      kind,
      target,
      Vector.empty,
      Vector.tabulate(streams)(n => must(StreamId.parse(s"s$n"))),
      Headers.Empty
    )

  private def wrong(target: String, sent: Int, takes: Int): String =
    s"An unexpected error occurred invoking '$target' on the server. " +
      s"HubException: Client sent $sent stream(s), Hub method expects $takes."

  "R156 only a method that `UploadMethod.call` declares takes an upload stream, and it takes one" in {
    assert(plain.uploads == UploadStreams.NoStream)
    assert(counted.uploads == UploadStreams.NoStream)
    assert(total.method.uploads == UploadStreams.OneStream)
    assert(contract.hubMethod(total.name).map(_.uploads) == Some(UploadStreams.OneStream))
    assert(contract.hubMethod(plain.name).map(_.uploads) == Some(UploadStreams.NoStream))
    assert(contract.hubMethod(name("other")).isEmpty)
  }

  "R156 the contract takes a call with the number of upload streams that its method takes, and refuses each other number with a text that names both numbers" in {
    val methods = Vector(
      (plain.name, CallKind.Single, 0),
      (counted.name, CallKind.Stream, 0),
      (total.name, CallKind.Single, 1)
    )
    val checks =
      for
        (target, kind, takes) <- methods
        sent <- 0 to 3
      yield
        val expected: Result[String, MethodName] =
          if sent == takes then Result.succeed(target)
          else Result.fail(wrong(target.value, sent, takes))
        contract.checkCall(call(target, kind, sent)).map(_.name) == expected
    assert(checks.forall(identity))
    assert(checks.size == 12)
  }

  "R156 the kind of a call is checked before its upload streams, and an unknown method before both" in {
    val streaming = contract.checkCall(call(total.name, CallKind.Stream, 0))
    val unknown = contract.checkCall(call(name("other"), CallKind.Single, 2))
    assert(
      streaming == Result.fail(
        "The client attempted to invoke the non-streaming 'total' method with a streaming invocation."
      )
    )
    assert(unknown == Result.fail("Unknown hub method 'other'"))
  }
end UploadContractTest
