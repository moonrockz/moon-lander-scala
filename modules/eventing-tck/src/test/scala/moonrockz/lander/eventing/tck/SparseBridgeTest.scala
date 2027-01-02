package moonrockz.lander.eventing.tck

import kyo.*
import moonrockz.eventing.*
import moonrockz.eventing.memory.*
import moonrockz.lander.testkit.must

/** The contract over a store that leaves a gap after each event. A global position only grows, so
  * no case can expect the position of an event to be its number.
  */
class SparseBridgeTest extends EventingContract:
  def newStore = InMemoryEventStore.init(EventClock.fromKyoClock).map(SparseBridgeTest.Sparse(_))
  def newCheckpoints = InMemoryCheckpointStore.init

object SparseBridgeTest:
  final private class Sparse(base: EventStore) extends EventStore:
    private def at(n: Long) = must(GlobalPosition.parse(n))
    private def out(position: GlobalPosition) = at(position.toLong * 2)
    private def rows(all: Chunk[StoredEvent[Payload]]) =
      all.map(row => row.copy(globalPosition = out(row.globalPosition)))

    export base.streamVersion
    def readStream(id: StreamId, options: ReadStreamOptions) =
      base.readStream(id, options).map(rows)
    def readAll(options: ReadAllOptions) =
      base
        .readAll(options.withAfterPosition(options.afterPosition.map(p => at(p.toLong / 2))))
        .map(rows)
    def append(
        id: StreamId,
        expected: ExpectedVersion,
        events: Chunk[ProposedEvent],
        streamType: Maybe[StreamType]
    ) =
      base
        .append(id, expected, events, streamType)
        .map(result =>
          result.copy(
            lastGlobalPosition = result.lastGlobalPosition.map(out),
            recordedEvents = rows(result.recordedEvents)
          )
        )
  end Sparse
end SparseBridgeTest
