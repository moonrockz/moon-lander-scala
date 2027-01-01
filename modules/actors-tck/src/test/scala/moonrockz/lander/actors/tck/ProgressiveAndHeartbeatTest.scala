package moonrockz.lander.actors.tck

import moonrockz.lander.actors.{Actors, ManagedWorkerPlatform}

class ProgressiveAndHeartbeatTest extends ProgressiveAndHeartbeatContract:
  def platform: ManagedWorkerPlatform = Actors
