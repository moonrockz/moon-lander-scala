package moonrockz.lander.hosting

/** The life of one hold on the signals of this process. It only goes forward. `H` is what gives the
  * signals back to their owner from before.
  */
private[hosting] enum SignalHold[+H]:
  /** The next signal asks for a stop. */
  case Listening(replaced: H)

  /** A stop was asked for, and the next signal ends the process at once. */
  case Stopping(replaced: H)

  /** The signals went back. One that comes late does nothing. */
  case Released

/** What the holder does for one signal. */
private[hosting] enum SignalAction derives CanEqual:
  case RequestStop, EndProcess, Ignore

private[hosting] object SignalHold:
  /** One signal: the hold after it, and what the holder does for it. */
  def signal[H](hold: SignalHold[H]): (SignalHold[H], SignalAction) =
    hold match
      case Listening(replaced) => (Stopping(replaced), SignalAction.RequestStop)
      case Stopping(_) => (hold, SignalAction.EndProcess)
      case Released => (hold, SignalAction.Ignore)

  /** The same hold with more to give back. A signal can come before a holder has all of it. */
  def add[H](hold: SignalHold[List[H]], replaced: H): SignalHold[List[H]] =
    hold match
      case Listening(before) => Listening(replaced :: before)
      case Stopping(before) => Stopping(replaced :: before)
      case Released => Released

  /** What the holder must give back: nothing for a hold that was released before. */
  def held[H](hold: SignalHold[H]): Option[H] =
    hold match
      case Listening(replaced) => Some(replaced)
      case Stopping(replaced) => Some(replaced)
      case Released => None
end SignalHold
