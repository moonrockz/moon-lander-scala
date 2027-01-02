package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*

/** What a decider decides for one command, with no store and no effect. */
final case class Decision[S, E](before: S, after: S, events: Chunk[E], terminal: Boolean)

object Decision:
  def step[C, S, E, R](
      decider: Decider[C, S, E, R],
      state: S,
      command: C
  ): Result[R, Decision[S, E]] =
    decider.decide(command, state).map { events =>
      val after = decider.foldFrom(state, events)
      Decision(state, after, events, decider.isTerminal(after))
    }
