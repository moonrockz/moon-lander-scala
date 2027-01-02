package moonrockz.lander.eventing.tck

import moonrockz.eventing.EventClock
import moonrockz.eventing.memory.*

class MemoryBridgeTest extends EventingContract with SnapshotCases with StartupCases:
  def newStore = InMemoryEventStore.init(EventClock.fromKyoClock)
  def newCheckpoints = InMemoryCheckpointStore.init
