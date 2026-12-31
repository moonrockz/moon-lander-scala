package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Admission as _, *}
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

final class NamedActorSteps extends ScalaDsl with EN:
  private enum Tick:
    case Bump
    case Value(reply: Reply[Int])
    case Halt

  private def handleTick(count: Int, msg: Tick): Next[Int] < (Async & Abort[Throwable]) =
    msg match
      case Tick.Bump => Next.Continue(count + 1)
      case Tick.Value(reply) => reply.send(count).andThen(Next.Continue(count))
      case Tick.Halt => Next.Stop

  final private case class DiscoveryObservation(
      total: Int,
      otherCaseLookup: Lookup[Tick],
      addressName: Option[ActorName]
  )

  final private case class ConflictObservation(
      combined: Directory[Tick],
      reversed: Directory[Tick],
      difference: Directory[Tick],
      expectedOne: Directory[Tick],
      conflictRefs: Vector[ActorRef[Tick]],
      afterRemovalLookup: Lookup[Tick],
      firstRef: ActorRef[Tick],
      secondRef: ActorRef[Tick]
  )

  final private case class ReplacementObservation(
      cleanupLog: Vector[String],
      firstAddress: ActorAddress,
      secondAddress: ActorAddress,
      staleSend: Admission,
      freshTotal: Int,
      escapedSend: Admission
  )

  private var discovered = Option.empty[DiscoveryObservation]
  private var conflictResult = Option.empty[ConflictObservation]
  private var replaceResult = Option.empty[ReplacementObservation]

  When(
    """I start a counter named {string} in an actor scope and add its reference to a directory"""
  ) { (rawName: String) =>
    import kyo.AllowUnsafe.embrace.danger
    val targetName = must(ActorName.parse(rawName))
    val otherCase = must(ActorName.parse(rawName.capitalize))
    discovered = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          Abort
            .run[StartError | ActorError] {
              Actors.scope { scope =>
                for
                  counter <- scope.start(0, name = Some(targetName))(handleTick)
                  dir = Directory.of(counter.ref)
                  foundRef <- (dir.lookup(targetName) match
                    case Lookup.Found(ref) => ref
                    case _ => Abort.fail(ActorError.Closed)
                  ): ActorRef[Tick] < Abort[ActorError]
                  _ <- foundRef.send(Tick.Bump)
                  total <- counter.ref.ask(Tick.Value.apply)
                yield DiscoveryObservation(total, dir.lookup(otherCase), counter.address.name)
              }
            }
            .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
        }
        .getOrThrow
    )
  }

  Then(
    """looking up {string} finds it, incrementing yields 1, and looking up {string} is missing"""
  ) { (expectedName: String, _: String) =>
    val name = must(ActorName.parse(expectedName))
    val obs = discovered.getOrElse(throw new AssertionError("missing discovery observation"))
    assert(obs.total == 1)
    assert(obs.otherCaseLookup == Lookup.Missing[Tick]())
    assert(obs.addressName.contains(name))
  }

  When(
    """two separate scopes each start an actor named {string} and I combine their directories"""
  ) { (rawName: String) =>
    import kyo.AllowUnsafe.embrace.danger
    val worker = must(ActorName.parse(rawName))
    conflictResult = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          Abort
            .run[StartError] {
              Actors.scope { outer =>
                for
                  first <- outer.start(0, name = Some(worker))(handleTick)
                  second <- Actors.scope { inner =>
                    inner.start(0, name = Some(worker))(handleTick).map(_.ref)
                  }
                  one = Directory.of(first.ref)
                  two = Directory.of(second)
                  combined = one + two
                  reversed = two + one
                  diff = combined - two
                  refs = combined.lookup(worker) match
                    case Lookup.Ambiguous(c) => c.refs
                    case _ => Vector.empty
                yield ConflictObservation(
                  combined = combined,
                  reversed = reversed,
                  difference = diff,
                  expectedOne = one,
                  conflictRefs = refs,
                  afterRemovalLookup = combined.remove(second).lookup(worker),
                  firstRef = first.ref,
                  secondRef = second
                )
              }
            }
            .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
        }
        .getOrThrow
    )
  }

  Then(
    """looking up {string} reports ambiguity with both addresses and removing one clears the conflict"""
  ) { (_: String) =>
    val obs = conflictResult.getOrElse(throw new AssertionError("missing conflict observation"))
    assert(obs.combined == obs.reversed && obs.difference == obs.expectedOne)
    assert(obs.firstRef.address != obs.secondRef.address)
    assert(
      obs.conflictRefs.map(_.address).toSet == Set(obs.firstRef.address, obs.secondRef.address)
    )
    assert(obs.afterRemovalLookup == Lookup.Found(obs.firstRef))
  }

  When(
    """a failed named startup runs cleanup, a live actor is replaced after closing, and its scope exits"""
  ) { () =>
    import kyo.AllowUnsafe.embrace.danger
    val counter = must(ActorName.parse("counter"))
    val unready = new RuntimeException("unready")
    replaceResult = Some(
      KyoApp.Unsafe
        .runAndBlock(10.seconds) {
          Abort
            .run[StartError | ActorError] {
              for
                log <- AtomicRef.init(Vector.empty[String])
                res <- Actors.scope { scope =>
                  for
                    failed <- Abort.run[StartError | Throwable] {
                      scope.startWith[Int, Tick](
                        setup =>
                          setup
                            .onStop(log.updateAndGet(_ :+ "init-cleanup").unit)
                            .andThen(Abort.fail(unready)),
                        name = Some(counter)
                      )((_, s, m) => handleTick(s, m))
                    }
                    _ = assert(failed.failure.contains(unready))
                    first <- scope.start(0, name = Some(counter))(handleTick)
                    oldDir = Directory.of(first.ref)
                    removedStillReserved <- Abort.run[StartError] {
                      val _ = oldDir.remove(first.ref)
                      scope.start(0, name = Some(counter))(handleTick)
                    }
                    _ = assert(removedStillReserved.failure.contains(StartError.NameInUse(counter)))
                    _ <- first.ref.send(Tick.Halt)
                    _ <- first.join
                    second <- scope.start(10, name = Some(counter))(handleTick)
                    newDir = oldDir.remove(first.ref).add(second.ref)
                    staleSend <- oldDir.resolve(first.address).get.trySend(Tick.Bump)
                    freshTotal <- newDir.resolve(second.address).get.ask(Tick.Value.apply)
                  yield (first.address, second.address, staleSend, freshTotal, newDir)
                }
                (firstAddr, secondAddr, staleSend, freshTotal, escapedDir) = res
                escapedClosed <- escapedDir.resolve(secondAddr).get.trySend(Tick.Bump)
                entries <- log.get
              yield ReplacementObservation(
                cleanupLog = entries,
                firstAddress = firstAddr,
                secondAddress = secondAddr,
                staleSend = staleSend,
                freshTotal = freshTotal,
                escapedSend = escapedClosed
              )
            }
            .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
        }
        .getOrThrow
    )
  }

  Then(
    """the name is reused with a fresh address while old directories still resolve the closed original"""
  ) { () =>
    val obs = replaceResult.getOrElse(throw new AssertionError("missing replacement observation"))
    assert(obs.cleanupLog == Vector("init-cleanup"))
    assert(obs.firstAddress != obs.secondAddress)
    assert(obs.staleSend == Admission.Closed)
    assert(obs.freshTotal == 10)
    assert(obs.escapedSend == Admission.Closed)
  }
end NamedActorSteps
