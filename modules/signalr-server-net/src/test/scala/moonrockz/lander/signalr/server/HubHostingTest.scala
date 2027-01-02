package moonrockz.lander.signalr.server

import scala.scalanative.meta.LinktimeInfo

/** The hosted hub server on Scala Native. */
class HubHostingTest extends HubHostingContract:
  if LinktimeInfo.isLinux then overTheNetwork()
