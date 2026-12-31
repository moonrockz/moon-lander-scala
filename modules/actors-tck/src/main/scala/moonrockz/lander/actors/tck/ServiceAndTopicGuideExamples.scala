package moonrockz.lander.actors.tck

import kyo.*
import moonrockz.lander.actors.*

/** Cross-compiled examples published verbatim in `website/docs/journeys/actor-services-topics.md`.
  */
object ServiceAndTopicGuideExamples:
  // example:responder-and-service
  final class Account(var balance: Int)
  final case class ResponderServiceSummary(
      doubled: Int,
      rejected: Result[String, Int],
      balance: Int,
      summary: String
  )

  def runResponderAndService(
      runtime: ScopeRuntime
  ): ResponderServiceSummary < (Async & Abort[StartError | ActorError | Throwable]) =
    runtime.scope { scope =>
      for
        doubler <- scope.respond[Int, Int]()(value => Async.defer(value * 2))
        doubled <- doubler.ask(21)
        validator <- scope.respond[Int, Result[String, Int]]() { value =>
          if value < 0 then Result.fail("negative") else Result.succeed(value)
        }
        rejected <- validator.ask(-1)
        account <- scope.create(new Account(10))
        _ <- account.tell(_.balance += 5)
        balance: Int <- account.ask(_.balance)
        summary: String <- account.ask(a => s"balance=${a.balance}")
      yield ResponderServiceSummary(doubled, rejected, balance, summary)
    }
  // end:responder-and-service

  // example:destinations-and-topics
  enum CounterEvent:
    case Delta(amount: Int)
    case Total(reply: Reply[Int])

  final case class TopicFanOutSummary(
      outerTotal: Int,
      innerTotal: Int,
      remainingSubscribers: ActorCount
  )

  def runDestinationsAndTopics(
      runtime: ScopeRuntime
  ): TopicFanOutSummary < (Async & Abort[StartError | ActorError | TopicError | Throwable]) =
    runtime.scope { scope =>
      for
        topic <- Topic.create[Int]
        first <- scope.start(0) { (total, msg: CounterEvent) =>
          msg match
            case CounterEvent.Delta(amount) => Next.Continue(total + amount)
            case CounterEvent.Total(reply) => reply.send(total).andThen(Next.Continue(total))
        }
        second <- scope.start(0) { (total, msg: CounterEvent) =>
          msg match
            case CounterEvent.Delta(amount) => Next.Continue(total + amount)
            case CounterEvent.Total(reply) => reply.send(total).andThen(Next.Continue(total))
        }
        firstDest: Destination[Int] = first.ref.toDestination.contramap(CounterEvent.Delta.apply)
        secondDest: Destination[Int] = second.ref.toDestination.contramap(CounterEvent.Delta.apply)
        _ <- scope.subscribe(topic, firstDest)
        _ <- runtime.scope { inner =>
          for
            _ <- inner.subscribe(topic, secondDest)
            _ <- topic.publish(10)
          yield ()
        }
        _ <- topic.publish(5)
        remaining <- topic.subscriberCount
        t1 <- first.ref.ask(CounterEvent.Total.apply)
        t2 <- second.ref.ask(CounterEvent.Total.apply)
      yield TopicFanOutSummary(outerTotal = t1, innerTotal = t2, remainingSubscribers = remaining)
    }
  // end:destinations-and-topics

  // example:structured-ownership-boundary
  final case class BoundarySummary(innerFailed: Boolean, outerAnswer: Int)

  def runFailureBoundary(
      runtime: ScopeRuntime
  ): BoundarySummary < (Async & Abort[StartError | ActorError | Throwable]) =
    runtime.scope { outer =>
      for
        survivor <- outer.respond[Int, Int]()(n => n + 1)
        innerFailure <- Abort.run[Throwable] {
          runtime.scope { inner =>
            for
              broken <- inner.start(0)((_, _: Int) => Abort.fail(new RuntimeException("boom")))
              _ <- broken.ref.send(1)
              _ <- Async.never
            yield ()
          }
        }
        answer <- survivor.ask(41)
      yield BoundarySummary(innerFailed = innerFailure.isFailure, outerAnswer = answer)
    }
  // end:structured-ownership-boundary
end ServiceAndTopicGuideExamples
