package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*

private[tck] trait EventPayloadCases:
  self: ActorPlatformContract =>

  final private case class Reading(amount: BigDecimal, stamp: Instant)
  private given ToIon[Reading] = r =>
    IonValue.Items(Vector(IonValue.Decimal(r.amount), IonValue.Timestamp(r.stamp)))
  final private case class Add(by: Int) derives Schema
  final private case class Credential(user: User, secret: Secret)
  final private case class User(value: String)
  final private case class Secret(value: String)

  private def rejected[M](value: M, policy: PayloadPolicy[M])(using
      AssertScope
  ): Option[IonValue] < (Scope & Async & Abort[Any]) =
    for
      hub <- platform.events
      probe <- hub.subscribe()
      actor <- hub.runtime.startWith[Unit, M]((), payload = policy)((_, _, _) => Next.Stop)
      _ <- actor.close
      result <- actor.ref.trySend(value)
      _ <- actor.join
      first <- probe.take
      second <- probe.take
      third <- probe.take
    yield
      assert(result == Admission.Closed && first == ActorEvent.Started(actor.address))
      assert(Vector(second, third).contains(ActorEvent.Ended(actor.address, ActorEnd.Completed)))
      Vector(second, third)
        .collectFirst {
          case ActorEvent.Undelivered(address, Undelivered.Closed, payload)
              if address == actor.address =>
            payload
        }
        .getOrElse(fail("Missing Closed event"))

  "R567 R569 Ion payload, JSON bridge payload and Redacted payload" in check {
    val amount = BigDecimal("12.340")
    val stamp = Instant.parse("2026-10-31T12:34:56.789Z").getOrThrow
    val redact = PayloadPolicy.custom[Credential](c =>
      IonValue.Struct(
        Vector("user" -> IonValue.Text(c.user.value), "secret" -> IonValue.Text("[redacted]"))
      )
    )
    for
      ion <- rejected(Reading(amount, stamp), PayloadPolicy.ion[Reading])
      json <- rejected(Add(3), PayloadPolicy.json[Add])
      safe <- rejected(Credential(User("reader"), Secret("do-not-log")), redact)
    yield
      assert(ion match
        case Some(IonValue.Items(Vector(IonValue.Decimal(d), IonValue.Timestamp(t)))) =>
          d.toString == "12.340" && t == stamp
        case _ => false)
      assert(json.contains(IonValue.Struct(Vector("by" -> IonValue.Integer(3)))))
      assert(
        safe.contains(
          IonValue.Struct(
            Vector("user" -> IonValue.Text("reader"), "secret" -> IonValue.Text("[redacted]"))
          )
        ) && !safe.toString.contains("do-not-log")
      )
    end for
  }

  "R567 Service closures have no payload and respond encodes only request 21" in check {
    for
      hub <- platform.events
      probe <- hub.subscribe()
      service <- hub.runtime.create(0)
      _ <- service.close
      sent <- Abort.run[ActorError](service.ref.send(_ + 1))
      _ <- service.join
      responder <- hub.runtime.respond[Int, Int](PayloadPolicy.json[Int])(_ * 2)
      _ <- responder.close
      asked <- Abort.run[ActorError](responder.ref.ask[Int](ActorRequest(21, _)))
      _ <- responder.join
      rows <- Kyo.foreach(Vector.fill(6)(()))(_ => probe.take)
    yield
      assert(sent.failure.contains(ActorError.Closed) && asked.failure.contains(ActorError.Closed))
      assert(
        rows.head == ActorEvent.Started(service.address) && rows(3) == ActorEvent.Started(
          responder.address
        )
      )
      assert(
        rows.slice(1, 3).toSet == Set(
          ActorEvent.Undelivered(service.address, Undelivered.Closed),
          ActorEvent.Ended(service.address, ActorEnd.Completed)
        )
      )
      assert(
        rows.drop(4).toSet == Set(
          ActorEvent.Undelivered(responder.address, Undelivered.Closed, Some(IonValue.Integer(21))),
          ActorEvent.Ended(responder.address, ActorEnd.Completed)
        )
      )
  }

  "R560 R568 Scope without a channel and No subscriber never encode, two subscribers encode once" in check {
    var calls = 0
    val count = PayloadPolicy.custom[Int] { n =>
      calls += 1
      IonValue.Integer(n)
    }
    for
      hub <- platform.events
      unobserved <- hub.runtime.start[Unit, Int]((), payload = count)((_, _) => Next.Stop)
      _ <- unobserved.close
      first <- Kyo.foreach((0 until 10).toVector)(unobserved.ref.trySend)
      _ <- unobserved.join
      silent <- platform.start[Unit, Int]((), payload = count)((_, _) => Next.Stop)
      _ <- silent.ref.send(0)
      _ <- silent.join
      second <- Kyo.foreach((0 until 10).toVector)(silent.ref.trySend)
      before = calls
      _ <- hub.subscribe()
      _ <- hub.subscribe()
      actor <- hub.runtime.start[Unit, Int]((), payload = count)((_, _) => Next.Stop)
      _ <- actor.ref.send(0)
      _ <- actor.join
      _ <- actor.ref.trySend(1)
      _ <- hub.close
      _ <- actor.ref.trySend(2)
    yield
      assert(first.forall(_ == Admission.Closed) && second.forall(_ == Admission.Closed))
      assert(before == 0 && calls == 1)
    end for
  }

  "R568 Independent payloads retain original annotations and list items" in check {
    val policy = PayloadPolicy.custom[Int](n =>
      IonValue.Annotated(
        Vector("sample"),
        IonValue.Struct(Vector("items" -> IonValue.Items(Vector(IonValue.Integer(n)))))
      )
    )
    for
      hub <- platform.events
      first <- hub.subscribe()
      second <- hub.subscribe()
      actor <- hub.runtime.start[Unit, Int]((), payload = policy)((_, _) => Next.Stop)
      _ <- actor.ref.send(0)
      _ <- actor.join
      _ <- actor.ref.trySend(1)
      a <- first.take.andThen(first.take).andThen(first.take)
      b <- second.take.andThen(second.take).andThen(second.take)
    yield
      val changed = a match
        case ActorEvent.Undelivered(
              _,
              _,
              Some(
                IonValue.Annotated(names, IonValue.Struct(Vector(("items", IonValue.Items(items)))))
              )
            ) =>
          IonValue.Annotated(
            names :+ "changed",
            IonValue.Struct(Vector("items" -> IonValue.Items(items :+ IonValue.Integer(99))))
          )
        case _ => fail("missing annotated items")
      assert(!policy(1).contains(changed))
      assert(b == ActorEvent.Undelivered(actor.address, Undelivered.Closed, policy(1)))
    end for
  }

  "R570 Faulty observation functions cannot break other subscribers" in check {
    for
      hub <- platform.events
      target <- platform.start[Unit, ActorEvent](())((_, _) => Next.Stop)
      _ <- hub.subscribe(target.ref.eventTarget(_ => throw new IllegalStateException))
      live <- hub.subscribe()
      worker <- hub.runtime.start[Unit, Int](
        (),
        payload = PayloadPolicy.custom(_ => throw new IllegalStateException)
      )((_, _) => Next.Stop)
      _ <- worker.ref.send(1)
      _ <- worker.join
      closed <- worker.ref.trySend(2)
      event <- live.take.andThen(live.take).andThen(live.take)
      count <- hub.subscriberCount
    yield
      assert(closed == Admission.Closed && count == 1)
      assert(event == ActorEvent.Undelivered(worker.address, Undelivered.Closed))
  }

  "R560 Scope without a channel skips even derived JSON after end" in check {
    var calls = 0
    given Schema[Add] = summon[Schema[Int]].transform(Add.apply) { add =>
      calls += 1
      add.by
    }
    for
      hub <- platform.events
      probe <- hub.subscribe()
      worker <- platform.start[Unit, Add]((), payload = PayloadPolicy.json[Add])((_, _) =>
        Next.Stop
      )
      _ <- worker.ref.send(Add(0))
      _ <- worker.join
      status <- worker.status
      result <- worker.ref.trySend(Add(1))
      event <- probe.poll
    yield
      assert(status == ActorStatus.Ended(ActorEnd.Completed) && result == Admission.Closed)
      assert(calls == 0 && event.isEmpty)
  }
end EventPayloadCases
