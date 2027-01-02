package moonrockz.lander.signalr

import moonrockz.lander.core.TimeLimit
import scala.annotation.tailrec
import scala.collection.immutable.TreeMap

/** What a request asks of one hub endpoint. */
enum Route derives CanEqual:
  /** A `POST` to the negotiate URL. */
  case Negotiate(version: NegotiateVersion)

  /** Any method at the endpoint path, with the `id` query value when there is one. */
  case Connect(id: Option[String])

  /** A path that is not of the hub: the fallback, or `404`. */
  case Other

  /** The negotiate URL with a method other than `POST`. */
  case MethodNotAllowed

object Route:
  private val NegotiateSuffix = "/negotiate"

  /** Route a request against one endpoint path.
    *
    * The path is compared as the client sent it, without percent-decoding, so `/%63hat` is not
    * `/chat`, and letter case and a trailing slash are significant.
    */
  def of(endpoint: EndpointPath, request: HttpRequest): Route =
    val base = endpoint.value
    val path = request.path
    if path == base then Connect(request.queryValue("id"))
    else if path.length == base.length + NegotiateSuffix.length && path.startsWith(base) &&
      path.endsWith(NegotiateSuffix)
    then
      if request.method == HttpMethod.Post then
        Negotiate(versionOf(request.queryValue("negotiateVersion")))
      else MethodNotAllowed
    else Other

  /** Version 1 for decimal digits that are not all zero, and version 0 for anything else. */
  def versionOf(text: Option[String]): NegotiateVersion =
    text match
      case Some(digits)
          if digits.nonEmpty && digits.forall(Identifiers.isAsciiDigit) &&
            digits.exists(_ != '0') =>
        NegotiateVersion.Version1
      case _ => NegotiateVersion.Version0
end Route

/** Result of looking a transport `id` up in `Negotiations`. */
enum Lookup derives CanEqual:
  case Found(connection: NegotiatedConnection, identity: Identity)
  case NotFound
  case InUse

/** Pure registry of negotiated connections.
  *
  * A connection is pending from `add` until its WebSocket attaches or its timeout passes. A pending
  * entry at exactly `addedAt + timeout` is expired. An attached entry answers `InUse` until
  * `release` removes it. `toString` shows counts only, because the keys are connection tokens.
  *
  * Any client can add an entry, so a request must not look at each of them. `waiting` holds the
  * pending entries in the order in which they expire, and only them, so nothing of a connection
  * stays after it ended.
  */
final class Negotiations private (
    private val timeoutMillis: Long,
    private val entries: Map[String, Negotiations.Entry],
    private val attachedIds: Map[ConnectionId, String],
    private val waiting: TreeMap[Negotiations.Turn, String],
    private val nextNumber: Long
):
  import Negotiations.{Entry, Turn}

  private def copy(
      entries: Map[String, Entry],
      attachedIds: Map[ConnectionId, String] = attachedIds,
      waiting: TreeMap[Turn, String] = waiting,
      nextNumber: Long = nextNumber
  ): Negotiations =
    new Negotiations(timeoutMillis, entries, attachedIds, waiting, nextNumber)

  /** Register a negotiated connection with the identity it was negotiated for. */
  def add(
      connection: NegotiatedConnection,
      identity: Identity,
      nowMillis: Long
  ): Negotiations =
    val id = connection.transportId
    val turn = Turn(nowMillis, nextNumber)
    val others = without(id)
    others.copy(
      entries = others.entries.updated(id, Entry.Pending(connection, identity, turn)),
      waiting = others.waiting.updated(turn, id),
      nextNumber = nextNumber + 1
    )

  /** Attach the WebSocket of the connection whose transport `id` is given: the token of a version 1
    * connection, or the connection ID of a version 0 connection.
    */
  def attach(id: String, nowMillis: Long): (Negotiations, Lookup) =
    entries.get(id) match
      case None => (this, Lookup.NotFound)
      case Some(Entry.Attached(_)) => (this, Lookup.InUse)
      case Some(Entry.Pending(_, _, turn)) if isExpired(turn, nowMillis) =>
        (without(id), Lookup.NotFound)
      case Some(Entry.Pending(connection, identity, turn)) =>
        val next = copy(
          entries = entries.updated(id, Entry.Attached(connection.connectionId)),
          attachedIds = attachedIds.updated(connection.connectionId, id),
          waiting = waiting.removed(turn)
        )
        (next, Lookup.Found(connection, identity))

  /** Remove each pending connection whose timeout has passed. It looks at those and at one more. */
  @tailrec
  def expire(nowMillis: Long): Negotiations =
    waiting.headOption match
      case Some((turn, id)) if isExpired(turn, nowMillis) => without(id).expire(nowMillis)
      case _ => this

  /** Remove the attached connection whose WebSocket ended. Its token then answers `NotFound`. */
  def release(connectionId: ConnectionId): Negotiations =
    attachedIds.get(connectionId).fold(this)(without)

  /** Number of negotiated connections that have no WebSocket yet. */
  def pending: Int = waiting.size

  /** Number of negotiated connections that have a WebSocket. */
  def attached: Int = attachedIds.size

  /** The registry with nothing of the entry `id`. */
  private def without(id: String): Negotiations =
    entries.get(id) match
      case None => this
      case Some(Entry.Pending(_, _, turn)) =>
        copy(entries = entries.removed(id), waiting = waiting.removed(turn))
      case Some(Entry.Attached(connectionId)) =>
        copy(entries = entries.removed(id), attachedIds = attachedIds.removed(connectionId))

  private def isExpired(turn: Turn, nowMillis: Long): Boolean =
    nowMillis - turn.addedAtMillis >= timeoutMillis

  override def toString: String = s"Negotiations(pending = $pending, attached = $attached)"
end Negotiations

object Negotiations:
  /** The place of a pending entry among the others: all have one timeout, so the one that was added
    * first expires first. Requests can add their entries in another order than they read the clock.
    * `number` keeps two entries of one millisecond apart.
    */
  final private case class Turn(addedAtMillis: Long, number: Long)

  private object Turn:
    given Ordering[Turn] = Ordering.by(turn => (turn.addedAtMillis, turn.number))

  private enum Entry:
    case Pending(connection: NegotiatedConnection, identity: Identity, turn: Turn)
    case Attached(connectionId: ConnectionId)

  /** An empty registry whose pending connections live for `timeout`. */
  def empty(timeout: TimeLimit = SignalRTimeDefaults.NegotiateTimeout): Negotiations =
    new Negotiations(timeout.millis.toLong, Map.empty, Map.empty, TreeMap.empty, 0L)
end Negotiations
