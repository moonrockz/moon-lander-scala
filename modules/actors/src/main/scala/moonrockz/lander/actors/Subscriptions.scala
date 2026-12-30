package moonrockz.lander.actors

/** The registry is the only owner of membership. Closed has no storage for destinations. */
private[actors] enum Subscriptions[+A]:
  case Open(entries: Vector[A])
  case Closed

  def snapshot: Vector[A] = this match
    case Open(entries) => entries
    case Closed => Vector.empty

  def attach[B >: A](entry: => B): Either[EventError, Subscriptions[B]] = this match
    case Open(entries) => Right(Open(entries :+ entry))
    case Closed => Left(EventError.Closed)

  def detach[B >: A](entry: B): Subscriptions[A] = this match
    case Open(entries) => Open(entries.filterNot(_ == entry))
    case Closed => Closed
end Subscriptions
