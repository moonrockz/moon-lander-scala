package moonrockz.lander.hubs

import moonrockz.lander.signalr.*

/** Plain inspectable value describing which connections receive a hub-to-client call. */
enum Target derives CanEqual:
  case All
  case Caller(connectionId: ConnectionId)
  case Others(callerId: ConnectionId)
  case Connections(connectionIds: Vector[ConnectionId])
  case AllExcept(excludedIds: Vector[ConnectionId])
  case Groups(groupNames: Vector[GroupName])
  case GroupExcept(groupName: GroupName, excludedIds: Vector[ConnectionId])
  case OthersInGroup(groupName: GroupName, callerId: ConnectionId)
  case Users(userIds: Vector[UserId])

/** Pure, immutable index of open hub connections, their user IDs, and their groups.
  *
  * A group exists only while it has at least one member. Disconnecting a connection removes it from
  * every group automatically.
  */
final case class Membership private (
    private val connections: Map[ConnectionId, Membership.Entry],
    private val groups: Map[GroupName, Vector[ConnectionId]],
    private val users: Map[UserId, Vector[ConnectionId]]
) derives CanEqual:
  import Membership.*

  /** Register an open connection with optional authenticated `userId`. */
  def connect(id: ConnectionId, userId: Option[UserId] = None): Membership =
    val clean = disconnect(id)
    val nextUsers = userId match
      case Some(u) => addMember(clean.users, u, id)
      case None => clean.users
    Membership(
      connections = clean.connections.updated(id, Entry(userId, Set.empty)),
      groups = clean.groups,
      users = nextUsers
    )

  /** Remove a connection and leave all groups it belonged to. */
  def disconnect(id: ConnectionId): Membership =
    connections.get(id) match
      case None => this
      case Some(entry) =>
        val nextGroups = entry.groups.foldLeft(groups)((acc, g) => removeMember(acc, g, id))
        val nextUsers = entry.userId match
          case Some(u) => removeMember(users, u, id)
          case None => users
        Membership(connections - id, nextGroups, nextUsers)

  /** Add an open connection to `group`. Unknown connections are ignored. */
  def join(id: ConnectionId, group: GroupName): Membership =
    connections.get(id) match
      case None => this
      case Some(entry) =>
        if entry.groups.contains(group) then this
        else
          Membership(
            connections = connections.updated(id, entry.copy(groups = entry.groups + group)),
            groups = addMember(groups, group, id),
            users = users
          )

  /** Remove a connection from `group`. Leaving an unjoined group is a no-op. */
  def leave(id: ConnectionId, group: GroupName): Membership =
    connections.get(id) match
      case None => this
      case Some(entry) =>
        if !entry.groups.contains(group) then this
        else
          Membership(
            connections = connections.updated(id, entry.copy(groups = entry.groups - group)),
            groups = removeMember(groups, group, id),
            users = users
          )

  /** Number of currently open connections. */
  def connectionCount: Int = connections.size

  /** Number of currently non-empty groups. */
  def groupCount: Int = groups.size

  /** Groups currently joined by `id`. */
  def groupsOf(id: ConnectionId): Set[GroupName] =
    connections.get(id).map(_.groups).getOrElse(Set.empty)

  /** Resolve `target` to distinct open connection IDs. */
  def resolve(target: Target): Vector[ConnectionId] =
    def allIds: Vector[ConnectionId] = connections.keys.toVector
    def inGroup(g: GroupName): Vector[ConnectionId] = groups.getOrElse(g, Vector.empty)

    target match
      case Target.All => allIds
      case Target.Caller(id) => if connections.contains(id) then Vector(id) else Vector.empty
      case Target.Others(caller) => allIds.filterNot(_ == caller)
      case Target.Connections(ids) => distinct(ids.filter(connections.contains))
      case Target.AllExcept(excluded) =>
        val ex = excluded.toSet
        allIds.filterNot(ex.contains)
      case Target.Groups(gs) => distinct(gs.flatMap(inGroup))
      case Target.GroupExcept(g, excluded) =>
        val ex = excluded.toSet
        inGroup(g).filterNot(ex.contains)
      case Target.OthersInGroup(g, caller) =>
        inGroup(g).filterNot(_ == caller)
      case Target.Users(us) =>
        distinct(us.flatMap(u => users.getOrElse(u, Vector.empty)))
    end match
  end resolve
end Membership

object Membership:
  final private[hubs] case class Entry(userId: Option[UserId], groups: Set[GroupName])
      derives CanEqual

  /** Empty membership with no connections or groups. */
  val Empty: Membership = Membership(Map.empty, Map.empty, Map.empty)

  private def addMember[K](
      map: Map[K, Vector[ConnectionId]],
      key: K,
      id: ConnectionId
  ): Map[K, Vector[ConnectionId]] =
    val existing = map.getOrElse(key, Vector.empty)
    if existing.contains(id) then map else map.updated(key, existing :+ id)

  private def removeMember[K](
      map: Map[K, Vector[ConnectionId]],
      key: K,
      id: ConnectionId
  ): Map[K, Vector[ConnectionId]] =
    map.get(key) match
      case None => map
      case Some(existing) =>
        val filtered = existing.filterNot(_ == id)
        if filtered.isEmpty then map - key else map.updated(key, filtered)

  private def distinct(ids: Vector[ConnectionId]): Vector[ConnectionId] =
    val seen = scala.collection.mutable.HashSet.empty[ConnectionId]
    val out = Vector.newBuilder[ConnectionId]
    ids.foreach { id =>
      if seen.add(id) then out += id
    }
    out.result()
end Membership
