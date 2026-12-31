package consumer

import kyo.test.*
import moonrockz.lander.actors.*

/** Verify public compile-time boundaries from a package outside `moonrockz.lander.actors`. */
class ActorDirectoryConsumerBoundaryTest extends Test[Any]:
  "R590 R591 R593 R598 R600 R602 consumer package enforces protocol, constructor, and operator boundaries" in {
    import scala.compiletime.testing.typeChecks
    assert(typeChecks("""
      import moonrockz.lander.actors.*
      def ok(a: Directory[Int], b: Directory[Int], r: ActorRef[Int], n: ActorName): Lookup[Int] =
        ((a + b).add(r).remove(r) - Directory.of(r)).lookup(n)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def wrongProtocol(dir: Directory[Int], n: ActorName): ActorRef[String] =
        dir.lookup(n) match
          case Lookup.Found(ref) => ref
          case _ => ???
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def crossUnion(a: Directory[Int], b: Directory[String]): Directory[Any] = a + b
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def crossDiff(a: Directory[Int], b: Directory[String]): Directory[Int] = a - b
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def heterogeneousAdd(a: Directory[Int], r: ActorRef[Int]): Directory[Int] = a + r
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val bypassed: ActorName = "counter"
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val forged = new ActorAddress
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def forgedConflict(name: ActorName): NameConflict[Int] = new NameConflict[Int](name, Vector.empty)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val bad = InvalidActorName("worker", NameRule.Empty)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val bad = InvalidCodePoint(65)
    """))
  }
end ActorDirectoryConsumerBoundaryTest
