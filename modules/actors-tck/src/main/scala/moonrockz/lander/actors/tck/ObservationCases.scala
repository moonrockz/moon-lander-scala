package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*

private[tck] trait ObservationCases:
  self: ActorPlatformContract =>

  "R94 R95 R96 slow subscribers lose only their own events and discard precedes end" in check {
    for
      hub <- platform.events
      slow <- hub.subscribe(capacity(1))
      live <- hub.subscribe()
      busy <- gate
      actor <- hub.runtime.start[Unit, Int]((), MailboxPolicy.Bounded(capacity(2)))((_, _) =>
        busy.completeUnitDiscard.andThen(Async.never)
      )
      _ <- actor.ref.send(1)
      _ <- busy.get
      _ <- actor.ref.send(2)
      _ <- actor.ref.send(3)
      full <- actor.ref.trySend(4)
      end <- actor.cancel
      closed <- Abort.run[ActorError](actor.ref.send(5))
      events <- Kyo.foreach((0 until 6).toVector)(_ => live.take)
      extra <- live.poll
      loss <- slow.dropped
      other <- live.dropped
      _ <- slow.unsubscribe
      count <- hub.subscriberCount
      _ <- hub.close
      denied <- Abort.run[EventError](hub.subscribe())
      detached <- Abort.run[EventError](live.take)
    yield
      val id = actor.address
      def missed(why: Undelivered) = ActorEvent.Undelivered(id, why)
      assert(full == Admission.Full && closed.failure.contains(ActorError.Closed))
      assert(
        events == Vector(
          ActorEvent.Started(id),
          missed(Undelivered.Full),
          missed(Undelivered.Discarded),
          missed(Undelivered.Discarded),
          ActorEvent.Ended(id, end),
          missed(Undelivered.Closed)
        )
      )
      assert(loss == 5 && other == 0 && extra.isEmpty && count == 1)
      assert(
        denied.failure.contains(EventError.Closed) && detached.failure.contains(EventError.Closed)
      )
  }

  "R94 R95 R96 only opted-in actors publish and close snapshots are never discards" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      _ <- Scope.run(hub.subscribe().unit)
      count <- hub.subscriberCount
      silent <- platform.start[Unit, Int](())((_, _) => Next.Stop)
      _ <- silent.cancel
      busy <- gate
      release <- gate
      cleaned <- AtomicInt.init(0)
      actor <- hub.runtime.start[Unit, Int]((), onStop = () => cleaned.incrementAndGet.unit)(
        (_, _) => busy.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
      )
      _ <- actor.ref.send(1)
      _ <- busy.get
      _ <- actor.ref.send(2)
      pending <- actor.close
      _ <- release.completeUnitDiscard
      first <- probe.take
      last <- probe.take
      stopped <- cleaned.get
      status <- actor.status
      extra <- probe.poll
    yield
      assert(count == 1 && pending.contains(Vector(2)))
      assert(
        first == ActorEvent
          .Started(actor.address) && last == ActorEvent.Ended(actor.address, ActorEnd.Completed)
      )
      assert(stopped == 1 && status == ActorStatus.Ended(ActorEnd.Completed) && extra.isEmpty)
  }

  "R94 failure events preserve the handler cause across scopes" in check {
    val cause = new IllegalStateException("workspace failed")
    for
      hub <- platform.events
      probe <- hub.subscribe()
      ids <- Kyo.foreach(Vector(1, 2)) { _ =>
        Scope.run {
          for
            actor <- hub.runtime.start[Unit, Int](())((_, _) => Abort.fail(cause))
            _ <- actor.ref.send(1)
            _ <- actor.join
          yield actor.address
        }
      }
      events <- Kyo.foreach(Vector(1, 2, 3, 4))(_ => probe.take)
    yield
      assert(ids.distinct.size == 2)
      assert(
        events == ids.flatMap(id =>
          Vector(ActorEvent.Started(id), ActorEvent.Ended(id, ActorEnd.Failed(cause)))
        )
      )
    end for
  }

  "R94 interrupted ownership cannot publish a lone end" in check {
    for
      events <- platform.events
      probe <- events.subscribe(capacity(128))
      cleaned <- AtomicInt.init(0)
      handles <- AtomicInt.init(0)
      _ <- Kyo.foreachDiscard((1 to 32).toVector) { _ =>
        Scope.run {
          for
            entered <- gate
            task <- Fiber.init(
              entered.completeUnitDiscard
                .andThen(
                  events.runtime.start[Unit, Unit]((), onStop = () => cleaned.incrementAndGet.unit)(
                    (_, _) => Next.Stop
                  )
                )
                .andThen(handles.incrementAndGet)
                .andThen(Async.never[Unit])
            )
            _ <- entered.get
            _ <- task.interruptAwait
          yield ()
        }
      }
      _ <- Scope.run(
        events.runtime
          .start[Unit, Unit]((), onStop = () => cleaned.incrementAndGet.unit)((_, _) => Next.Stop)
          .andThen(handles.incrementAndGet)
      )
      acquired <- handles.get
      releases <- cleaned.get
      observed <- Kyo.foreach((1 to 128).toVector)(_ => probe.poll)
    yield
      val all = observed.flatMap(_.toOption)
      val starts = all.collect { case ActorEvent.Started(id) => id }
      val ends = all.collect { case ActorEvent.Ended(id, _) => id }
      assert(acquired > 0 && releases == starts.size && acquired <= releases)
      assert(starts.nonEmpty && starts.size == ends.size && starts.toSet == ends.toSet)
  }
end ObservationCases
