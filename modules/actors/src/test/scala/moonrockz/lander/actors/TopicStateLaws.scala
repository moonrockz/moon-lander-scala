package moonrockz.lander.actors

import kyo.test.*
import kyo.test.prop.*

class TopicStateLaws extends PropertyTest[Any]:
  private enum Op:
    case Attach(label: Int)
    case Remove(slot: Int)
    case Snapshot
    case Close

  private enum TopicOracle derives CanEqual:
    case Open(entries: Vector[(SubscriptionId, Int)])
    case Closed

  private val opGen: Gen[Op] = Gen.int.map { n =>
    math.floorMod(n, 7) match
      case 0 | 1 | 2 => Op.Attach(math.floorMod(n / 7, 16))
      case 3 | 4 => Op.Remove(math.floorMod(n / 7, 12))
      case 5 => Op.Snapshot
      case _ => Op.Close
  }

  "R607 J214-5 J214-8 TopicState preserves subscription order, idempotent removal, hook returns, and closed emptiness" -
    forAll(Gen.list(opGen)) { ops =>
      var state: TopicState[Int] = TopicState.empty[Int]
      var oracle: TopicOracle = TopicOracle.Open(Vector.empty)
      var history = Vector.empty[SubscriptionId]
      val noop: () => Unit = () => ()

      for op <- ops do
        op match
          case Op.Attach(label) =>
            val id = SubscriptionId.next()
            val result = state.attach(TopicEntry(id, label, noop))
            oracle match
              case TopicOracle.Closed =>
                assert(result == Left(TopicError.TopicClosed))
              case TopicOracle.Open(entries) =>
                result match
                  case Right(next) =>
                    state = next
                    oracle = TopicOracle.Open(entries :+ (id -> label))
                    history = history :+ id
                  case Left(err) => fail(s"unexpected attach failure: $err")
          case Op.Remove(slot) =>
            if history.nonEmpty then
              val victim = history(math.floorMod(slot, history.size))
              val (next, hook) = state.remove(victim)
              oracle match
                case TopicOracle.Closed =>
                  assert(hook.isEmpty)
                case TopicOracle.Open(entries) =>
                  val wasPresent = entries.exists(_._1 == victim)
                  assert(hook.isDefined == wasPresent)
                  oracle = TopicOracle.Open(entries.filterNot(_._1 == victim))
              state = next
          case Op.Snapshot =>
            val snap = state.snapshot
            oracle match
              case TopicOracle.Closed =>
                assert(snap == Left(TopicError.TopicClosed))
              case TopicOracle.Open(entries) =>
                assert(snap.exists(_.map(e => (e.id, e.target)) == entries))
          case Op.Close =>
            val (next, hooks) = state.close
            oracle match
              case TopicOracle.Closed => assert(hooks.isEmpty)
              case TopicOracle.Open(entries) => assert(hooks.size == entries.size)
            state = next
            oracle = TopicOracle.Closed
        end match

        oracle match
          case TopicOracle.Closed =>
            assert(state == TopicState.Closed[Int]())
            assert(state.count == ActorCount.zero)
          case TopicOracle.Open(entries) =>
            assert(state.count.value == entries.size)
      end for
    }
end TopicStateLaws
