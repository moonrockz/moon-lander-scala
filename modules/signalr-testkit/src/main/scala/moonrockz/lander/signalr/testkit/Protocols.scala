package moonrockz.lander.signalr.testkit

import moonrockz.lander.signalr.*

/** The protocol state of a server in each state of its life. */
object Protocols:
  /** The client has not sent its handshake. */
  val awaitingHandshake: ProtocolState = ProtocolState.server()

  /** The handshake completed, and messages can go both ways. */
  val open: ProtocolState = awaitingHandshake.receive(HandshakeRequest.JsonV1.toFrame.text)._1

  /** The client sent its Close message. */
  val ended: ProtocolState = open.receive(FrameBatch.of(Messages.close).text)._1
