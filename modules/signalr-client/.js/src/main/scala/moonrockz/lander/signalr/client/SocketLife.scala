package moonrockz.lander.signalr.client

/** The life of one WebSocket of the web transport, in one value. `H` is the socket of the host,
  * which the life holds while there is one to close.
  */
private[client] enum SocketLife[+H] derives CanEqual:
  /** The host has made no socket yet. */
  case Unmade

  /** The host made the socket and has not said that it is open. */
  case Opening(socket: H)

  /** The host opened the socket, and the fiber that waits for the open has not taken it. Nobody
    * owns it yet.
    */
  case Opened(socket: H)

  /** The socket is open, and the program has it. */
  case Open(socket: H)

  /** The socket ended. `code` is the close code that the host gave, and none when the transport
    * ended the socket itself.
    */
  case Ended(code: Option[EndCode])
end SocketLife

/** What happens to a WebSocket of the web transport. */
private[client] enum SocketEvent[+H] derives CanEqual:
  /** The host made the socket. */
  case Made(socket: H)

  /** The host says that the socket is open. */
  case Opened

  /** The host gives a text message. */
  case Text(text: String)

  /** The host gives a message that is not text. */
  case NotText

  /** The host reports an error. It says nothing more, and a `Closed` follows when the socket ends.
    */
  case Failed

  /** The host says that the socket ended, with the close code if it gave one. It is also what a
    * host that could make no socket says.
    */
  case Closed(code: Option[EndCode])

  /** The fiber that waited for the open takes the socket. */
  case Taken

  /** The wait for the open is over: the fiber took the socket, got a failure, or was interrupted at
    * any step. A socket that nobody took ends here.
    */
  case WaitEnded

  /** The program closes the socket. */
  case CloseAsked
end SocketEvent

/** What the transport does after a step of `SocketLife`. */
private[client] enum SocketEffect[+H] derives CanEqual:
  /** Tell the fiber that waits for the open that the socket is open. */
  case OpenSucceeded

  /** Tell the fiber that waits for the open that the socket did not open. */
  case OpenFailed

  /** Give a text to the reader. */
  case Deliver(text: String)

  /** Give the end to the reader. */
  case DeliverEnd(code: Option[EndCode])

  /** Close this socket of the host. */
  case CloseSocket(socket: H)
end SocketEffect

private[client] object SocketLife:
  import SocketEffect.*

  /** One step: the life after `event`, and what the transport does for it. Pure.
    *
    * An ended socket takes no event, and a socket that the host makes for it is closed at once. A
    * socket that is not open yet gives nothing to the reader, and an open one answers the open no
    * more.
    */
  def step[H](
      life: SocketLife[H],
      event: SocketEvent[H]
  ): (SocketLife[H], Vector[SocketEffect[H]]) =
    life match
      case Unmade =>
        event match
          case SocketEvent.Made(socket) => (Opening(socket), Vector.empty)
          case SocketEvent.Closed(code) => (Ended(code), Vector(OpenFailed))
          case SocketEvent.CloseAsked | SocketEvent.WaitEnded => (Ended(None), Vector(OpenFailed))
          case SocketEvent.Opened | SocketEvent.Text(_) | SocketEvent.NotText | SocketEvent.Failed |
              SocketEvent.Taken =>
            (life, Vector.empty)
      case Opening(socket) =>
        event match
          case SocketEvent.Opened => (Opened(socket), Vector(OpenSucceeded))
          case SocketEvent.Closed(code) => (Ended(code), Vector(OpenFailed))
          case SocketEvent.CloseAsked | SocketEvent.WaitEnded =>
            (Ended(None), Vector(CloseSocket(socket), OpenFailed))
          // A life has one socket. One more is closed and changes nothing.
          case SocketEvent.Made(other) => (life, Vector(CloseSocket(other)))
          case SocketEvent.Text(_) | SocketEvent.NotText | SocketEvent.Failed | SocketEvent.Taken =>
            (life, Vector.empty)
      case Opened(socket) =>
        event match
          case SocketEvent.Taken => (Open(socket), Vector.empty)
          // What the host gives before the fiber took the socket waits for the reader.
          case SocketEvent.Text(text) => (life, Vector(Deliver(text)))
          case SocketEvent.Closed(code) => (Ended(code), Vector(DeliverEnd(code)))
          // The wait ended and nobody took the socket: an interrupt came after the host opened it.
          case SocketEvent.NotText | SocketEvent.CloseAsked | SocketEvent.WaitEnded =>
            (Ended(None), Vector(CloseSocket(socket), DeliverEnd(None)))
          case SocketEvent.Made(other) => (life, Vector(CloseSocket(other)))
          case SocketEvent.Opened | SocketEvent.Failed => (life, Vector.empty)
      case Open(socket) =>
        event match
          case SocketEvent.Text(text) => (life, Vector(Deliver(text)))
          case SocketEvent.Closed(code) => (Ended(code), Vector(DeliverEnd(code)))
          // A script may close with no code that says "not text", so the reader gets no code.
          case SocketEvent.NotText | SocketEvent.CloseAsked =>
            (Ended(None), Vector(CloseSocket(socket), DeliverEnd(None)))
          case SocketEvent.Made(other) => (life, Vector(CloseSocket(other)))
          // The program has the socket, so the end of the wait changes nothing.
          case SocketEvent.Opened | SocketEvent.Failed | SocketEvent.Taken |
              SocketEvent.WaitEnded =>
            (life, Vector.empty)
      case Ended(_) =>
        event match
          // The host made the socket after the wait for it was given up.
          case SocketEvent.Made(socket) => (life, Vector(CloseSocket(socket)))
          case _ => (life, Vector.empty)
end SocketLife
