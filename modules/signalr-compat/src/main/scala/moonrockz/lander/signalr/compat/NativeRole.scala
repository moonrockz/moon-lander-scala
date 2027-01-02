package moonrockz.lander.signalr.compat

/** What the linked program of Scala Native does. One program has all roles, because each link takes
  * more than a minute. `word` is its first argument.
  */
enum NativeRole(val word: String) derives CanEqual:
  /** The client of a run. */
  case Client extends NativeRole("client")

  /** The server of a pair, as `HubProgram` of the JVM. */
  case Hub extends NativeRole("hub")

  /** The server of a signal run, as `SignalHubProgram` of the JVM. */
  case SignalHub extends NativeRole("signal-hub")

  /** The self-check of the network backend (`R613`, `R670`). */
  case BackendCheck extends NativeRole("backend-check")

object NativeRole:
  /** The role with this word. */
  def named(word: String): Option[NativeRole] = NativeRole.values.find(_.word == word)
