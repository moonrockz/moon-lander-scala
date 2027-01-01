package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.actors.*

/** Cross-compiled examples published verbatim in `website/docs/journeys/named-actors.md`. */
object DirectoryGuideExamples:
  // example:discover-named-counter
  enum Counter:
    case Increment
    case Read(reply: Reply[Int])
    case Halt

  def handleCounter(count: Int, msg: Counter): Next[Int] < (Async & Abort[Throwable]) =
    msg match
      case Counter.Increment => Next.Continue(count + 1)
      case Counter.Read(reply) => reply.send(count).andThen(Next.Continue(count))
      case Counter.Halt => Next.Stop

  def discoverCounter(
      runtime: ScopeRuntime
  ): Int < (Async & Abort[InvalidActorName | StartError | ActorError | Throwable]) =
    runtime.scope { scope =>
      for
        name <- Abort.get(ActorName.parse("counter"))
        counter <- scope.start(0, name = Some(name))(handleCounter)
        counters = Directory.of(counter.ref)
        _ <- counters.lookup(name) match
          case Lookup.Found(ref) => ref.send(Counter.Increment)
          case Lookup.Missing() => Kyo.unit
          case Lookup.Ambiguous(_) => Kyo.unit
        total <- counters.resolve(counter.address).get.ask(Counter.Read.apply)
      yield total
    }
  // end:discover-named-counter

  // example:compose-directories
  def composeDirectories(
      runtime: ScopeRuntime
  ): (ActorCount, ActorCount, Boolean) <
    (Async & Abort[InvalidActorName | StartError | Throwable]) =
    runtime.scope { scope =>
      for
        counterName <- Abort.get(ActorName.parse("counter"))
        counter <- scope.start(0, name = Some(counterName))(handleCounter)
        other <- scope.start(0)(handleCounter)
        extra <- scope.start(0)(handleCounter)
        dir1 = Directory.of(counter.ref)
        dir2 = Directory.of(other.ref)
        combined = dir1 + dir2
        extended = combined.add(extra.ref)
        restricted = extended.remove(counter.ref)
        difference = extended - dir2
        singleton = extended - Directory.of(extra.ref)
      yield (
        combined.size,
        extended.size,
        restricted == (dir2 + Directory.of(extra.ref)) &&
          difference == dir1.add(extra.ref) &&
          singleton == combined
      )
    }
  // end:compose-directories

  // example:replace-named-actor
  def replaceCounter(
      runtime: ScopeRuntime
  ): (Boolean, Admission, Int) <
    (Async & Abort[InvalidActorName | StartError | ActorError | Throwable]) =
    runtime.scope { scope =>
      for
        name <- Abort.get(ActorName.parse("counter"))
        first <- scope.start(0, name = Some(name))(handleCounter)
        oldDir = Directory.of(first.ref)
        _ <- first.ref.send(Counter.Halt)
        _ <- first.join
        second <- scope.start(10, name = Some(name))(handleCounter)
        newDir = oldDir.remove(first.ref).add(second.ref)
        staleSend <- oldDir.resolve(first.address).get.trySend(Counter.Increment)
        freshTotal <- newDir.resolve(second.address).get.ask(Counter.Read.apply)
      yield (first.address != second.address, staleSend, freshTotal)
    }
  // end:replace-named-actor
end DirectoryGuideExamples
