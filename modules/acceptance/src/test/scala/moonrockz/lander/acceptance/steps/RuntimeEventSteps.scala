package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.*
import moonrockz.lander.actors.*
import moonrockz.lander.logging.{Arg, Level, LogEvent, LogValue, Logger}

final class RuntimeEventSteps extends ScalaDsl with EN:
  private def run[A](body: A < (Async & Scope & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe.runAndBlock(10.seconds)(body).getOrThrow

  private var losses = Vector.empty[Undelivered]

  When("an operator subscribes a counter to a saturated order worker and cancels it") { () =>
    losses = run {
      for
        hub <- Actors.events
        seen <- Channel.init[Undelivered](8)
        counter <- hub.runtime.start[Unit, ActorEvent]((), MailboxPolicy.Unbounded) {
          case (_, ActorEvent.Undelivered(_, why, _)) =>
            seen.offerDiscard(why).andThen(Next.Continue(()))
          case _ => Next.Continue(())
        }
        _ <- hub.subscribe(counter.ref.eventTarget(identity))
        busy <- Fiber.Promise.init[Unit, Any]
        worker <- hub.runtime.start[Unit, Int](
          (),
          MailboxPolicy.Bounded(MailboxCapacity.of(1).getOrElse(sys.error("capacity")))
        ) { (_, _) =>
          busy.completeUnitDiscard.andThen(Async.never)
        }
        _ <- worker.ref.send(1)
        _ <- busy.get
        _ <- worker.ref.send(2)
        _ <- worker.ref.trySend(3)
        _ <- worker.cancel
        _ <- worker.ref.trySend(4)
        _ <- worker.ref.trySend(5)
        _ <- counter.drain
        all <- seen.drain
      yield all.toVector
    }
  }
  Then("the counter sees one full, two closed and one discarded order") { () =>
    assert(
      losses == Vector(
        Undelivered.Full,
        Undelivered.Discarded,
        Undelivered.Closed,
        Undelivered.Closed
      )
    )
  }

  private var lifetimes = Vector.empty[ActorEvent]

  When("a supervised order worker stops with a live child") { () =>
    lifetimes = run {
      for
        hub <- Actors.events
        probe <- hub.subscribe()
        parent <- hub.runtime.startWith[Unit, Unit](()) { (ctx, _, _) =>
          ctx.runtime.start[Unit, Unit](())((_, _) => Next.Stop).andThen(Next.Stop)
        }
        _ <- parent.ref.send(())
        _ <- parent.join
        events <- Kyo.foreach(Vector.fill(4)(()))(_ => probe.take)
      yield events.toVector
    }
  }
  Then("its observer sees the child end before the parent") { () =>
    assert(lifetimes match
      case Vector(
            ActorEvent.Started(a),
            ActorEvent.Started(b),
            ActorEvent.Ended(c, ActorEnd.Cancelled),
            ActorEvent.Ended(d, ActorEnd.Completed)
          ) =>
        a == d && b == c && a != b
      case _ => false)
  }

  final private case class Place(item: String, quantity: Int) derives Schema
  private enum Bridge:
    case Write(event: ActorEvent)
    case Flush(reply: Reply[Unit])
  final private case class Capture(address: ActorAddress, warnings: Vector[LogEvent])
  private var capture = Option.empty[Capture]

  private def write(logger: Logger, event: ActorEvent): Unit < Sync = event match
    case ActorEvent.Started(id) => logger.debug("Actor {Actor} started", Arg(id.toString))
    case ActorEvent.Ended(id, end) =>
      logger.info("Actor {Actor} ended {End}", Arg(id.toString), Arg(end.toString))
    case ActorEvent.Undelivered(id, why, payload) =>
      val value = payload match
        case Some(
              IonValue.Struct(
                Vector(("item", IonValue.Text(item)), ("quantity", IonValue.Integer(n)))
              )
            ) if n.isValidInt =>
          LogValue.encode(Place(item, n.toInt))
        case Some(IonValue.Symbol(symbol)) => LogValue.encode(symbol.text)
        case _ => LogValue.empty
      logger.warn(
        "Undelivered to {Actor} {Reason} {Payload}",
        Arg(id.toString),
        Arg(why.toString.toLowerCase(java.util.Locale.ROOT)),
        Arg(value)
      )

  When("a logging actor receives a closed order and a symbol without JSON text") { () =>
    capture = Some(run {
      for
        logger <- Logger.memory
        hub <- Actors.events
        bridge <- hub.runtime.start[Unit, Bridge]((), MailboxPolicy.Unbounded) {
          case (_, Bridge.Write(event)) => write(logger, event).andThen(Next.Continue(()))
          case (_, Bridge.Flush(reply)) => reply.send(()).andThen(Next.Continue(()))
        }
        _ <- hub.subscribe(bridge.ref.eventTarget(Bridge.Write.apply))
        orders <- hub.runtime.start[Unit, Place]((), payload = PayloadPolicy.json[Place])((_, _) =>
          Next.Stop
        )
        symbol = SymbolId.from(10).getOrElse(sys.error("invalid symbol"))
        symbols <- hub.runtime.start[Unit, Int](
          (),
          payload = PayloadPolicy.custom(_ => IonValue.Symbol(symbol))
        )((_, _) => Next.Stop)
        _ <- orders.close
        _ <- symbols.close
        _ <- orders.ref.trySend(Place("tea", 2))
        _ <- symbols.ref.trySend(1)
        _ <- bridge.ref.ask[Unit](Bridge.Flush.apply)
        entries <- logger.events
      yield Capture(orders.address, entries.filter(_.level == Level.Warning))
    })
  }
  Then("its warnings preserve the tea order, address, closed reason and symbol ID") { () =>
    val Capture(address, warnings) = capture.getOrElse(sys.error("no capture"))
    assert(warnings.size == 2)
    assert(warnings.head.property("Actor").exists(_.text == address.toString))
    assert(warnings.head.property("Reason").exists(_.text == "closed"))
    assert(warnings.head.property("Payload").contains(LogValue.encode(Place("tea", 2))))
    assert(warnings.last.property("Payload").exists(_.text == "$10"))
  }
end RuntimeEventSteps
