package moonrockz.lander.hubs

import kyo.{Hub as _, *}
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.{Contracts, FrameBatch, Frames}
import moonrockz.lander.testkit.must

/** Hubs that a test needs only as a place to run one method. */
private[hubs] object Hubs:
  /** The hub `name` whose only method is `method`. */
  def single[A, R](name: HubName, method: HubMethod[A, R])(
      handler: (HubContext, A) => R < (Async & Abort[HubFailure])
  )(using Frame): Hub =
    must(Hub.bind(Contracts.serving(name, method)).on(method)(handler).flatMap(_.build))

/** The client side of a hub connection, in hub messages. */
private[lander] object Pipes:
  extension (pipe: FramePipe)
    /** Send `messages` in one chunk. */
    def send(messages: HubMessage*): Unit < Async = pipe.sendChunk(FrameBatch.of(messages*).text)

    /** Ask for the JSON protocol, and give the answer of the hub. */
    def handshake: Option[HubFrame] < Async =
      pipe.sendChunk(HandshakeRequest.JsonV1.toFrame.text).andThen(pipe.receiveFrame)

    /** The next hub message. The end of the connection is a fault of the step. */
    def message(using Frame): HubMessage < Async =
      pipe.receiveFrame.map {
        case Some(frame) => Frames.message(frame)
        case None =>
          throw new IllegalStateException("The connection ended where a hub message was expected.")
      }
  end extension

  extension (runtime: HubRuntime)
    /** A client that completed the handshake. The hub keeps `secrets` out of its texts. */
    def connected(id: ConnectionId, secrets: Vector[String] = Vector.empty): FramePipe < Async =
      runtime.connect(id, secrets = secrets).map(pipe => pipe.handshake.andThen(pipe))
end Pipes
