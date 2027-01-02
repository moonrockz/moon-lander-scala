package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import kyo.test.prop.*
import moonrockz.eventing.*
import moonrockz.lander.testkit.must

class DeciderMemoryLaws extends PropertyTest[Any]:
  private val decider =
    Decider[Int, Vector[Int], Int, Nothing](
      Vector(),
      (_, _) => Result.succeed(Chunk()),
      _ :+ _,
      _.size >= 3
    )
  private def version(n: Int) = must(StreamVersion.parse(n))
  private def rows(n: Int) = Chunk
    .from(1 to n)
    .map(i =>
      StoredEvent(
        eventId = must(EventId.parse(s"event-$i")),
        streamId = must(StreamId.parse("order")),
        streamVersion = version(i),
        globalPosition = must(GlobalPosition.parse(i)),
        eventType = must(EventType.parse("placed")),
        recordedAt = Timestamp.zero,
        data = i
      )
    )
  private val empty = DeciderMemory.empty(decider.initial)
  private def small(n: Int) = (n & Int.MaxValue) % 12

  "@j217.decide R669 pages give the same memory as one read" - forAll(Gen.int, Gen.int) { (a, b) =>
    val all = rows(small(a))
    val (left, right) = all.splitAt(small(b))
    val whole = empty.evolve(decider, all)
    assert(empty.evolve(decider, left).evolve(decider, right) == whole)
    assert(whole.state == all.map(_.data).toVector)
    assert(whole.version == Maybe.fromOption(all.lastOption.map(_.streamVersion)))
    assert(
      whole.expected == (if all.isEmpty then ExpectedVersion.NoStream
                         else ExpectedVersion.Exact(version(all.size)))
    )
  }

  "@j217.decide R675 a snapshot is usable only inside its stream" - forAll(Gen.int, Gen.int) {
    (a, b) =>
      val (snapshot, end) = (small(a) + 1, small(b))
      val last = Option.when(end > 0)(version(end))
      val found = DeciderMemory.restored(Vector(7), version(snapshot), Maybe.fromOption(last))
      assert(found.isDefined == (end >= snapshot))
      assert(found.forall(m => m.version == m.snapshot && m.version == Present(version(snapshot))))
  }

  "@j217.decide R675 a snapshot is never after the version" - forAll(Gen.int, Gen.int) { (a, b) =>
    val all = rows(small(a))
    val (left, right) = all.splitAt(small(b))
    val saved = empty.evolve(decider, left).saved
    val after = saved.evolve(decider, right)
    assert(saved.snapshot == saved.version)
    assert(after.snapshot == saved.version && after.version.isDefined == all.nonEmpty)
    assert(after.snapshot.forall(s => after.version.exists(_.toLong >= s.toLong)))
  }

  "@j217.decide R671 only a terminal commit under StopAfterReply ends the actor" - forAll(Gen.int) {
    n =>
      val memory = empty.evolve(decider, rows(small(n)))
      val stops = DeciderTurn.afterCommit(memory, decider, TerminalBehavior.StopAfterReply)
      val stays = DeciderTurn.afterCommit(memory, decider, TerminalBehavior.KeepAlive)
      assert(stays == DeciderTurn.Warm(memory))
      assert(
        stops == (if memory.state.size >= 3 then DeciderTurn.Ended(Result.succeed(memory.state))
                  else stays)
      )
  }
end DeciderMemoryLaws
