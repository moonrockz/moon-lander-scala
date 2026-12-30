package moonrockz.lander.signalr.testkit

import kyo.*
import moonrockz.lander.signalr.*
import moonrockz.lander.testkit.must

/** Hub messages by what they mean on the wire. */
object Messages:
  /** A call that waits for an answer. */
  def invoke(id: InvocationId, target: MethodName, arguments: HubValue*): HubMessage =
    HubMessage.Invocation(Some(id), target, arguments.toVector)

  /** A call that waits for an answer and sends the items of `uploads`. */
  def invokeWithUploads(id: InvocationId, target: MethodName, uploads: StreamId*): HubMessage =
    HubMessage.Invocation(Some(id), target, Vector.empty, uploads.toVector)

  /** A call with no invocation ID, so it gets no answer. */
  def post(target: MethodName, arguments: HubValue*): HubMessage =
    HubMessage.Invocation(None, target, arguments.toVector)

  /** The start of a stream from the other side. */
  def openStream(id: InvocationId, target: MethodName, arguments: HubValue*): HubMessage =
    HubMessage.StreamInvocation(id, target, arguments.toVector)

  /** Ask the other side to stop the call or the stream `id`. */
  def cancel(id: InvocationId): HubMessage = HubMessage.CancelInvocation(id)

  /** One item of the stream `id`. */
  def item(id: InvocationId, value: HubValue): HubMessage = HubMessage.StreamItem(id, value)

  /** One item of the upload `id`. The wire has one kind of item for both directions. */
  def uploadItem(id: StreamId, value: HubValue): HubMessage = item(asInvocation(id), value)

  /** The end of a call with a result. */
  def result(id: InvocationId, value: HubValue): HubMessage =
    HubMessage.Completion(id, Outcome.Result(value))

  /** The end of a call or a stream that gives no result. */
  def done(id: InvocationId): HubMessage = HubMessage.Completion(id, Outcome.NoResult)

  /** The end of a call or a stream that failed. */
  def failed(id: InvocationId, error: String): HubMessage =
    HubMessage.Completion(id, Outcome.Error(error))

  /** The end of the upload `id`. */
  def uploadDone(id: StreamId): HubMessage = done(asInvocation(id))

  /** The end of the upload `id` with an error. */
  def uploadFailed(id: StreamId, error: String): HubMessage = failed(asInvocation(id), error)

  /** The end of the connection, for good. */
  val close: HubMessage = HubMessage.Close(None, allowReconnect = false)

  /** The end of the connection by a server that stops. The client can come back. */
  val closeForNow: HubMessage = HubMessage.Close(None, allowReconnect = true)

  private def asInvocation(id: StreamId): InvocationId = must(InvocationId.parse(id.value))
end Messages

/** Some encoded hub messages for one write to a transport, each one with its record separator. It
  * is no `HubFrame`, which holds exactly one message, and no text that a parser of a message takes.
  */
opaque type FrameBatch = String

object FrameBatch:
  /** The batch that holds each message in its own frame. */
  def of(messages: HubMessage*): FrameBatch = messages.map(_.toFrame.text).mkString

  extension (batch: FrameBatch)
    /** The text to write to a transport. */
    def text: String = batch

/** Hub messages out of the text of the wire. */
object Frames:

  /** The first message of `frame`. A frame with no hub message throws. */
  def message(frame: HubFrame)(using Frame): HubMessage =
    val (_, texts) = FrameBuffer.Empty.push(frame.text)
    texts.headOption match
      case Some(text) => must(HubMessage.parse(text))
      case None => throw new IllegalStateException(s"The frame holds no message: ${frame.text}")
