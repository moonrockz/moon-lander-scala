package moonrockz.lander.auth

import kyo.Result
import scala.collection.mutable

/** How far down the resource hierarchy a `Grant` applies. Defaults to `Exact`. */
enum Extent derives CanEqual:
  case Exact, Subtree

/** A trusted assignment for a specific actor.
  *
  * `grantor` records delegation provenance for audit evidence and never transfers the grantor's own
  * permissions to `actor`.
  */
final case class Grant(
    id: GrantId,
    actor: Principal,
    resource: Resource,
    entitlement: Entitlement,
    extent: Extent = Extent.Exact,
    grantor: Option[Principal] = None,
    requires: Option[Requirement] = None
) derives CanEqual

/** Atomic validation failure returned when constructing a `Policy`. */
enum PolicyError derives CanEqual:
  case UnknownEntitlement
  case EntitlementCycle
  case DuplicateResource
  case UnknownResource
  case CrossTenant
  case ResourceCycle
  case DuplicateGrant
  case WrongIssuer

/** An immutable, validated authorization policy snapshot.
  *
  * Edges point from each requested entitlement back toward stronger entitlements that imply it, and
  * from each child resource to its optional same-tenant parent. Its `toString` exposes only the
  * revision so grants, principals, and mappings cannot leak into logs.
  */
final class Policy private[auth] (
    val profile: Profile,
    val revision: Revision,
    private val stronger: Map[Entitlement, Vector[Entitlement]],
    private val parents: Map[Resource, Option[Resource]],
    private val grantsByActor: Map[Principal, Vector[Grant]],
    private val groupsByRole: Map[Role, Set[Group]]
):
  private[auth] def hasEntitlement(entitlement: Entitlement): Boolean =
    stronger.contains(entitlement)

  private[auth] def hasResource(resource: Resource): Boolean =
    parents.contains(resource)

  private[auth] def grantsFor(actor: Principal): Vector[Grant] =
    grantsByActor.getOrElse(actor, Vector.empty)

  private[auth] def satisfies(access: Access, fact: Requirement): Boolean =
    if access.hasFact(fact) then true
    else
      fact match
        case Requirement.HasRole(role) =>
          groupsByRole.get(role) match
            case Some(groups) => groups.exists(g => access.hasFact(Requirement.InGroup(g)))
            case None => false
        case _ => false

  /** Iterative BFS over the validated DAG collecting `wanted` and every entitlement that implies
    * it.
    */
  private[auth] def covering(wanted: Entitlement): Set[Entitlement] =
    val seen = mutable.HashSet[Entitlement](wanted)
    val queue = mutable.ArrayBuffer[Entitlement](wanted)
    var index = 0
    while index < queue.length do
      val current = queue(index)
      val impliedBy = stronger(current)
      var j = 0
      while j < impliedBy.length do
        val next = impliedBy(j)
        if seen.add(next) then queue += next
        j += 1
      index += 1
    seen.toSet

  /** Iterative walk up the validated parent chain collecting strict ancestors of `resource`. */
  private[auth] def ancestorsOf(resource: Resource): Set[Resource] =
    val out = Set.newBuilder[Resource]
    var cursor = parents.getOrElse(resource, None)
    while cursor.isDefined do
      val parent = cursor.get
      out += parent
      cursor = parents.getOrElse(parent, None)
    out.result()

  override def toString: String = s"Policy(${revision.value})"
end Policy

