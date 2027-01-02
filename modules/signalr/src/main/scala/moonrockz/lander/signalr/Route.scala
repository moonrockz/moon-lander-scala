package moonrockz.lander.signalr

import moonrockz.lander.core.TimeLimit
import scala.annotation.tailrec
import scala.collection.immutable.Queue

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
  * Any client can add an entry, so the work of one request must not grow with the number of
  * entries. `order` holds the keys in the order of `add`, and `expire` looks at the front of it
  * only.
  */
final class Negotiations private (
    private val timeoutMillis: Long,
    private val entries: Map[String, Negotiations.Entry],
    private val attachedIds: Map[ConnectionId, String],
    private val order: Queue[String]
):
  import Negotiations.Entry

  /** Register a negotiated connection with the identity it was negotiated for. */
  def add(
      connection: NegotiatedConnection,
      identity: Identity,
      nowMillis: Long
  ): Negotiations =
    new Negotiations(
      timeoutMillis,
      entries.updated(
        connection.transportId,
        Entry(connection, identity, nowMillis, attached = false)
      ),
      attachedIds,
      order.enqueue(connection.transportId)
    )

  /** Attach the WebSocket of the connection whose transport `id` is given: the token of a version 1
    * connection, or the connection ID of a version 0 connection.
    */
  def attach(id: String, nowMillis: Long): (Negotiations, Lookup) =
    entries.get(id) match
      case None => (this, Lookup.NotFound)
      case Some(entry) if entry.attached => (this, Lookup.InUse)
      case Some(entry) if isExpired(entry, nowMillis) =>
        (new Negotiations(timeoutMillis, entries - id, attachedIds, order), Lookup.NotFound)
      case Some(entry) =>
        val next = new Negotiations(
          timeoutMillis,
          entries.updated(id, entry.copy(attached = true)),
          attachedIds.updated(entry.connection.connectionId, id),
          order
        )
        (next, Lookup.Found(entry.connection, entry.identity))

  /** Remove each pending connection whose timeout has passed.
    *
    * All entries have one timeout, so they expire in the order of `add`.
    */
  def expire(nowMillis: Long): Negotiations =
    @tailrec
    def loop(kept: Map[String, Entry], rest: Queue[String]): Negotiations =
      rest.dequeueOption match
        case None => new Negotiations(timeoutMillis, kept, attachedIds, rest)
        case Some((id, later)) =>
          kept.get(id) match
            case Some(entry) if entry.attached => loop(kept, later)
            case Some(entry) if isExpired(entry, nowMillis) => loop(kept - id, later)
            // `later` with the key in front again is `rest` with the key at hand, so the next call does
            // not have to walk the queue for it.
            case Some(_) =>
              new Negotiations(timeoutMillis, kept, attachedIds, later.prepended(id))
            case None => loop(kept, later)
    loop(entries, order)
  end expire

  /** Remove the attached connection whose WebSocket ended. Its token then answers `NotFound`. */
  def release(connectionId: ConnectionId): Negotiations =
    attachedIds.get(connectionId) match
      case None => this
      case Some(id) =>
        new Negotiations(timeoutMillis, entries - id, attachedIds - connectionId, order)

  /** Number of negotiated connections that have no WebSocket yet. */
  def pending: Int = entries.size - attachedIds.size

  /** Number of negotiated connections that have a WebSocket. */
  def attached: Int = attachedIds.size

  private def isExpired(entry: Entry, nowMillis: Long): Boolean =
    nowMillis - entry.addedAtMillis >= timeoutMillis

  override def toString: String = s"Negotiations(pending = $pending, attached = $attached)"
end Negotiations

object Negotiations:
  final private case class Entry(
      connection: NegotiatedConnection,
      identity: Identity,
      addedAtMillis: Long,
      attached: Boolean
  )

  /** An empty registry whose pending connections live for `timeout`. */
  def empty(timeout: TimeLimit = SignalRTimeDefaults.NegotiateTimeout): Negotiations =
    new Negotiations(timeout.millis.toLong, Map.empty, Map.empty, Queue.empty)
