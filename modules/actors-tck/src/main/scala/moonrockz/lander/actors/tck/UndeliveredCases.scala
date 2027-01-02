package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*

private[tck] trait UndeliveredCases:
  self: ActorPlatformContract =>

  private val numbers = PayloadPolicy.custom[Int](n => IonValue.Integer(n))
  private def missed(id: ActorAddress, reason: Undelivered, value: Int) =
    ActorEvent.Undelivered(id, reason, Some(IonValue.Integer(value)))

  "R563 Full mailbox reports trySend and reenqueue without admitting either" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      busy <- gate
      release <- gate
      result <- Fiber.Promise.init[Admission, Any]
      worker <- hub.runtime
        .startWith[Unit, Int]((), MailboxPolicy.Bounded(capacity(1)), payload = numbers) {
          (ctx, _, _) =>
            busy.completeUnitDiscard
              .andThen(release.get)
              .andThen(ctx.reenqueue(99))
              .map(r => result.completeDiscard(Result.succeed(r)))
              .andThen(Async.never)
        }
      _ <- worker.ref.send(1)
      _ <- busy.get
      queued <- worker.ref.trySend(2)
      full <- Kyo.foreach(Vector(3, 4))(worker.ref.trySend)
      _ <- release.completeUnitDiscard
      retried <- result.get
      _ <- worker.cancel
      rows <- Kyo.foreach(Vector.fill(6)(()))(_ => probe.take)
    yield
      val id = worker.address
      assert(
        queued == Admission.Accepted && full == Vector(
          Admission.Full,
          Admission.Full
        ) && retried == Admission.Full
      )
      assert(
        rows == Vector(
          ActorEvent.Started(id),
          missed(id, Undelivered.Full, 3),
          missed(id, Undelivered.Full, 4),
          missed(id, Undelivered.Full, 99),
          missed(id, Undelivered.Discarded, 2),
          ActorEvent.Ended(id, ActorEnd.Cancelled)
        )
      )
  }

  "R563 R564 Closed mailbox, Close returns pending messages and Send after the end" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      busy <- gate
      release <- gate
      worker <- hub.runtime.start[Unit, Int]((), payload = numbers) { (_, _) =>
        busy.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
      }
      _ <- worker.ref.send(1)
      _ <- busy.get
      _ <- worker.ref.send(2)
      _ <- worker.ref.send(3)
      pending <- worker.close
      status <- worker.status
      refused <- worker.ref.trySend(2)
      sent <- Abort.run[ActorError](worker.ref.send(3))
      _ <- release.completeUnitDiscard
      _ <- worker.join
      late <- worker.ref.trySend(4)
      rows <- Kyo.foreach(Vector.fill(5)(()))(_ => probe.take)
      extra <- probe.poll
    yield
      val id = worker.address
      assert(pending.contains(Vector(2, 3)) && status == ActorStatus.Closing)
      assert(
        refused == Admission.Closed && sent.failure.contains(
          ActorError.Closed
        ) && late == Admission.Closed
      )
      assert(
        rows == Vector(
          ActorEvent.Started(id),
          missed(id, Undelivered.Closed, 2),
          missed(id, Undelivered.Closed, 3),
          ActorEvent.Ended(id, ActorEnd.Completed),
          missed(id, Undelivered.Closed, 4)
        ) && extra.isEmpty
      )
  }

  "R563 R564 Discarded on cancellation and Discards before the end on stop and failure" in check {
    val boom = new Exception("boom")
    Kyo.foreachDiscard(Vector(ActorEnd.Completed, ActorEnd.Failed(boom), ActorEnd.Cancelled)) {
      expected =>
        val pending = if expected == ActorEnd.Failed(boom) then Vector(2) else Vector(2, 3)
        for
          hub <- platform.events
          probe <- hub.subscribe()
          busy <- gate
          release <- gate
          worker <- hub.runtime.start[Unit, Int]((), payload = numbers) { (_, _) =>
            busy.completeUnitDiscard.andThen(release.get).andThen {
              expected match
                case ActorEnd.Failed(error) => Abort.fail(error)
                case _ => Next.Stop
            }
          }
          first <- worker.ref.trySend(1)
          _ <- busy.get
          accepted <- Kyo.foreach(pending)(worker.ref.trySend)
          end <-
            if expected == ActorEnd.Cancelled then worker.cancel
            else release.completeUnitDiscard.andThen(worker.join)
          rows <- Kyo.foreach(Vector.fill(pending.size + 2)(()))(_ => probe.take)
          extra <- probe.poll
        yield
          val id = worker.address
          assert(first == Admission.Accepted && accepted.forall(_ == Admission.Accepted))
          assert(end == expected && extra.isEmpty)
          assert(
            rows == (ActorEvent.Started(id) +: pending.map(
              missed(id, Undelivered.Discarded, _)
            ) :+ ActorEvent.Ended(id, expected))
          )
        end for
    }
  }

  "R564 R567 Send after the end and Default omits payload" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      actor <- hub.runtime.start[Unit, Int]((), payload = numbers)((_, _) => Next.Stop)
      _ <- actor.ref.send(0)
      _ <- actor.join
      late <- actor.ref.trySend(1)
      later <- Abort.run[ActorError](actor.ref.send(2))
      plain <- hub.runtime.start[Unit, Int](())((_, _) => Next.Stop)
      _ <- plain.ref.send(0)
      _ <- plain.join
      omitted <- plain.ref.trySend(5)
      rows <- Kyo.foreach(Vector.fill(7)(()))(_ => probe.take)
      extra <- probe.poll
    yield
      val id = actor.address
      assert(
        late == Admission.Closed && later.failure.contains(
          ActorError.Closed
        ) && omitted == Admission.Closed
      )
      assert(
        rows == Vector(
          ActorEvent.Started(id),
          ActorEvent.Ended(id, ActorEnd.Completed),
          missed(id, Undelivered.Closed, 1),
          missed(id, Undelivered.Closed, 2),
          ActorEvent.Started(plain.address),
          ActorEvent.Ended(plain.address, ActorEnd.Completed),
          ActorEvent.Undelivered(plain.address, Undelivered.Closed)
        ) && extra.isEmpty
      )
  }

  "R564 Started precedes a closing rejection of JSON 7 and Ended" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      busy <- gate
      release <- gate
      actor <- hub.runtime.start[Unit, Int]((), payload = PayloadPolicy.json[Int]) { (_, _) =>
        busy.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
      }
      _ <- actor.ref.send(1)
      _ <- busy.get
      _ <- actor.close
      refused <- actor.ref.trySend(7)
      _ <- release.completeUnitDiscard
      _ <- actor.join
      rows <- Kyo.foreach(Vector.fill(3)(()))(_ => probe.take)
    yield
      assert(refused == Admission.Closed)
      assert(
        rows == Vector(
          ActorEvent.Started(actor.address),
          missed(actor.address, Undelivered.Closed, 7),
          ActorEvent.Ended(actor.address, ActorEnd.Completed)
        )
      )
  }

  "R564 Closing an idle worker and immediately sending 7 reports both outcomes" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      actor <- hub.runtime.start[Int, Int](0, payload = PayloadPolicy.json[Int])((n, _) =>
        Next.Continue(n + 1)
      )
      _ <- actor.close
      closed <- actor.ref.trySend(7)
      _ <- actor.join
      start <- probe.take
      second <- probe.take
      third <- probe.take
      extra <- probe.poll
    yield
      assert(closed == Admission.Closed && start == ActorEvent.Started(actor.address))
      assert(
        Set(second, third) == Set(
          missed(actor.address, Undelivered.Closed, 7),
          ActorEvent.Ended(actor.address, ActorEnd.Completed)
        ) && extra.isEmpty
      )
  }

  "R563 Expired waiters are silent and a closed request keeps its rejection" in Clock
    .withTimeControl { time =>
      check {
        for
          hub <- platform.events
          probe <- hub.subscribe()
          busy <- gate
          actor <- hub.runtime
            .start[Unit, Int]((), MailboxPolicy.Bounded(capacity(1)), payload = numbers) { (_, _) =>
              busy.completeUnitDiscard.andThen(Async.never)
            }
          _ <- actor.ref.send(1)
          _ <- busy.get
          _ <- actor.ref.send(2)
          waiting <- Fiber.init(
            Abort.run[ActorError](actor.ref.ask[Unit](_ => 3, WaitPolicy.Within(ms(10))))
          )
          _ <- await(actor.ref.waitingSenders.map(_ == 1))
          _ <- time.awaitPendingSleepers(1)
          _ <- time.advance(10.millis, Duration.Zero)
          expired <- waiting.get
          _ <- await(actor.ref.waitingSenders.map(_ == 0))
          _ <- actor.close
          rejected <- Abort.run[ActorError](actor.ref.ask[Unit](_ => 4, WaitPolicy.UntilStopped))
          _ <- actor.cancel
          rows <- Kyo.foreach(Vector.fill(3)(()))(_ => probe.take)
          extra <- probe.poll
        yield
          assert(expired.failure.contains(ActorError.TimedOut(ms(10))))
          assert(rejected.failure.contains(ActorError.Closed))
          assert(
            rows == Vector(
              ActorEvent.Started(actor.address),
              missed(actor.address, Undelivered.Closed, 4),
              ActorEvent.Ended(actor.address, ActorEnd.Cancelled)
            ) && extra.isEmpty
          )
      }
    }
end UndeliveredCases