object Policy:
  given CanEqual[Policy, Policy] = CanEqual.derived

  /** Build a validated immutable policy snapshot atomically.
    *
    *   - `implications`: each `(a, b)` states that `a` implies `b`.
    *   - `resources`: each `(child, parent)` declares a resource and its optional same-tenant
    *     parent. Duplicate `child` definitions fail with `DuplicateResource` even if the parent is
    *     unchanged.
    *   - `grants`: validated against `profile.issuer`, declared `resources`, declared
    *     `entitlements`, and unique `GrantId`s; sorted per actor by `GrantId` UTF-16 lexicographic
    *     order.
    *   - `groupRoles`: each `(group, role)` enables `role` when `group` is verified under this
    *     profile.
    */
  def create(
      profile: Profile,
      revision: Revision,
      entitlements: Seq[Entitlement],
      resources: Seq[(Resource, Option[Resource])],
      implications: Seq[(Entitlement, Entitlement)] = Seq.empty,
      grants: Seq[Grant] = Seq.empty,
      groupRoles: Seq[(Group, Role)] = Seq.empty
  ): Result[PolicyError, Policy] =
    for
      stronger <- buildStronger(entitlements, implications)
      parents <- buildParents(resources)
      grantsByActor <- buildGrants(profile, stronger, parents, grants)
    yield
      val groupsByRole = buildGroupRoles(groupRoles)
      new Policy(profile, revision, stronger, parents, grantsByActor, groupsByRole)

  private def buildStronger(
      entitlements: Seq[Entitlement],
      implications: Seq[(Entitlement, Entitlement)]
  ): Result[PolicyError, Map[Entitlement, Vector[Entitlement]]] =
    val adjacency = mutable.HashMap.empty[Entitlement, mutable.LinkedHashSet[Entitlement]]
    entitlements.foreach(e => adjacency.getOrElseUpdate(e, mutable.LinkedHashSet.empty))

    var unknown = false
    val iter = implications.iterator
    while iter.hasNext && !unknown do
      val (a, b) = iter.next()
      if !adjacency.contains(a) || !adjacency.contains(b) then unknown = true
      else
        val _ = adjacency(b).add(a)

    if unknown then Result.fail(PolicyError.UnknownEntitlement)
    else
      val frozen = adjacency.iterator.map((k, v) => k -> v.toVector).toMap
      if acyclic(frozen) then Result.succeed(frozen)
      else Result.fail(PolicyError.EntitlementCycle)
  end buildStronger

  private def buildParents(
      resources: Seq[(Resource, Option[Resource])]
  ): Result[PolicyError, Map[Resource, Option[Resource]]] =
    // Pass 1: register every declared resource and reject duplicates before validating parent links.
    val parents = mutable.HashMap.empty[Resource, Option[Resource]]
    var duplicate = false
    val iter1 = resources.iterator
    while iter1.hasNext && !duplicate do
      val (child, parent) = iter1.next()
      if parents.contains(child) then duplicate = true
      else parents.update(child, parent)

    if duplicate then Result.fail(PolicyError.DuplicateResource)
    else
      // Pass 2: iterate input order so CrossTenant vs UnknownResource precedence is deterministic.
      val links = mutable.HashMap.empty[Resource, Vector[Resource]]
      var failure: Option[PolicyError] = None
      val iter2 = resources.iterator
      while iter2.hasNext && failure.isEmpty do
        val (child, parentOpt) = iter2.next()
        parentOpt match
          case None => links.update(child, Vector.empty)
          case Some(parent) =>
            if child.tenant != parent.tenant then failure = Some(PolicyError.CrossTenant)
            else if !parents.contains(parent) then failure = Some(PolicyError.UnknownResource)
            else links.update(child, Vector(parent))

      failure match
        case Some(err) => Result.fail(err)
        case None =>
          if acyclic(links.toMap) then Result.succeed(parents.toMap)
          else Result.fail(PolicyError.ResourceCycle)
    end if
  end buildParents

  private def buildGrants(
      profile: Profile,
      stronger: Map[Entitlement, Vector[Entitlement]],
      parents: Map[Resource, Option[Resource]],
      grants: Seq[Grant]
  ): Result[PolicyError, Map[Principal, Vector[Grant]]] =
    val seenIds = mutable.HashSet.empty[GrantId]
    val byActor = mutable.HashMap.empty[Principal, mutable.ArrayBuffer[Grant]]
    var failure: Option[PolicyError] = None
    val iter = grants.iterator
    while iter.hasNext && failure.isEmpty do
      val g = iter.next()
      if g.actor.issuer != profile.issuer then failure = Some(PolicyError.WrongIssuer)
      else if !parents.contains(g.resource) then failure = Some(PolicyError.UnknownResource)
      else if !stronger.contains(g.entitlement) then failure = Some(PolicyError.UnknownEntitlement)
      else if !seenIds.add(g.id) then failure = Some(PolicyError.DuplicateGrant)
      else byActor.getOrElseUpdate(g.actor, mutable.ArrayBuffer.empty) += g

    failure match
      case Some(err) => Result.fail(err)
      case None =>
        // Deterministic UTF-16 GrantId ordering when multiple assignments cover a request.
        val sorted = byActor.iterator.map { (actor, entries) =>
          actor -> entries.sortWith((a, b) => a.id.value.compareTo(b.id.value) < 0).toVector
        }.toMap
        Result.succeed(sorted)
  end buildGrants

  private def buildGroupRoles(groupRoles: Seq[(Group, Role)]): Map[Role, Set[Group]] =
    val byRole = mutable.HashMap.empty[Role, mutable.HashSet[Group]]
    groupRoles.foreach { (group, role) =>
      val _ = byRole.getOrElseUpdate(role, mutable.HashSet.empty).add(group)
    }
    byRole.iterator.map((role, groups) => role -> groups.toSet).toMap

  /** Iterative Kahn's topological sort; stack-safe for arbitrarily deep graphs on JVM, JS, Native.
    */
  private def acyclic[T](edges: Map[T, Vector[T]]): Boolean =
    val inDegree = mutable.HashMap.empty[T, Int]
    edges.keysIterator.foreach(node => inDegree.update(node, 0))
    edges.valuesIterator.foreach { targets =>
      var j = 0
      while j < targets.length do
        val target = targets(j)
        inDegree.update(target, inDegree(target) + 1)
        j += 1
    }
    val ready = mutable.ArrayBuffer.empty[T]
    inDegree.foreach { (node, deg) =>
      if deg == 0 then ready += node
    }
    var visited = 0
    while visited < ready.length do
      val targets = edges(ready(visited))
      var j = 0
      while j < targets.length do
        val next = targets(j)
        val remaining = inDegree(next) - 1
        inDegree.update(next, remaining)
        if remaining == 0 then ready += next
        j += 1
      visited += 1
    visited == inDegree.size
  end acyclic
end Policy
