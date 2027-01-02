package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** Public black-box conformance suite for named actors, actor scopes, and typed directories. */
abstract class DirectoryContract extends Test[Async]:
  def runtime: ScopeRuntime & ActorPlatform

  private[tck] def check(body: Unit < (Async & Scope & Abort[Any]))(using
      AssertScope
  ): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private[tck] def actorName(text: String): ActorName = must(ActorName.parse(text))
  private[tck] def gate = Fiber.Promise.init[Unit, Any]
  private[tck] def seconds(n: Int) = must(TimeLimit.ofSeconds(n))

  private[tck] enum CounterMessage:
    case Increment
    case Read(reply: Reply[Int])
    case Halt

  private[tck] def handleCounter(
      count: Int,
      message: CounterMessage
  ): Next[Int] < (Async & Abort[Throwable]) =
    message match
      case CounterMessage.Increment => Next.Continue(count + 1)
      case CounterMessage.Read(reply) => reply.send(count).andThen(Next.Continue(count))
      case CounterMessage.Halt => Next.Stop

  final private case class Unready(detail: String) extends Exception(detail)

  "R590 R591 R593 Discover a named actor and check case-sensitive lookup" in check {
    runtime.scope { scope =>
      val counter = actorName("counter")
      val upper = actorName("Counter")
      for
        actor <- scope.start(0, name = Some(counter))(handleCounter)
        counters = Directory.of(actor.ref)
        found = counters.lookup(counter)
        missing = counters.lookup(upper)
        exact = counters.resolve(actor.address)
        _ <- found match
          case Lookup.Found(entry) => entry.send(CounterMessage.Increment)
          case Lookup.Missing() => fail("lookup returned Missing")
          case Lookup.Ambiguous(_) => fail("lookup returned Ambiguous")
        total <- exact match
          case Some(ref) => ref.ask(CounterMessage.Read.apply)
          case None => fail("exact resolve returned None")
      yield
        assert(total == 1)
        assert(missing == Lookup.Missing[CounterMessage]())
        assert(actor.address.name.contains(counter))
        assert(actor.address.toString.endsWith("(counter)"))
      end for
    }
  }

  "R590 Observed named actor lifecycle emits Started then Ended with ActorName" in check {
    for
      events <- runtime.events
      sub <- events.subscribe()
      counterName = actorName("counter")
      addr <- events.runtime.scope { scope =>
        for
          actor <- scope.start(0, name = Some(counterName))(handleCounter)
          _ <- actor.ref.send(CounterMessage.Halt)
          end <- actor.join
        yield
          assert(end == ActorEnd.Completed)
          actor.address
      }
      first <- sub.take
      second <- sub.take
      extra <- sub.poll
    yield
      assert(addr.name.contains(counterName))
      assert(first == ActorEvent.Started(addr))
      assert(second == ActorEvent.Ended(addr, ActorEnd.Completed) && extra.isEmpty)
  }

  "R590 R591 R593 R600 Wrong discovery protocol and constructor boundaries fail compilation in TCK package" in {
    import scala.compiletime.testing.typeChecks
    assert(typeChecks("""
      import moonrockz.lander.actors.*
      def ok(dir: Directory[Int], name: ActorName): Lookup[Int] = dir.lookup(name)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def wrongProtocol(dir: Directory[Int], name: ActorName): ActorRef[String] =
        dir.lookup(name) match
          case Lookup.Found(ref) => ref
          case _ => ???
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val raw: ActorName = "counter"
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def forgeAddress(existing: ActorAddress): ActorAddress =
        new ActorAddress(existing.id, None)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      def forgeConflict(name: ActorName): NameConflict[String] =
        new NameConflict[String](name, Vector.empty)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val bad = new InvalidActorName("worker", NameRule.Empty)
    """))
    assert(!typeChecks("""
      import moonrockz.lander.actors.*
      val bad = new InvalidCodePoint(65)
    """))
  }

  "R591 Valid names and boundaries, invalid names, and case-sensitive reservations" in check {
    val longest = "a" * 128
    for text <- Vector("a", "worker-17", "counter.total", "Snake_case", longest) do
      assert(ActorName.parse(text).exists(_.value == text))

    val invalidInputs = Vector(
      ("", NameRule.Empty),
      ("9counter", NameRule.FirstNotLetter(CodePoint.fromChar('9'))),
      ("counter/total", NameRule.InvalidCharacter(CodePoint.fromChar('/'))),
      ("zähler", NameRule.InvalidCharacter(CodePoint.fromChar('ä'))),
      ("two words", NameRule.InvalidCharacter(CodePoint.fromChar(' '))),
      ("a" * 129, NameRule.TooLong),
      ("9" + ("a" * 128), NameRule.TooLong),
      ("a\uD83D\uDE00", NameRule.InvalidCharacter(must(CodePoint.of(0x1f600))))
    )
    for (text, expectedRule) <- invalidInputs do
      ActorName.parse(text) match
        case Result.Failure(InvalidActorName(input, rule)) =>
          assert(input == text && rule == expectedRule)
        case other => fail(s"expected failure for $text, got $other")

    runtime.scope { scope =>
      val upper = actorName("Counter")
      val lower = actorName("counter")
      for
        u <- scope.start(0, name = Some(upper))(handleCounter)
        l <- scope.start(0, name = Some(lower))(handleCounter)
        dir = Directory.of(u.ref)
      yield
        assert(dir.lookup(lower) == Lookup.Missing[CounterMessage]())
        assert(dir.add(l.ref).lookup(lower) == Lookup.Found(l.ref))
        assert(u.address.name.contains(upper) && u.address.toString.endsWith("(Counter)"))
    }
  }

  "R592 R593 R600 Same name in separate directories, distinct scopes, and explicit ambiguity" in check {
    val worker = actorName("worker")
    for
      pair <- runtime.scope { outer =>
        for
          first <- outer.start(0, name = Some(worker))(handleCounter)
          second <- runtime.scope { inner =>
            inner.start(0, name = Some(worker))(handleCounter).map(_.ref)
          }
        yield (first.ref, second)
      }
      (first, second) = pair
      dirOne = Directory.of(first)
      dirTwo = Directory.of(second)
      combined = dirOne + dirTwo
      reversed = dirTwo + dirOne
    yield
      assert(first.address != second.address)
      assert(
        first.address.toString.endsWith("(worker)") && second.address.toString.endsWith("(worker)")
      )
      assert(dirOne.lookup(worker) == Lookup.Found(first))
      assert(dirTwo.lookup(worker) == Lookup.Found(second))
      assert(combined == reversed && combined.hashCode == reversed.hashCode)
      combined.lookup(worker) match
        case Lookup.Ambiguous(conflict) =>
          assert(conflict.name == worker)
          assert(conflict.refs.map(_.address).toSet == Set(first.address, second.address))
        case other => fail(s"expected Ambiguous, got $other")
      assert(combined.resolve(first.address).map(_.address).contains(first.address))
      assert(combined.resolve(second.address).map(_.address).contains(second.address))
      assert(combined.remove(second).lookup(worker) == Lookup.Found(first))
      assert((combined + Directory.of(first)).lookup(worker).isInstanceOf[Lookup.Ambiguous[?]])
    end for
  }

  "R593 Anonymous actor identity shares one address without a name" in check {
    runtime.scope { scope =>
      for
        actor <- scope.start(0)(handleCounter)
        recv <- scope.startReceive(Receive.done[Int, Int](7))
        first = actor.ref
        copy = first
      yield
        assert(actor.address == first.address && first.address == copy.address)
        assert(actor.address.name.isEmpty && actor.address.toString.startsWith("actor#"))
        assert(!actor.address.toString.contains("("))
        assert(recv.address == recv.ref.address && recv.address != actor.address)
    }
  }

  "R597 R598 R599 R602 Immutable preservation, anonymous member, operators, and 16-subset laws" in check {
    runtime.scope { scope =>
      for
        a <- scope.start(0)(handleCounter).map(_.ref)
        b <- scope.start(0)(handleCounter).map(_.ref)
        c <- scope.start(0)(handleCounter).map(_.ref)
        d <- scope.start(0)(handleCounter).map(_.ref)
        namedActor <- scope.start(0, name = Some(actorName("counter")))(handleCounter)
        anonDir = Directory.empty[CounterMessage].add(a)
        original = Directory.of(a)
        both = original.add(b)
        onlyB = both.remove(a)
        dupNamed = Directory.of(namedActor.ref) + Directory.of(namedActor.ref)
      yield
        assert(anonDir.resolve(a.address).contains(a))
        assert(original.size.value == 1 && both.size.value == 2 && onlyB.size.value == 1)
        assert(original.resolve(a.address).contains(a) && onlyB.resolve(a.address).isEmpty)
        assert(
          dupNamed.size.value == 1 && dupNamed.lookup(actorName("counter")) == Lookup.Found(
            namedActor.ref
          )
        )

        // Exhaustive 16-subset matrix from pinned directory_test.mbt.
        val refs = Vector(a, b, c, d)
        val all = (0 until 16).toVector.map { mask =>
          (0 until 4).foldLeft(Directory.empty[CounterMessage]) { (dir, bit) =>
            if ((mask >> bit) & 1) == 1 then dir.add(refs(bit)) else dir
          }
        }
        val empty = Directory.empty[CounterMessage]
        for x <- all do
          assert((empty + x) == x && (x + empty) == x && (x + x) == x)
          assert((x - empty) == x && (x - x) == empty)
          for entry <- refs do
            assert(x.add(entry) == (x + Directory.of(entry)))
            assert(x.add(entry).add(entry) == x.add(entry))
            assert(x.remove(entry).remove(entry) == x.remove(entry))
            assert(x.remove(entry).resolve(entry.address).isEmpty)
          for y <- all do
            assert((x + y) == (y + x))
            for z <- all do
              assert(((x + y) + z) == (x + (y + z)))
              assert(((x + y) - z) == ((x - z) + (y - z)))
        // Inputs were not mutated.
        assert(all.map(_.size.value) == Vector(0, 1, 1, 2, 1, 2, 2, 3, 1, 2, 2, 3, 2, 3, 3, 4))
    }
  }

  "R595 R596 R599 Replacement with the same name, stale refs, and close after lookup" in check {
    runtime.scope { scope =>
      val counter = actorName("counter")
      for
        old <- scope.start(0, name = Some(counter))(handleCounter)
        dup <- Abort.run[StartError](scope.start(0, name = Some(counter))(handleCounter))
        oldDir = Directory.of(old.ref)
        lookedUp <- (oldDir.lookup(counter) match
          case Lookup.Found(ref) => ref
          case other => fail(s"expected Found, got $other")
        ): ActorRef[CounterMessage] < Any
        _ <- old.ref.send(CounterMessage.Halt)
        _ <- old.join
        closedTry <- lookedUp.trySend(CounterMessage.Increment)
        closedSend <- Abort.run[ActorError](lookedUp.send(CounterMessage.Increment))
        replacement <- scope.start(10, name = Some(counter))(handleCounter)
        bothDir = oldDir.add(replacement.ref)
        newDir = bothDir.remove(old.ref)
        staleResolve = oldDir.resolve(old.address)
        staleSend <- Abort.run[ActorError](staleResolve.get.send(CounterMessage.Increment))
        freshTotal <- replacement.ref.ask(CounterMessage.Read.apply)
      yield
        assert(dup.failure.contains(StartError.NameInUse(counter)))
        assert(closedTry == Admission.Closed && closedSend.failure.contains(ActorError.Closed))
        assert(replacement.address != old.address)
        assert(oldDir.lookup(counter) == Lookup.Found(old.ref))
        assert(bothDir.lookup(counter).isInstanceOf[Lookup.Ambiguous[?]])
        assert(newDir.lookup(counter) == Lookup.Found(replacement.ref))
        assert(newDir.resolve(old.address).isEmpty)
        assert(staleResolve.contains(old.ref) && staleSend.failure.contains(ActorError.Closed))
        assert(freshTotal == 10)
      end for
    }
  }

  "R595 Closing actor still owns resources until async cleanup finishes" in check {
    val counter = actorName("counter")
    runtime.scope { scope =>
      for
        cleaning <- gate
        release <- gate
        cleanup = ActorCleanup.Within(
          seconds(10),
          () => cleaning.completeUnitDiscard.andThen(release.get)
        )
        old <- scope.start(0, name = Some(counter), cleanup = cleanup)(handleCounter)
        dir = Directory.of(old.ref)
        _ <- old.close
        _ <- cleaning.get
        during <- Abort.run[StartError](scope.start(0, name = Some(counter))(handleCounter))
        _ <- release.completeUnitDiscard
        _ <- old.join
        replacement <- scope.start(0, name = Some(counter))(handleCounter)
        staleTry <- dir.resolve(old.address).get.trySend(CounterMessage.Increment)
      yield
        assert(during.failure.contains(StartError.NameInUse(counter)))
        assert(dir.size.value == 1 && dir.lookup(counter) == Lookup.Found(old.ref))
        assert(replacement.address != old.address && staleTry == Admission.Closed)
    }
  }

  "R596 R601 Directory operations preserve actor lifetimes, reservations, and escaped usability" in check {
    val worker = actorName("worker")
    for
      escaped <- runtime.scope { outer =>
        for
          live <- outer.start(0, name = Some(worker))(handleCounter)
          copy = live.ref
          removed = Directory.of(live.ref).remove(live.ref)
          _ <- copy.send(CounterMessage.Increment)
          total <- copy.ask(CounterMessage.Read.apply)
          stillReserved <- Abort.run[StartError](outer.start(0, name = Some(worker))(handleCounter))
          gone <- runtime.scope { inner =>
            inner.start(0)(handleCounter).map(_.ref)
          }
          composed = Directory.of(live.ref).add(gone)
          goneClosed <- Abort.run[ActorError](
            composed.resolve(gone.address).get.send(CounterMessage.Increment)
          )
          _ <- live.ref.send(CounterMessage.Increment)
          total2 <- live.ref.ask(CounterMessage.Read.apply)
        yield
          assert(removed.size == ActorCount.zero && total == 1 && total2 == 2)
          assert(stillReserved.failure.contains(StartError.NameInUse(worker)))
          assert(composed.size.value == 2 && goneClosed.failure.contains(ActorError.Closed))
          (composed, live.address, live.ref)
      }
      (saved, liveAddr, liveRef) = escaped
      afterExitTry <- liveRef.trySend(CounterMessage.Increment)
      resolvedClosed <- saved.resolve(liveAddr).get.trySend(CounterMessage.Increment)
    yield
      assert(saved.size.value == 2)
      assert(saved.lookup(worker) == Lookup.Found(liveRef))
      assert(afterExitTry == Admission.Closed && resolvedClosed == Admission.Closed)
    end for
  }

  private enum ConcurrentStartOutcome derives CanEqual:
    case Started, DuplicateName, Unexpected

  "R594 Concurrent duplicate starts run only one initializer" in check {
    val counter = actorName("counter")
    for
      initializers <- AtomicInt.init(0)
      outcomes <- runtime.scope { scope =>
        def create: ConcurrentStartOutcome < Async =
          Abort
            .run[StartError | Throwable] {
              scope.startWith[Int, CounterMessage](
                _ =>
                  initializers.incrementAndGet
                    .andThen(Fiber.use[Nothing, Unit, Any, Any](Async.defer(()))(_.get))
                    .andThen(0),
                name = Some(counter)
              )((_, s, m) => handleCounter(s, m))
            }
            .map {
              case Result.Success(_) => ConcurrentStartOutcome.Started
              case Result.Failure(StartError.NameInUse(taken)) if taken == counter =>
                ConcurrentStartOutcome.DuplicateName
              case _ => ConcurrentStartOutcome.Unexpected
            }

        for
          first <- Fiber.init(create)
          second <- Fiber.init(create)
          a <- first.get
          b <- second.get
        yield Vector(a, b)
      }
      count <- initializers.get
    yield
      assert(
        outcomes.contains(ConcurrentStartOutcome.Started) &&
          outcomes.contains(ConcurrentStartOutcome.DuplicateName)
      )
      assert(count == 1)
    end for
  }

  "R594 Initialization still running blocks same and different protocol without running initializer" in check {
    val counter = actorName("counter")
    runtime.scope { scope =>
      for
        entered <- gate
        release <- gate
        otherInit <- AtomicInt.init(0)
        pending <- scope.beginWith[Int, CounterMessage](
          _ => entered.completeUnitDiscard.andThen(release.get).andThen(0),
          name = Some(counter)
        )((_, s, m) => handleCounter(s, m))
        _ <- entered.get
        sameProto <- Abort.run[StartError](scope.start(0, name = Some(counter))(handleCounter))
        diffProto <- Abort.run[StartError | Throwable](
          scope.startWith[String, String](
            _ => otherInit.incrementAndGet.andThen(""),
            name = Some(counter)
          )((_, s, _) => Next.Continue(s))
        )
        _ <- release.completeUnitDiscard
        started <- pending.await
        _ <- started.ref.send(CounterMessage.Increment)
        total <- started.ref.ask(CounterMessage.Read.apply)
        ran <- otherInit.get
      yield
        assert(sameProto.failure.contains(StartError.NameInUse(counter)))
        assert(diffProto.failure.contains(StartError.NameInUse(counter)))
        assert(ran == 0 && total == 1)
    }
  }

  "R594 Failed named startup runs LIFO cleanup before reporting cause and permits immediate reuse" in check {
    val counter = actorName("counter")
    for
      events <- runtime.events
      sub <- events.subscribe()
      log <- AtomicRef.init(Vector.empty[String])
      _ <- events.runtime.scope { scope =>
        for
          failed <- Abort.run[StartError | Throwable] {
            scope.startWith[Int, CounterMessage](
              setup =>
                for
                  r1 <- setup.onStop(log.updateAndGet(_ :+ "cleanup-1").unit)
                  r2 <- setup.onStop(
                    Fiber
                      .use[Nothing, Unit, Any, Any](Async.defer(()))(_.get)
                      .andThen(log.updateAndGet(_ :+ "cleanup-2").unit)
                  )
                  _ = assert(
                    r1 == RegistrationOutcome.Registered && r2 == RegistrationOutcome.Registered
                  )
                  _ <- Abort.fail(Unready("not ready"))
                yield 0,
              name = Some(counter)
            )((_, s, m) => handleCounter(s, m))
          }
          _ <- log.updateAndGet(_ :+ "start-again")
          again <- scope.start(0, name = Some(counter))(handleCounter)
          _ <- again.ref.send(CounterMessage.Increment)
          total <- again.ref.ask(CounterMessage.Read.apply)
          ev <- sub.take
        yield
          assert(failed.failure.contains(Unready("not ready")))
          assert(total == 1)
          // Only the second (successful) actor published Started; failed init published nothing.
          assert(ev == ActorEvent.Started(again.address))
      }
      entries <- log.get
    yield assert(entries == Vector("cleanup-2", "cleanup-1", "start-again"))
    end for
  }

  "R594 J213-1 PendingStart.cancel holds until gated cleanup finishes and releases name for reuse" in check {
    val counter = actorName("counter")
    for
      events <- runtime.events
      sub <- events.subscribe()
      cleanupCount <- AtomicInt.init(0)
      _ <- events.runtime.scope { scope =>
        for
          initializing <- gate
          cleanupStarted <- gate
          releaseCleanup <- gate
          pending <- scope.beginWith[Int, CounterMessage](
            setup =>
              for
                _ <- setup.acquireRelease(Sync.defer("res")) { _ =>
                  cleanupStarted.completeUnitDiscard
                    .andThen(releaseCleanup.get)
                    .andThen(cleanupCount.incrementAndGet.unit)
                }
                _ <- initializing.completeUnitDiscard
                _ <- Async.never
              yield 0,
            name = Some(counter)
          )((_, s, m) => handleCounter(s, m))
          _ <- initializing.get
          cancelling <- Fiber.init(pending.cancel)
          _ <- cleanupStarted.get
          stillPending <- cancelling.poll
          duringCleanup <- Abort.run[StartError](
            scope.start(0, name = Some(counter))(handleCounter)
          )
          _ <- releaseCleanup.completeUnitDiscard
          _ <- cancelling.get
          noEvents <- sub.poll
          again <- scope.start(0, name = Some(counter))(handleCounter)
          _ <- again.ref.send(CounterMessage.Increment)
          total <- again.ref.ask(CounterMessage.Read.apply)
        yield
          assert(stillPending.isEmpty)
          assert(duringCleanup.failure.contains(StartError.NameInUse(counter)))
          assert(noEvents.isEmpty)
          assert(total == 1)
      }
      cleaned <- cleanupCount.get
    yield assert(cleaned == 1)
    end for
  }

  "R594 Escaped actor scope rejects start, startReceive, and beginWith with ScopeClosed" in check {
    val counter = actorName("counter")
    for
      escaped <- runtime.scope(s => Sync.defer(s))
      initRan <- AtomicInt.init(0)
      r1 <- Abort.run[StartError](escaped.start(0, name = Some(counter))(handleCounter))
      r2 <- Abort.run[StartError](
        escaped.startReceive(Receive.done[Int, Int](1), name = Some(counter))
      )
      r3 <- Abort.run[StartError](
        escaped.beginWith[Int, CounterMessage](
          _ => initRan.incrementAndGet.andThen(0),
          name = Some(counter)
        )((_, s, m) => handleCounter(s, m))
      )
      ran <- initRan.get
    yield
      assert(r1.failure.contains(StartError.ScopeClosed))
      assert(r2.failure.contains(StartError.ScopeClosed))
      assert(r3.failure.contains(StartError.ScopeClosed))
      assert(ran == 0)
    end for
  }

  "R602 J213-10 Cross-compiled guide examples execute with expected semantics" in check {
    for
      discovered <- DirectoryGuideExamples.discoverCounter(runtime)
      composed <- DirectoryGuideExamples.composeDirectories(runtime)
      replaced <- DirectoryGuideExamples.replaceCounter(runtime)
    yield
      assert(discovered == 1)
      assert(composed == (ActorCount.sizeOf(List(1, 2)), ActorCount.sizeOf(List(1, 2, 3)), true))
      assert(replaced == (true, Admission.Closed, 10))
  }
end DirectoryContract
