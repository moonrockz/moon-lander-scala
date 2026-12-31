package moonrockz.lander.actors.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.actors.*

private[tck] trait ReceiveDepthCases:
  self: ReceiveContract =>
  private val depth = 100000
  private val one = Receive.next[Int]
  private def forward(left: Int, sum: Int): Receive[Int, Int] =
    if left == 0 then Receive.done(sum)
    else one.flatMap(i => forward(left - 1, sum + i))
  private def back(left: Int): Receive[Int, Int] =
    if left == 0 then Receive.done(0)
    else one.flatMap(i => back(left - 1).map(_ + i))

  private def fixed(program: Receive[Int, Int])(using AssertScope) = check {
    ReceiveTest
      .runMessages(program, Vector.fill(depth)(1))
      .map(result => assert(result == Present(depth)))
  }
  private def live(program: Receive[Int, Int])(using AssertScope) = check {
    for
      actor <- runtime.startReceive(program)
      _ <- Kyo.foreachDiscard(0 until depth)(_ => actor.ref.send(1))
      value <- actor.drain
    yield assert(value == ReceiveEnd.Finished(depth))
  }

  "R584 Long loops forward over 100000 messages" in fixed(forward(depth, 0))
  "R584 Long loops backward over 100000 messages" in fixed(back(depth))
  "R584 Long loops live forward" in live(forward(depth, 0))
  "R584 Long loops live backward" in live(back(depth))
  "R584 Live state loop over 100000 messages" in live(
    Receive.loop[Int, Int](0)((s, m) => Next.Continue(s + m))
  )
  "R584 Deep composition of 100000 joins" in fixed(
    (0 until depth).foldLeft(Receive.done[Int, Int](0))((acc, _) => acc.zipWith(one)(_ + _))
  )
  "R584 Deep composition with 100000 recoveries" in fixed(
    (0 until depth).foldLeft(Receive.done[Int, Int](0))((acc, _) =>
      acc.zipWith(one)(_ + _).recover(_ => Receive.done(-1))
    )
  )
end ReceiveDepthCases
