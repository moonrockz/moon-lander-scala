package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.core.TimeLimit

class ScheduleLaws extends PropertyTest[Any]:
  "R574 time commits before a concurrent registration and ties stay FIFO" - forAll(Gen.int) { n =>
    val step = TimeLimit.ofMillis((n & Int.MaxValue).max(1)).getOrElse(fail("delay"))
    val first = new Object
    val second = new Object
    val end = step.toKyoDuration
    val (mid, head) = new Timeline[Object]().add(step, first).add(step, second).step(end)
    val (next, tail) = mid.remove(first).add(step, first).step(end)
    val (later, empty) = next.remove(second).step(end)
    assert(head.contains(first) && tail.contains(second) && empty.isEmpty)
    assert(later.now == end && later.pending.value == 1)
    assert(later.step(end + end)._2.contains(first) && later.remove(first).pending.value == 0)
  }

  "R577 equal forms replay and count limits commute" - forAll(Gen.int) { n =>
    val a = MessageCount.of((n & 63) + 1).getOrElse(fail("count"))
    val b = MessageCount.of(3).getOrElse(fail("count"))
    val second = TimeLimit.ofSeconds(1).getOrElse(fail("second"))
    val left = ActorSchedule.fixed(second).upTo(a).upTo(b)
    val right = ActorSchedule.fixed(second).upTo(b).upTo(a)
    assert(left == right && left.hashCode == right.hashCode)
    assert(left.delays.toList == List.fill(a.value.min(3))(second))
  }
end ScheduleLaws

class TimerStateLaws extends PropertyTest[Any]:
  "R579 completion retains exactly the outstanding ticks, in either order" - forAll(Gen.int) { n =>
    locally {
      val count = (n & 63) + 1
      val start = TimerState.Running(() => (), None)
      val active = (1 to count).foldLeft[TimerState](start)((s, _) => s.admitted)
      val drained = (1 to count).foldLeft(active.completed)((s, _) => s.taken)
      assert(active.queued.exists(_.value == count) && active.completed.queued == active.queued)
      assert(active.completed.taken == active.taken.completed)
      assert(drained == TimerState.Inactive && start.completed == TimerState.Inactive)
    }
  }
