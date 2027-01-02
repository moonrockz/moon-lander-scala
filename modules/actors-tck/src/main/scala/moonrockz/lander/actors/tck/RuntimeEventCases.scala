package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.Waits

private[tck] trait RuntimeEventCases:
  self: ActorPlatformContract =>

  private enum Counter:
    case Observe(event: ActorEvent)
    case Totals(reply: Reply[Map[Undelivered, Int]])

  "R563 R565 R566 dead-letter counter counts losses by reason" in check {
    for
      hub <- platform.events
      counter <- hub.runtime
        .start[Map[Undelivered, Int], Counter](Map.empty, MailboxPolicy.Unbounded) {
          case (totals, Counter.Observe(ActorEvent.Undelivered(_, why, _))) =>
            Next.Continue(totals.updated(why, totals.getOrElse(why, 0) + 1))
          case (totals, Counter.Totals(reply)) => reply.send(totals).andThen(Next.Continue(totals))
          case (totals, _) => Next.Continue(totals)
        }
      sub <- hub.subscribe(counter.ref.eventTarget(Counter.Observe.apply))
      busy <- gate
      worker <- hub.runtime.start[Unit, Int]((), MailboxPolicy.Bounded(capacity(1))) { (_, _) =>
        busy.completeUnitDiscard.andThen(Async.never)
      }
      _ <- worker.ref.send(1)
      queued <- busy.get.andThen(worker.ref.trySend(2))
      full <- worker.ref.trySend(3)
      _ <- worker.cancel
      closed <- Kyo.foreach(Vector(4, 5))(worker.ref.trySend)
      counts <- counter.ref.ask[Map[Undelivered, Int]](Counter.Totals.apply)
      lost <- sub.dropped
    yield
      assert(queued == Admission.Accepted && full == Admission.Full)
      assert(closed == Vector(Admission.Closed, Admission.Closed))
      assert(
        counts == Map(Undelivered.Full -> 1, Undelivered.Closed -> 2, Undelivered.Discarded -> 1)
      )
      assert(lost == 0)
  }

  "R565 Slow subscriber, No feedback events and Ended subscriber" in check {
    for
      hub <- platform.events
      live <- hub.subscribe()
      ready <- gate
      slow <- hub.runtime.start[Unit, ActorEvent]((), MailboxPolicy.Bounded(capacity(1))) { (_, _) =>
        ready.completeUnitDiscard.andThen(Async.never)
      }
      sub <- hub.subscribe(slow.ref.eventTarget(identity))
      a <- hub.runtime.start[Unit, Int](())((_, _) => Next.Stop)
      _ <- ready.get
      empty <- slow.ref.queuedCount
      first <- a.ref.trySend(0)
      _ <- a.join
      // `join` can return before the end event reaches the subscribers.
      queued <- Waits.eventually(slow.ref.queuedCount)(_ == 1)
      before <- sub.dropped
      b <- hub.runtime.start[Unit, Int](())((_, _) => Next.Stop)
      second <- b.ref.trySend(0)
      _ <- b.join
      after <- Waits.eventually(sub.dropped)(_ == 2)
      _ <- slow.cancel
      count <- hub.subscriberCount
      _ <- hub.subscribe(slow.ref.eventTarget(identity))
      again <- hub.subscriberCount
      c <- hub.runtime.start[Unit, Int](())((_, _) => Next.Stop)
      _ <- c.ref.send(0)
      _ <- c.join
      remaining <- hub.subscriberCount
      rows <- Kyo.foreach(Vector.fill(8)(()))(_ => live.take)
      extra <- live.poll
    yield
      assert(first == Admission.Accepted && second == Admission.Accepted)
      assert(empty == 0 && queued == 1 && before == 0 && after == 2)
      assert(count == 1 && again == 2 && remaining == 1)
      assert(
        rows == Vector(
          ActorEvent.Started(slow.address),
          ActorEvent.Started(a.address),
          ActorEvent.Ended(a.address, ActorEnd.Completed),
          ActorEvent.Started(b.address),
          ActorEvent.Ended(b.address, ActorEnd.Completed),
          ActorEvent.Ended(slow.address, ActorEnd.Cancelled),
          ActorEvent.Started(c.address),
          ActorEvent.Ended(c.address, ActorEnd.Completed)
        ) && extra.isEmpty
      )
  }

  "R566 Subscription ends with its scope and Subscribe after close" in check {
    for
      hub <- platform.events
      seen <- Channel.init[ActorEvent](8)
      watcher <- platform.start[Unit, ActorEvent](())((_, e) =>
        seen.offerDiscard(e).andThen(Next.Continue(()))
      )
      target = watcher.ref.eventTarget(identity)
      outer <- hub.subscribe(target)
      _ <- Scope.run(hub.subscribe(target).unit)
      count <- hub.subscriberCount
      a <- hub.runtime.start[Unit, Int](())((_, _) => Next.Stop)
      _ <- a.ref.send(0)
      _ <- a.join
      _ <- outer.unsubscribe.andThen(outer.unsubscribe)
      detached <- hub.subscriberCount
      _ <- hub.subscribe(target)
      _ <- hub.close
      denied <- Abort.run[EventError](hub.subscribe(target))
      _ <- Scope.run(hub.runtime.start[Unit, Int](())((_, _) => Next.Stop).unit)
      _ <- watcher.drain
      log <- seen.drain
      finalCount <- hub.subscriberCount
    yield
      assert(count == 1 && detached == 0 && finalCount == 0)
      assert(denied.failure.contains(EventError.Closed))
      assert(
        log.toVector == Vector(
          ActorEvent.Started(a.address),
          ActorEvent.Ended(a.address, ActorEnd.Completed)
        )
      )
  }

  "R560 R562 One channel for two scopes and Lifecycle order" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      a <- hub.runtime.start[Unit, Int](())((_, n) =>
        if n == 0 then Next.Stop else Next.Continue(())
      )
      b <- Scope.run {
        for
          worker <- hub.runtime.start[Unit, Int](())((_, _) => Next.Stop)
          _ <- worker.ref.send(0)
          _ <- worker.join
        yield worker
      }
      _ <- a.ref.send(1)
      _ <- a.ref.send(0)
      rows <- Kyo.foreach(Vector.fill(4)(()))(_ => probe.take)
      status <- a.status
    yield
      assert(a.address != b.address && status == ActorStatus.Ended(ActorEnd.Completed))
      assert(
        rows == Vector(
          ActorEvent.Started(a.address),
          ActorEvent.Started(b.address),
          ActorEvent.Ended(b.address, ActorEnd.Completed),
          ActorEvent.Ended(a.address, ActorEnd.Completed)
        )
      )
  }

  "R562 Failed initialization publishes nothing and Failed actor reports the same cause" in check {
    val init = new Exception("init")
    val boom = new Exception("boom")
    for
      hub <- platform.events
      probe <- hub.subscribe()
      failed <- Abort.run[Throwable](
        hub.runtime.startWith[Unit, Int](Abort.fail(init))((_, _, _) => Next.Stop)
      )
      empty <- probe.poll
      worker <- hub.runtime.start[Unit, Int](())((_, _) => Abort.fail(boom))
      _ <- worker.ref.send(1)
      start <- probe.take
      end <- probe.take
      status <- worker.status
    yield
      assert(failed.failure.contains(init) && empty.isEmpty)
      assert(start == ActorEvent.Started(worker.address))
      assert(end == ActorEvent.Ended(worker.address, ActorEnd.Failed(boom)))
      assert(status == ActorStatus.Ended(ActorEnd.Failed(boom)))
    end for
  }

  "R561 Child actor events and Separate top-level scope" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      parent <- hub.runtime.startWith[Unit, Int](()) { (ctx, _, _) =>
        for
          child <- ctx.runtime.start[Unit, Int](())((_, _) => Next.Stop)
          result <- child.ref.trySend(0)
          _ <- child.join
          _ <- Scope.run(
            platform
              .start[Unit, Int](())((_, _) => Next.Stop)
              .map(nested => nested.ref.trySend(0).andThen(nested.join))
          )
        yield if result == Admission.Accepted then Next.Stop else sys.error("rejected")
      }
      _ <- parent.ref.send(1)
      _ <- parent.join
      rows <- Kyo.foreach(Vector.fill(4)(()))(_ => probe.take)
      extra <- probe.poll
    yield
      assert(rows.head == ActorEvent.Started(parent.address))
      assert(rows.last == ActorEvent.Ended(parent.address, ActorEnd.Completed))
      assert((rows(1), rows(2)) match
        case (ActorEvent.Started(a), ActorEvent.Ended(b, ActorEnd.Completed)) =>
          a == b && a != parent.address
        case _ => false)
      assert(extra.isEmpty)
  }

  "R571 Child teardown precedes parent stop and cancellation" in check {
    Kyo.foreachDiscard(Vector(ActorEnd.Completed, ActorEnd.Cancelled)) { outcome =>
      for
        hub <- platform.events
        probe <- hub.subscribe()
        ready <- gate
        cleaned <- gate
        parent <- hub.runtime.startWith[Unit, Int](()) { (ctx, _, _) =>
          ctx.runtime
            .start[Unit, Int]((), onStop = () => cleaned.completeUnitDiscard)((_, _) => Next.Stop)
            .andThen(ready.completeUnitDiscard)
            .andThen(if outcome == ActorEnd.Completed then Next.Stop else Async.never)
        }
        _ <- parent.ref.send(1)
        _ <- ready.get
        end <- if outcome == ActorEnd.Completed then parent.join else parent.cancel
        done <- cleaned.done
        // `join` can return before the end event reaches the subscribers.
        rows <- Kyo.foreach(Vector.fill(4)(()))(_ => probe.take)
      yield
        assert(done && outcome == end)
        assert(rows.head == ActorEvent.Started(parent.address))
        assert(rows.last == ActorEvent.Ended(parent.address, outcome))
        assert((rows(1), rows(2)) match
          case (ActorEvent.Started(a), ActorEvent.Ended(b, ActorEnd.Cancelled)) =>
            a == b && a != parent.address
          case _ => false)
    }
  }
end RuntimeEventCases
