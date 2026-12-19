package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import scala.compiletime.testing.typeChecks

class ProtocolTest extends Test[Async]:
  "R76 R77 R78 protocols, ownership and checked capacity are enforced at compile time" in {
    assert(typeChecks("""(ref: ActorRef[Int]) => ref.send(1)"""))
    assert(!typeChecks("""(ref: ActorRef[Int]) => ref.send("one")"""))
    assert(!typeChecks("""(ref: ActorRef[Int]) => ref.cancel"""))
    assert(typeChecks("""(ref: ActorRef[Reply[Int]]) => ref.ask[Int](identity)"""))
    assert(!typeChecks("""(ref: ActorRef[Reply[Int]]) => ref.ask[String](identity)"""))
    assert(!typeChecks("""MailboxPolicy.Bounded(0)"""))
  }

  "R76 R78 the journey counter returns seven" in
    Abort.run[ActorError](count).map(result => assert(result.contains(7)))

  enum Counter:
    case Add(amount: Int)
    case Read(reply: Reply[Int])

  def count: Int < (Async & Abort[ActorError]) =
    Scope.run {
      for
        actor <- Actors.start[Int, Counter](0) { (n, message) =>
          message match
            case Counter.Add(value) => Next.Continue(n + value)
            case Counter.Read(reply) => reply.send(n).andThen(Next.Continue(n))
        }
        _ <- actor.ref.send(Counter.Add(7))
        total <- actor.ref.ask(Counter.Read.apply)
      yield total
    }
end ProtocolTest
