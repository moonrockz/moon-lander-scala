package moonrockz.lander.signalr

import kyo.Result
import kyo.test.*

/** An outgoing upload stream belongs to its invocation (`R153`). */
class UploadOwnershipTest extends Test[Any]:
  private def must[E, A](result: Result[E, A]): A =
    result.getOrElse(sys.error(s"The test value is not valid: $result"))

  private val sum: MethodName = must(MethodName.parse("sum"))

  /** A client state after the handshake. */
  private def open: ProtocolState =
    val (start, _) = ProtocolState.client(None, DepthLimit.DefaultMessageDepth)
    val (opened, _) = start.receive("{}" + Framing.RecordSeparator)
    opened

  /** The usage error of one more item on `stream`, or `None` when the stream takes it. */
  private def refused(state: ProtocolState, stream: StreamId): Option[UsageError] =
    state.uploadItem(stream, HubValue.Int64(1L)).failure.toOption

  "R153 the upload stream of an invocation takes items until the invocation completes, and none after" in {
    val (called, invoked, _) = must(open.call(CallMode.Blocking, sum, Vector.empty, uploads = 1))
    val id = invoked.invocationId.getOrElse(sys.error("id"))
    val stream = invoked.streamIds.head
    assert(refused(called, stream).isEmpty)
    val (completed, _) =
      called.receive(HubMessage.Completion(id, Outcome.Result(HubValue.Int64(3L))).toFrame.text)
    assert(completed.isOpen)
    assert(refused(completed, stream) == Some(UsageError.UnknownStream(stream)))
  }

  "R153 the end of an upload stream whose invocation completed first still goes out, once" in {
    val (called, invoked, _) = must(open.call(CallMode.Blocking, sum, Vector.empty, uploads = 1))
    val id = invoked.invocationId.getOrElse(sys.error("id"))
    val stream = invoked.streamIds.head
    val (completed, _) = called.receive(HubMessage.Completion(id, Outcome.NoResult).toFrame.text)
    val (ended, outputs) = must(completed.endUpload(stream, Some("cut short")))
    val end = HubMessage.Completion(InvocationId.fromStreamId(stream), Outcome.Error("cut short"))
    assert(outputs == Vector(Output.Send(end.toFrame)))
    assert(ended.endUpload(stream) == Result.fail(UsageError.UnknownStream(stream)))
    // A call that starts before the end of the stream gets no ID that the stream still has.
    val (_, early, _) = must(completed.call(CallMode.Blocking, sum, Vector.empty, uploads = 1))
    assert(!early.streamIds.contains(stream))
    assert(early.invocationId.forall(_.value != stream.value))
    val (again, next, _) = must(ended.call(CallMode.Blocking, sum, Vector.empty, uploads = 1))
    assert(again.isOpen && next.streamIds.length == 1)
  }

  "R153 a completion ends only the uploads of its own invocation" in {
    val (first, one, _) = must(open.call(CallMode.Blocking, sum, Vector.empty, uploads = 1))
    val (second, two, _) = must(first.call(CallMode.Blocking, sum, Vector.empty, uploads = 2))
    val firstId = one.invocationId.getOrElse(sys.error("id"))
    val (completed, _) =
      second.receive(HubMessage.Completion(firstId, Outcome.NoResult).toFrame.text)
    assert(refused(completed, one.streamIds.head).isDefined)
    assert(two.streamIds.length == 2)
    assert(two.streamIds.forall(stream => refused(completed, stream).isEmpty))
  }

  "R153 the upload stream of a non-blocking invocation has no completion to end it, and ends with its own end" in {
    val (called, invoked, _) = must(open.call(CallMode.NonBlocking, sum, Vector.empty, uploads = 1))
    val stream = invoked.streamIds.head
    assert(invoked.invocationId.isEmpty)
    assert(refused(called, stream).isEmpty)
    val (ended, _) = must(called.endUpload(stream))
    assert(refused(ended, stream) == Some(UsageError.UnknownStream(stream)))
  }
end UploadOwnershipTest
