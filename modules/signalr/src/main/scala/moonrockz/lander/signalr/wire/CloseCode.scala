package moonrockz.lander.signalr.wire

import kyo.*

/** A close code that a Close frame may hold (RFC 6455, section 7.4). Only `of` and the named values
  * make one, so an opcode, 1005, 1006 or another number that no frame may hold is no close code.
  */
final case class CloseCode private (value: Int) derives CanEqual

object CloseCode:
  val Normal: CloseCode = CloseCode(WebSocketWire.NormalClosure)
  val GoingAway: CloseCode = CloseCode(WebSocketWire.GoingAway)
  val ProtocolError: CloseCode = CloseCode(WebSocketWire.ProtocolError)
  val UnsupportedData: CloseCode = CloseCode(WebSocketWire.UnsupportedData)
  val InvalidPayload: CloseCode = CloseCode(WebSocketWire.InvalidPayload)
  val MessageTooBig: CloseCode = CloseCode(WebSocketWire.MessageTooBig)

  /** The code with this number, when a Close frame may hold it. */
  def of(value: Int): Maybe[CloseCode] =
    val sendable = (value >= 1000 && value <= 1003) || (value >= 1007 && value <= 1014) ||
      (value >= 3000 && value <= 4999)
    if sendable then Present(CloseCode(value)) else Absent
