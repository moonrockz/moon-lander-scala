package moonrockz.lander.eventing

import kyo.*
import moonrockz.eventing.*
import moonrockz.lander.actors.Destination

object ActorReactions:
  /** Send each command of `reactor` to an actor, in the order of the events and of the emissions. A
    * delivery that fails ends the batch with a storage error, so its checkpoint does not move and
    * the batch runs again.
    */
  def projection[E, C, M](
      reactor: Reactor[E, C],
      destination: Destination[M]
  )(message: (C, EventMetadata) => M): ProjectionHandler[E] =
    Reactions.projection(reactor) { (command, metadata) =>
      Abort.run(destination.send(message(command, metadata))).map {
        case Result.Success(_) => ()
        // The text of the cause can hold a secret.
        case _ => Abort.fail(EventStoreError.StorageError("reactor target failed"))
      }
    }
end ActorReactions
