package moonrockz.lander.signalr.client

import kyo.*
import kyo.test.*
import moonrockz.lander.testkit.Waits.settle

/** Unit tests for the queue that carries stream items and client method calls to their reader. */
class MailboxTest extends Test[Async]:
  private def takeAll[A](mailbox: Mailbox[A], count: Int): Vector[A] < Async =
    Kyo.foreach(1 to count)(_ => mailbox.take).map(_.toVector)

  "items come out in the order they went in" in {
    for
      mailbox <- Mailbox.init[Int]
      _ <- Kyo.foreachDiscard(1 to 100)(mailbox.offer)
      items <- takeAll(mailbox, 100)
    yield assert(items == (1 to 100).toVector)
  }

  "a reader that waits gets the next item" in
    Scope.run {
      for
        mailbox <- Mailbox.init[String]
        reader <- Fiber.init(mailbox.take)
        _ <- settle()
        early <- reader.poll
        _ <- mailbox.offer("late")
        item <- reader.get
      yield
        assert(early.isEmpty)
        assert(item == "late")
    }

  "items from many fibers all arrive, and each fiber keeps its own order" in
    Scope.run {
      for
        mailbox <- Mailbox.init[(Int, Int)]
        writers <- Kyo.foreach(1 to 20) { writer =>
          Fiber.init(Kyo.foreachDiscard(1 to 50)(item => mailbox.offer(writer -> item)))
        }
        items <- takeAll(mailbox, 1000)
        _ <- Kyo.foreachDiscard(writers)(_.get)
      yield
        assert(items.length == 1000)
        assert(
          (1 to 20).forall(writer => items.filter(_._1 == writer).map(_._2) == (1 to 50).toVector)
        )
    }

  "an item that stays is given to each read, behind the items that came before it" in {
    for
      mailbox <- Mailbox.init[String]
      _ <- mailbox.offer("a")
      _ <- mailbox.offer("end")
      _ <- mailbox.offer("late")
      stays = (item: String) => item == "end"
      first <- mailbox.takeKeeping(stays)
      second <- mailbox.takeKeeping(stays)
      third <- mailbox.takeKeeping(stays)
      // A read that keeps nothing takes it, and the item behind it follows.
      taken <- mailbox.take
      last <- mailbox.take
    yield assert(
      Vector(first, second, third, taken, last) == Vector("a", "end", "end", "end", "late")
    )
  }
end MailboxTest
