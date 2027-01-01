package moonrockz.lander.actors.tck

import moonrockz.lander.actors.{Actors, ManagedWorkerPlatform}

class CoalescingAndRetryTest extends CoalescingAndRetryContract:
  def platform: ManagedWorkerPlatform = Actors
