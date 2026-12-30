package moonrockz.lander.signalr.client

/** The life of one WebSocket of the web transport, in one value. */
private[client] enum SocketLife derives CanEqual:
  /** The host has not said that the socket is open. */
  case Opening

  /** The socket is open. */
  case Open

  /** The socket ended. `code` is the close code that the host gave, and none when the transport
    * ended the socket itself.
    */
  case Ended(code: Option[Int])

/** What happens to a WebSocket of the web transport. */
private[client] enum SocketEvent derives CanEqual:
  /** The host says that the socket is open. */
  case Opened

  /** The host gives a text message. */
  case Text(text: String)

  /** The host gives a message that is not text. */
  case NotText

  /** The host reports an error. It says nothing more, and a `Closed` follows when the socket ends.
    */
  case Failed

  /** The host says that the socket ended, with the close code if it gave one. */
  case Closed(code: Option[Int])

  /** The program closes the socket. */
  case CloseAsked

  /** The wait for the open is over: it got its answer, or it was interrupted. */
  case OpenWaitEnded
end SocketEvent

/** What the transport does after a step of `SocketLife`. */
private[client] enum SocketEffect derives CanEqual:
  /** Tell the fiber that waits for the open that the socket is open. */
  case OpenSucceeded

  /** Tell the fiber that waits for the open that the socket did not open. */
  case OpenFailed

  /** Give a text to the reader. */
  case Deliver(text: String)

  /** Give the end to the reader. */
  case DeliverEnd(code: Option[Int])

  /** Close the socket of the host. */
  case CloseSocket
end SocketEffect

private[client] object SocketLife:
  import SocketEffect.*

  /** One step: the life after `event`, and what the transport does for it. Pure.
    *
    * An ended socket takes no event. A socket that is not open yet gives nothing to the reader, and
    * an open one answers the open no more.
    */
  def step(life: SocketLife, event: SocketEvent): (SocketLife, Vector[SocketEffect]) =
    life match
      case Opening =>
        event match
          case SocketEvent.Opened => (Open, Vector(OpenSucceeded))
          case SocketEvent.Closed(code) => (Ended(code), Vector(OpenFailed))
          case SocketEvent.CloseAsked | SocketEvent.OpenWaitEnded =>
            (Ended(None), Vector(CloseSocket, OpenFailed))
          case SocketEvent.Text(_) | SocketEvent.NotText | SocketEvent.Failed =>
            (life, Vector.empty)
      case Open =>
        event match
          case SocketEvent.Text(text) => (Open, Vector(Deliver(text)))
          case SocketEvent.Closed(code) => (Ended(code), Vector(DeliverEnd(code)))
          // A script may close with no code that says "not text", so the reader gets no code.
          case SocketEvent.NotText | SocketEvent.CloseAsked =>
            (Ended(None), Vector(CloseSocket, DeliverEnd(None)))
          case SocketEvent.Opened | SocketEvent.Failed | SocketEvent.OpenWaitEnded =>
            (life, Vector.empty)
      case Ended(_) => (life, Vector.empty)
end SocketLife
