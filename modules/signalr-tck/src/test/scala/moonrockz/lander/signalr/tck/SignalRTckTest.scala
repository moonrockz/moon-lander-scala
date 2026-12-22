package moonrockz.lander.signalr.tck

/** Runs the reusable SignalR protocol black-box TCK against `moon-lander-signalr` on JVM, Scala.js,
  * and Scala Native.
  */
class BuiltInSignalRProtocolTckTest extends SignalRProtocolContract:
  override val driver: SignalRProtocolDriver = new SignalRProtocolDriver {}

/** Runs the reusable SignalR hub black-box TCK against `moon-lander-hubs` on JVM, Scala.js, and
  * Scala Native.
  */
class BuiltInSignalRHubTckTest extends SignalRHubContract:
  override val driver: SignalRHubDriver = new SignalRHubDriver {}

/** Runs the network contract over the in-memory network on JVM, Scala.js, and Scala Native. */
class MemorySignalRNetworkTckTest extends SignalRNetworkContract:
  override val fixture: NetworkFixture = MemoryNetwork

class MemorySignalRServerTckTest extends SignalRServerContract

class MemorySignalRAuthTckTest extends SignalRAuthContract

class MemorySignalRClientTckTest extends SignalRClientContract
