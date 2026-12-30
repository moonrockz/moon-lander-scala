package moonrockz.lander.hubs

import kyo.{AllowUnsafe, Fiber}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.signalr.*
import moonrockz.lander.signalr.testkit.Names

/** Laws of the pure hub session state (`R533`): the close releases exactly what the session holds,
  * and a closing session never holds anything again.
  */
class SessionPhaseLaws extends PropertyTest[Any]:

  private enum Step derives CanEqual:
    case Accept(index: Int)
    case End(index: Int)
    case Expect(index: Int)
    case Settle(index: Int)

  private val slots = 4
  private val genIndex: Gen[Int] = Gen.oneOf(0, 1, 2, 3)
  private val genStep: Gen[Step] =
    for
      kind <- genIndex
      index <- genIndex
    yield kind match
      case 0 => Step.Accept(index)
      case 1 => Step.End(index)
      case 2 => Step.Expect(index)
      case _ => Step.Settle(index)

  private def promise[A]: Fiber.Promise[A, Any] =
    import AllowUnsafe.embrace.danger
    Fiber.Promise.Unsafe.init[A, Any]().safe

  private val ids =
    Vector.tabulate(slots)(i => Names.invocation(i.toString))
  private val target = Names.method("m")
  private val calls = ids.map(id =>
    new OpenCall(
      Call(Some(id), CallKind.Single, target, Vector.empty, Vector.empty, Headers.Empty),
      promise,
      Map.empty
    )
  )
  private val replies: Vector[ClientReply] = ids.map(_ => promise)

  private def run(phase: SessionPhase, step: Step): SessionPhase =
    step match
      case Step.Accept(i) => phase.accept(calls(i))._1
      case Step.End(i) => phase.end(calls(i))
      case Step.Expect(i) => phase.expect(ids(i), replies(i))._1
      case Step.Settle(i) => phase.settle(ids(i))._1

  /** The same steps on plain sets of indexes. */
  private def model(state: (Set[Int], Set[Int]), step: Step): (Set[Int], Set[Int]) =
    val (open, expected) = state
    step match
      case Step.Accept(i) => (open + i, expected)
      case Step.End(i) => (open - i, expected)
      case Step.Expect(i) => (open, expected + i)
      case Step.Settle(i) => (open, expected - i)

  "R533 a close gives back each open call and each awaited reply once" -
    forAll(Gen.list(genStep)) { steps =>
      val before = steps.foldLeft(SessionPhase.Initial)(run)
      val (open, expected) = steps.foldLeft((Set.empty[Int], Set.empty[Int]))(model)
      assert(before.openCalls == open.size)
      ids.indices.foreach(i =>
        assert(before.callOf(ids(i)).map(calls.indexOf(_)) == Option.when(open(i))(i))
      )
      val (closing, held) = before.close
      assert(held.calls.map(calls.indexOf(_)).sorted == open.toVector.sorted)
      assert(held.replies.map(replies.indexOf(_)).sorted == expected.toVector.sorted)
      val (_, again) = closing.close
      assert(again.calls.isEmpty && again.replies.isEmpty)
    }

  "R533 a closing session refuses each call and each reply, whatever steps follow" -
    forAll(Gen.list(genStep), genIndex) { (steps, index) =>
      val after = steps.foldLeft(SessionPhase.Initial.close._1)(run)
      assert(after.openCalls == 0)
      assert(!after.accept(calls(index))._2)
      assert(!after.expect(ids(index), replies(index))._2)
      assert(after.settle(ids(index))._2.isEmpty)
      assert(after.callOf(ids(index)).isEmpty)
    }
end SessionPhaseLaws
