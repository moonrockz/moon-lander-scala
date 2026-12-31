package moonrockz.lander.actors

import kyo.{Admission as _, *}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.testkit.must

class DirectoryLaws extends PropertyTest[Any]:
  private def stubRef(name: Option[ActorName]): ActorRef[Int] = new ActorRef[Int]:
    val address: ActorAddress = ActorAddress.next(name)
    def eventTarget(wrap: ActorEvent => Int): EventTarget = new EventTarget:
      private[actors] def offer(event: ActorEvent)(using AllowUnsafe): Admission = Admission.Closed
    def queuedCount: Int < Sync = 0
    def waitingSenders: Int < Sync = 0
    def trySend(message: Int): Admission < Sync = Admission.Closed
    def send(message: Int): Unit < (Async & Abort[ActorError]) = Abort.fail(ActorError.Closed)
    def sendTick(message: Int, admission: TimerAdmission): Unit < (Async & Abort[ActorError]) =
      Abort.fail(ActorError.Closed)
    def ask[A](build: Reply[A] => Int, wait: WaitPolicy): A < (Async & Abort[ActorError]) =
      Abort.fail(ActorError.Closed)

  private val worker = must(ActorName.parse("worker"))
  private val counter = must(ActorName.parse("counter"))
  private val pool: Vector[ActorRef[Int]] = Vector(
    stubRef(Some(worker)),
    stubRef(Some(worker)),
    stubRef(Some(worker)),
    stubRef(Some(counter)),
    stubRef(None),
    stubRef(None)
  )

  private def fromMask(mask: Int): Directory[Int] =
    pool.indices.foldLeft(Directory.empty[Int]) { (dir, i) =>
      if ((mask >> i) & 1) == 1 then dir.add(pool(i)) else dir
    }

  private val maskGen: Gen[Int] = Gen.int.map(n => math.floorMod(n, 64))
  private val tripleGen: Gen[(Int, Int, Int)] =
    for
      a <- maskGen
      b <- maskGen
      c <- maskGen
    yield (a, b, c)

  "R597 R598 R599 Directory satisfies set-algebra laws, order-independent equality, and difference distribution" -
    forAll(tripleGen) { case (ma, mb, mc) =>
      val a = fromMask(ma)
      val b = fromMask(mb)
      val c = fromMask(mc)
      val empty = Directory.empty[Int]

      // Union laws
      assert((empty + a) == a && (a + empty) == a)
      assert((a + b) == (b + a) && (a + b).hashCode == (b + a).hashCode)
      assert(((a + b) + c) == (a + (b + c)))
      assert((a + a) == a)

      // Difference laws
      assert((a - empty) == a && (a - a) == empty)
      assert(((a + b) - c) == ((a - c) + (b - c)))

      // Add & remove laws
      for ref <- pool do
        assert(a.add(ref) == (a + Directory.of(ref)))
        assert(a.add(ref).add(ref) == a.add(ref))
        assert(a.remove(ref).remove(ref) == a.remove(ref))
        assert(a.remove(ref).resolve(ref.address).isEmpty)

      // Lookup & NameConflict invariants
      val matchingWorkers = pool.indices.filter(i => ((ma >> i) & 1) == 1 && i < 3).map(pool)
      a.lookup(worker) match
        case Lookup.Missing() => assert(matchingWorkers.isEmpty)
        case Lookup.Found(ref) =>
          assert(matchingWorkers.size == 1 && matchingWorkers.head.address == ref.address)
        case Lookup.Ambiguous(conflict) =>
          assert(conflict.name == worker && conflict.refs.size >= 2)
          assert(conflict.refs.map(_.address).toSet == matchingWorkers.map(_.address).toSet)
          assert(conflict.refs.forall(_.address.name.contains(worker)))
    }

  "R600 J213-7 NameConflict.fromMatches enforces >= 2 distinct matching refs and rejects invalid inputs" in {
    assert(NameConflict.fromMatches(worker, Vector.empty).isEmpty)
    assert(NameConflict.fromMatches(worker, Vector(pool(0))).isEmpty)
    assert(NameConflict.fromMatches(worker, Vector(pool(0), pool(0))).isEmpty)
    assert(NameConflict.fromMatches(worker, Vector(pool(0), pool(3))).isEmpty)
    val valid = NameConflict.fromMatches(worker, Vector(pool(1), pool(0), pool(1), pool(4)))
    assert(
      valid.exists(c =>
        c.name == worker && c.refs.map(_.address) == Vector(pool(0).address, pool(1).address)
      )
    )
    val reversed = NameConflict.fromMatches(worker, Vector(pool(0), pool(1)))
    assert(valid == reversed && valid.hashCode == reversed.hashCode)
  }
end DirectoryLaws
