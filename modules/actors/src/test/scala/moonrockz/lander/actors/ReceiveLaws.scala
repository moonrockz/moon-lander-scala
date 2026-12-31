package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import kyo.test.prop.*

class ReceiveLaws extends PropertyTest[Async]:
  "R582 Reuse, identity and associativity preserve both result and remaining input" - forAll(
    Gen.int
  ) { seed =>
    val read = Receive.next[Int]
    def add(a: Int) = read.map(_ + a)
    def scale(a: Int) = read.map(_ * a)
    val values = Vector(seed, 2, 3, 4)
    val left = read.flatMap(add).flatMap(scale)
    val right = read.flatMap(i => add(i).flatMap(scale))
    for
      a <- Abort.run[Throwable](ReceiveTest.runTest(left, values))
      b <- Abort.run[Throwable](ReceiveTest.runTest(right.map(identity), values))
      c <- Abort.run[Throwable](ReceiveTest.runTest(left, values))
    yield
      assert(a == b && b == c)
      assert(a.exists(run => run.result == Present((seed + 2) * 3) && run.remaining == Vector(4)))
  }
end ReceiveLaws

class ReceiveSelectionLaws extends PropertyTest[Async]:
  "R586 Only the oldest matching position leaves the queue" - forAll(Gen.int) { seed =>
    val values = Vector(seed, 1, seed, 2, 3)
    val read = Receive.select[Int, Int](n => if n == seed then Present(n + 1) else Absent)
    for
      run <- Abort.run[Throwable](ReceiveTest.runTest(read, values))
      failed <- Abort.run[Throwable](
        ReceiveTest.runTest(
          Receive
            .select[Int, Int](_ => Abort.fail(new Exception("projection")))
            .recover(_ => Receive.done(seed)),
          values
        )
      )
    yield
      assert(run.exists(r => r.result == Present(seed + 1) && r.remaining == values.tail))
      assert(failed.exists(_.remaining == values))
  }
end ReceiveSelectionLaws

class ReceiveBudgetLaws extends PropertyTest[Any]:
  "R587 Remaining waits retain fractional time and expire exactly once due" - forAll(Gen.int) {
    seed =>
      val spent = ((seed & Int.MaxValue) % 10000000).nanos
      val due = WaitBudget.after(
        ParkedTime.zero,
        moonrockz.lander.testkit.must(moonrockz.lander.core.TimeLimit.ofMillis(10))
      )
      def remaining(wait: Duration) =
        WaitRemaining.until(due, ParkedTime.add(ParkedTime.zero, wait))
      val left = remaining(spent)
      assert(left.exists(wait => wait.duration + spent == 10.millis))
      assert(remaining(9500000.nanos).exists(_.duration == 500000.nanos))
      assert(remaining(10.millis).isEmpty)
      assert(left.exists(wait => ReadDeadline.after(spent, wait).reached(10.millis)))
  }
end ReceiveBudgetLaws
