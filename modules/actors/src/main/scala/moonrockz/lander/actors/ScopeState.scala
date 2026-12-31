package moonrockz.lander.actors

/** Typed startup failure for an `ActorScope`. */
enum StartError derives CanEqual:
  case ScopeClosed
  case NameInUse(name: ActorName)

/** Outcome of registering an independent cleanup callback on `ActorSetup`. */
enum RegistrationOutcome derives CanEqual:
  case Registered, AlreadyClosed

/** Encapsulated live actor registry ensuring `byName` and `members` stay in strict bijection.
  * Reservations always derive the name from `address.name`.
  */
final private[actors] class LiveRegistry[+Entry] private (
    private val members: Map[ActorAddress, Entry],
    private val byName: Map[ActorName, ActorAddress]
):
  def reserve[E >: Entry](
      address: ActorAddress,
      entry: E
  ): Either[StartError, LiveRegistry[E]] =
    address.name match
      case Some(name) if byName.contains(name) => Left(StartError.NameInUse(name))
      case Some(name) =>
        Right(new LiveRegistry(members.updated(address, entry), byName.updated(name, address)))
      case None =>
        Right(new LiveRegistry(members.updated(address, entry), byName))

  def release(address: ActorAddress): LiveRegistry[Entry] =
    val nextMembers = members - address
    val nextNames = address.name match
      case Some(name) if byName.get(name).contains(address) => byName - name
      case _ => byName
    new LiveRegistry(nextMembers, nextNames)

  def entries: Vector[Entry] = members.valuesIterator.toVector
  def size: ActorCount = ActorCount.sizeOf(members)
  def contains(address: ActorAddress): Boolean = members.contains(address)
  def ownerOf(name: ActorName): Option[ActorAddress] = byName.get(name)
  def addresses: Set[ActorAddress] = members.keySet
  def reservedNames: Map[ActorName, ActorAddress] = byName
end LiveRegistry

private[actors] object LiveRegistry:
  def empty[Entry]: LiveRegistry[Entry] = new LiveRegistry(Map.empty, Map.empty)

/** Pure lifecycle state machine of one `ActorScope`. */
private[actors] enum ScopeState[+Entry]:
  case Open(registry: LiveRegistry[Entry])
  case Closed

  def reserve[E >: Entry](
      address: ActorAddress,
      entry: E
  ): Either[StartError, ScopeState[E]] = this match
    case Closed => Left(StartError.ScopeClosed)
    case Open(registry) => registry.reserve(address, entry).map(Open(_))

  def release(address: ActorAddress): ScopeState[Entry] = this match
    case Closed => Closed
    case Open(registry) => Open(registry.release(address))

  def close: (ScopeState[Entry], Vector[Entry]) = this match
    case Closed => (Closed, Vector.empty)
    case Open(registry) => (Closed, registry.entries)
end ScopeState

private[actors] object ScopeState:
  def open[Entry]: ScopeState[Entry] = Open(LiveRegistry.empty)

/** Pure lifecycle state machine of `ActorSetup` cleanup registration and in-flight acquisitions. */
private[actors] enum SetupState[+Step, +Handle]:
  case Open(
      steps: Vector[Step],
      inFlight: Set[Handle @scala.annotation.unchecked.uncheckedVariance]
  )
  case Frozen

  def register[S >: Step, H >: Handle](step: S): (SetupState[S, H], RegistrationOutcome) =
    this match
      case Open(steps, inFlight) =>
        (Open(steps :+ step, inFlight.asInstanceOf[Set[H]]), RegistrationOutcome.Registered)
      case Frozen => (Frozen, RegistrationOutcome.AlreadyClosed)

  def beginAcquire[S >: Step, H >: Handle](handle: H): (SetupState[S, H], RegistrationOutcome) =
    this match
      case Open(steps, inFlight) =>
        (Open(steps, inFlight.asInstanceOf[Set[H]] + handle), RegistrationOutcome.Registered)
      case Frozen => (Frozen, RegistrationOutcome.AlreadyClosed)

  def endAcquire[S >: Step, H >: Handle](handle: H): SetupState[S, H] =
    this match
      case Open(steps, inFlight) => Open(steps, inFlight.asInstanceOf[Set[H]] - handle)
      case Frozen => Frozen

  /** Freeze once and return registered steps in reverse (LIFO) order plus any in-flight handles, or
    * `None` if already frozen.
    */
  def freeze: (
      SetupState[Step, Handle],
      Option[(Vector[Step], Set[Handle @scala.annotation.unchecked.uncheckedVariance])]
  ) =
    this match
      case Open(steps, inFlight) => (Frozen, Some((steps.reverse, inFlight)))
      case Frozen => (Frozen, None)
end SetupState

private[actors] object SetupState:
  def empty[Step, Handle]: SetupState[Step, Handle] = Open(Vector.empty, Set.empty)

/** Why an in-flight startup was aborted before handoff. */
private[actors] enum AbortOrigin derives CanEqual:
  case ScopeClosed, CallerCancelled

/** Publication action produced by a single authoritative lifecycle transition. */
private[actors] enum EventAction derives CanEqual:
  case EmitStarted, EmitEnded, NoEvent

/** Whether an abort request may also cancel an already-announced actor. */
private[actors] enum CancelPolicy derives CanEqual:
  case StartupOnly, Always

/** Outcome of requesting startup abort before handoff. */
private[actors] enum AbortResult derives CanEqual:
  case AbortedBeforeStart, AlreadyAnnounced, AlreadyAborted

/** Single authoritative state machine for startup handoff and `Started`/`Ended` publication. Owned
  * strictly by `Mailbox` under `EventHub -> Mailbox` lock order.
  */
private[actors] enum Announcement derives CanEqual:
  case Starting
  case Announced
  case Aborted(origin: AbortOrigin)

  /** Transition `Starting -> Announced` when the mailbox is open for handoff. */
  def commitStart: (Announcement, EventAction) = this match
    case Starting => (Announced, EventAction.EmitStarted)
    case other => (other, EventAction.NoEvent)

  /** Abort startup before handoff; once `Announced`, handoff cannot be undone. */
  def abort(origin: AbortOrigin): (Announcement, AbortResult) = this match
    case Starting => (Aborted(origin), AbortResult.AbortedBeforeStart)
    case Announced => (Announced, AbortResult.AlreadyAnnounced)
    case already @ Aborted(_) => (already, AbortResult.AlreadyAborted)

  /** Transition at terminal completion: emit `Ended` only if `Started` was committed. */
  def complete: (Announcement, EventAction) = this match
    case Announced => (Announced, EventAction.EmitEnded)
    case Starting => (Aborted(AbortOrigin.CallerCancelled), EventAction.NoEvent)
    case already @ Aborted(_) => (already, EventAction.NoEvent)
end Announcement
