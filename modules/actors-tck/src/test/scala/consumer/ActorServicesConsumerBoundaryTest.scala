package consumer

import kyo.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.actors.tck.ServiceAndTopicGuideExamples
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** Verify J2.14 public compile-time boundaries and `scopeWith` consumer ergonomics from a package
  * outside `moonrockz.lander.actors`.
  */
class ActorServicesConsumerBoundaryTest extends Test[Async]:
  final private case class DomainRejected(reason: String)

  "R603 R605 R606 R607 R609 R611 consumer package enforces public boundaries, compatibility, and positive controls" in {
    import scala.compiletime.testing.typeChecks

    // Existing CleanupTimedOut(limit) constructor, copy, and 1-arg extractor stay compatible (J214-9 / J214-C16).
    val limit = must(TimeLimit.ofMillis(50))
    val primary = new IllegalStateException("root")
    val constructed = new CleanupTimedOut(limit)
    val applied: CleanupTimedOut = CleanupTimedOut(limit)
    val copied = applied.copy(primary = Some(primary))
    val extracted = (applied: Throwable) match
      case CleanupTimedOut(l) => l
      case _ => fail("expected CleanupTimedOut")
    assert(constructed == applied)
    assert(extracted == limit)
    assert(copied.primary.contains(primary))

    // Positive controls paired with each negative probe (J214-C13).
    assert(
      typeChecks("""
      import kyo.*
      import moonrockz.lander.actors.*
      def ok(r: RequestActor[Int, String], s: ServiceRef[Int]): (ActorAddress, ActorAddress, Unit < Sync) =
        (r.address, s.address, s.close)
    """),
      "positive ok"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      def leakServiceRef(s: ServiceRef[Int]) = s.ref
    """),
      "leakServiceRef"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      def leakRequestRef(r: RequestActor[Int, String]) = r.ref
    """),
      "leakRequestRef"
    )
    assert(
      !typeChecks("""
      import kyo.*
      import moonrockz.lander.actors.*
      def leakClosedCalls(s: ServiceRef[Int]): Maybe[Vector[Any]] < Sync = s.close
    """),
      "leakClosedCalls"
    )

    // R606: Destination[-M] positive control + compile-negative rejection.
    assert(
      typeChecks("""
      import kyo.{Admission as _, *}
      import moonrockz.lander.actors.*
      def okDest(d: Destination[Int]): (Unit < (Async & Abort[ActorError | Throwable]), Admission < Sync) =
        (d.send(1), d.trySend(1))
    """),
      "positive okDest"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      def badDest(d: Destination[Int]) = d.send("wrong")
    """),
      "badDest"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      def badDestTry(d: Destination[Int]) = d.trySend("wrong")
    """),
      "badDestTry"
    )

    // R607: Topic.create positive control + private constructor negative probes.
    assert(
      typeChecks("""
      import kyo.*
      import moonrockz.lander.actors.*
      val t: Topic[Int] < Sync = Topic.create[Int]
    """),
      "positive Topic.create"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      val t = new Topic[Int]
    """),
      "new Topic"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      val id: SubscriptionId = 42L
    """),
      "raw SubscriptionId"
    )

    // R611: ActorRef[CounterMessage] positive control + wrong message type rejection.
    assert(
      typeChecks("""
      import moonrockz.lander.actors.*
      enum CounterMessage:
        case Increment
      def okActorSend(ref: ActorRef[CounterMessage]) = ref.send(CounterMessage.Increment)
    """),
      "positive okActorSend"
    )
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      enum CounterMessage:
        case Increment
      def badActorSend(ref: ActorRef[CounterMessage]) = ref.send("not-a-counter-message")
    """),
      "badActorSend"
    )

    // J214-C11: Named guide summary rejects swapping ActorCount with Int.
    assert(
      !typeChecks("""
      import moonrockz.lander.actors.*
      import moonrockz.lander.actors.tck.ServiceAndTopicGuideExamples
      def badSummary(c: ActorCount) = ServiceAndTopicGuideExamples.TopicFanOutSummary(c, 1, c)
    """),
      "badSummary"
    )

    // J214-1: scopeWith rejects non-isolatable effects like Emit.
    assert(
      !typeChecks("""
      import kyo.*
      import moonrockz.lander.actors.*
      def badScopeWith(rt: ScopeRuntime) =
        rt.scopeWith[Nothing, Unit, Emit[Int]](_ => Emit.value(1))
    """),
      "badScopeWith Emit"
    )
  }

  "R608 J214-1 scopeWith supports Env, typed union Aborts, and nested scopes from a consumer package" in {
    val okEffect: String < (Async & Abort[DomainRejected | StartError | ActorError | Throwable]) =
      Env.run("prod") {
        Actors
          .scopeWith[DomainRejected | StartError | ActorError | Throwable, String, Env[String]] {
            outer =>
              for
                prefix <- Env.get[String]
                worker <- outer.respond[Int, String]()(n => s"$prefix:$n")
                nested <- Actors.scope { inner =>
                  for
                    doubler <- inner.respond[Int, Int]()(n => n * 2)
                    v <- doubler.ask(21)
                  yield v
                }
                label <- worker.ask(nested)
              yield label
          }
      }

    val abortEffect
        : String < (Async & Abort[DomainRejected | StartError | ActorError | Throwable]) =
      Env.run("staging") {
        Actors.scopeWith[DomainRejected | StartError | ActorError, String, Env[String]] { scope =>
          for
            prefix <- Env.get[String]
            _ <- scope.start(0)((s, _: Int) => Next.Continue(s))
            _ <- Abort.fail(DomainRejected(s"denied:$prefix"))
          yield "unreachable"
        }
      }

    for
      ok <- Abort.run[DomainRejected | StartError | ActorError | Throwable](okEffect)
      rejected <- Abort.run[DomainRejected | StartError | ActorError | Throwable](abortEffect)
    yield
      assert(ok == Result.succeed("prod:42"))
      assert(rejected.failure.contains(DomainRejected("denied:staging")))
  }
end ActorServicesConsumerBoundaryTest
