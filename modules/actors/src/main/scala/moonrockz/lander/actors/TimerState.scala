package moonrockz.lander.actors

/** Only a live task can enqueue. A completed task keeps the key while its ticks are queued. */
private[actors] enum TimerState:
  case Running(stop: () => Unit, backlog: Option[MessageCount])
  case Retained(backlogSize: MessageCount)
  case Inactive

  def queued: Option[MessageCount] = this match
    case Running(_, backlog) => backlog
    case Retained(count) => Some(count)
    case Inactive => None
  def completed: TimerState = this match
    case Running(_, backlog) => backlog.fold[TimerState](Inactive)(Retained(_))
    case _ => this
  def admitted: TimerState = this match
    case Running(stop, _) =>
      Running(
        stop,
        Some(MessageCount.of(queued.fold(0)(_.value) + 1).getOrElse(sys.error("mailbox overflow")))
      )
    case _ => this
  def taken: TimerState =
    val remaining = queued.flatMap(n => MessageCount.of(n.value - 1).toMaybe.toOption)
    this match
      case Running(stop, _) => Running(stop, remaining)
      case Retained(_) => remaining.fold[TimerState](Inactive)(Retained(_))
      case Inactive => Inactive
end TimerState
