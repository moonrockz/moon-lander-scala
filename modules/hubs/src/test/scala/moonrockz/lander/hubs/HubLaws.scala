package moonrockz.lander.hubs

import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.signalr.*

/** Property-based invariants for pure `Membership` and `Target` resolution (`R118`). */
class HubLaws extends PropertyTest[Any]:

  private val genConnId: Gen[ConnectionId] =
    Gen
      .oneOf("c1", "c2", "c3", "c4", "c5", "c6")
      .map(s => ConnectionId.parse(s).getOrElse(sys.error("cid")))

  private val genUserId: Gen[UserId] =
    Gen.oneOf("u1", "u2", "u3", "u4").map(s => UserId.parse(s).getOrElse(sys.error("uid")))

  private val genGroup: Gen[GroupName] =
    Gen
      .oneOf("room1", "room2", "room3", "room4")
      .map(s => GroupName.parse(s).getOrElse(sys.error("group")))

  private val genOptUserId: Gen[Option[UserId]] =
    for
      present <- Gen.boolean
      u <- genUserId
    yield if present then Some(u) else None

  "R118 Membership disconnect removes connection from all groups and empties vacant groups" -
    forAll(genConnId, genOptUserId, Gen.list(genGroup)) { (cid, uid, rawGroups) =>
      val groups = rawGroups.take(4)
      val joined = groups.foldLeft(Membership.Empty.connect(cid, uid))(_.join(cid, _))
      assert(joined.connectionCount == 1)
      assert(joined.groupCount == groups.distinct.size)
      val after = joined.disconnect(cid)
      assert(after.connectionCount == 0)
      assert(after.groupCount == 0)
      assert(after.resolve(Target.All).isEmpty)
      groups.foreach(g => assert(after.resolve(Target.Groups(Vector(g))).isEmpty))
    }

  "R118 Membership leave is idempotent and OthersInGroup always excludes the caller" -
    forAll(genConnId, genConnId, genGroup) { (a, b, group) =>
      val m = Membership.Empty
        .connect(a, None)
        .connect(b, None)
        .join(a, group)
        .join(b, group)
      val others = m.resolve(Target.OthersInGroup(group, a))
      assert(!others.contains(a))
      if a != b then assert(others == Vector(b)) else assert(others.isEmpty)

      val leftOnce = m.leave(a, group)
      val leftTwice = leftOnce.leave(a, group)
      assert(leftOnce == leftTwice)
    }
end HubLaws
