package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*

/** What a decider actor remembers of its stream: the state after `version`, and the version of the
  * last snapshot that it read or saved.
  */
final private[eventing] case class DeciderMemory[S](
    state: S,
    version: Maybe[StreamVersion],
    snapshot: Maybe[StreamVersion]
):
  def expected: ExpectedVersion =
    version.fold[ExpectedVersion](ExpectedVersion.NoStream)(ExpectedVersion.Exact(_))

  def evolve[E](decider: Decider[?, S, E, ?], rows: Chunk[StoredEvent[E]]): DeciderMemory[S] =
    copy(
      state = decider.foldFrom(state, rows.map(_.data)),
      version = Maybe.fromOption(rows.lastOption).map(_.streamVersion).orElse(version)
    )

private[eventing] object DeciderMemory:
  def empty[S](initial: S): DeciderMemory[S] = DeciderMemory(initial, Absent, Absent)

  /** Start from a snapshot only when the stream has the event that the snapshot names. A snapshot
    * after the end of its stream has a state that no event made.
    */
  def restored[S](
      state: S,
      snapshot: StreamVersion,
      end: Maybe[StreamVersion]
  ): Maybe[DeciderMemory[S]] =
    if end.exists(_.toLong >= snapshot.toLong) then
      Present(DeciderMemory(state, Present(snapshot), Present(snapshot)))
    else Absent

/** What the actor does after one message. An ended actor has no memory that can be used again. */
private[eventing] enum DeciderTurn[S]:
  case Warm(memory: DeciderMemory[S])
  case Ended(result: Result[EventStoreError, S])

private[eventing] object DeciderTurn:
  def afterCommit[S](
      memory: DeciderMemory[S],
      decider: Decider[?, S, ?, ?],
      behavior: TerminalBehavior
  ): DeciderTurn[S] = behavior match
    case TerminalBehavior.StopAfterReply if decider.isTerminal(memory.state) =>
      Ended(Result.succeed(memory.state))
    case TerminalBehavior.StopAfterReply | TerminalBehavior.KeepAlive => Warm(memory)
