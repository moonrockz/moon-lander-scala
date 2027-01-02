package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*

/** Dispatch the commands of a pure reactor with the lineage of the event that caused them. */
object Reactions:
  def react[E, C, S](reactor: Reactor[E, C], event: StoredEvent[E])(
      dispatch: (C, EventMetadata) => Unit < S
  ): Unit < S =
    val metadata =
      EventMetadata(event.metadata.correlationId, CausationId.parse(event.eventId.value).toMaybe)
    Kyo.foreachDiscard(reactor.react(event.data))(c => dispatch(c, metadata))

  def projection[E, C](reactor: Reactor[E, C])(
      dispatch: (C, EventMetadata) => Unit < (Async & Abort[EventStoreError])
  ): ProjectionHandler[E] =
    ProjectionHandler(batch => Kyo.foreachDiscard(batch)(event => react(reactor, event)(dispatch)))
