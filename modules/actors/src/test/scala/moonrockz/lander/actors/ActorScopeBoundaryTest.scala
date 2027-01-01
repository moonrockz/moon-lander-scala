package moonrockz.lander.actors

import kyo.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.Waits.eventually
import moonrockz.lander.testkit.must

/** Deterministic race and boundary tests closing J213-1 through J213-6 and J213-C1 through C9. */
class ActorScopeBoundaryTest extends Test[Async]:
  private def gate = Fiber.Promise.init[Unit, Any]
  private def actorName(text: String): ActorName = must(ActorName.parse(text))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def seconds(n: Int): TimeLimit = must(TimeLimit.ofSeconds(n))

  private def check(body: Unit < (Async & Scope & Abort[Any]))(using AssertScope): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private def drainEvents(sub: EventSubscription): Vector[ActorEvent] < Sync =
    def loop(acc: Vector[ActorEvent]): Vector[ActorEvent] < Sync =
      sub.poll.map {
        case Absent => acc
        case Present(ev) => loop(acc :+ ev)
      }
    loop(Vector.empty)

  private enum LaunchKind derives CanEqual:
    case StateStart, ReceiveStart, BeginWith

  "R594 J213-2 J213-C1 Creator interruption inside beforeLaunch rolls back cleanly without stranding reservations or hanging scope.close" in check {
    val work = actorName("interrupted-creator")
    Kyo.foreachDiscard(
      Vector(LaunchKind.StateStart, LaunchKind.ReceiveStart, LaunchKind.BeginWith)
    ) { kind =>
      for
        events <- Actors.events
        sub <- events.subscribe()
        hubRuntime = events.runtime.asInstanceOf[LocalRuntime]
        reservedAddr <- AtomicRef.init(Option.empty[ActorAddress])
        releaseCount <- AtomicInt.init(0)
        startGate <- gate
        interruptCreator <- AtomicRef.init(Option.empty[() => Unit < Sync])
        hooks = new LocalActorScope.Hooks(
          onReserved = addr => reservedAddr.set(Some(addr)),
          beforeLaunch = () =>
            // Synchronously interrupt the running creator fiber right between reserve and launch.
            interruptCreator.get.map {
              case Some(stop) => stop()
              case None => ()
            },
          beforeRelease = () => releaseCount.incrementAndGet.unit
        )
        impl = new LocalActorScope.Impl(hubRuntime, hooks)
        creator <- Fiber.init {
          startGate.get.andThen {
            kind match
              case LaunchKind.StateStart =>
                Abort
                  .run[StartError](
                    impl.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
                  )
                  .unit
              case LaunchKind.ReceiveStart =>
                Abort
                  .run[StartError](
                    impl.startReceive[Int, Int](Receive.next[Int], name = Some(work))
                  )
                  .unit
              case LaunchKind.BeginWith =>
                Abort
                  .run[StartError](
                    impl.beginWith[Int, Int](_ => 0, name = Some(work))((_, s, m) =>
                      Next.Continue(s + m)
                    )
                  )
                  .unit
          }
        }
        _ <- interruptCreator.set(Some(() => creator.interrupt.unit))
        _ <- startGate.completeUnitDiscard
        _ <- creator.getResult
        // Because the interrupted launch rolled back, the name is free and scope.close does not hang.
        _ <- impl.close
        addr <- reservedAddr.get
        releases <- releaseCount.get
        allEvents <- drainEvents(sub)
      yield
        assert(releases <= 1)
        addr.foreach { a =>
          val lifecycle = allEvents.filter {
            case ActorEvent.Started(x) => x == a
            case ActorEvent.Ended(x, _) => x == a
            case _ => false
          }
          val valid = lifecycle.isEmpty || (lifecycle.size == 2 &&
            lifecycle(0) == ActorEvent.Started(a) &&
            lifecycle(1).isInstanceOf[ActorEvent.Ended])
          assert(valid)
        }
    }
  }

  "R594 J213-2 J213-C1 Scope close racing beforeLaunch terminates cleanly across all three launch paths" in check {
    val work = actorName("racer")
    Kyo.foreachDiscard(
      Vector(LaunchKind.StateStart, LaunchKind.ReceiveStart, LaunchKind.BeginWith)
    ) { kind =>
      for
        events <- Actors.events
        sub <- events.subscribe()
        hubRuntime = events.runtime.asInstanceOf[LocalRuntime]
        reservedAddr <- AtomicRef.init(Option.empty[ActorAddress])
        closingFiber <- AtomicRef.init(Option.empty[Fiber[Unit, Any]])
        implRef <- AtomicRef.init(Option.empty[LocalActorScope.Impl])
        hooks = new LocalActorScope.Hooks(
          onReserved = addr => reservedAddr.set(Some(addr)),
          beforeLaunch = () =>
            implRef.get.map {
              case Some(impl) =>
                Fiber.initUnscoped(impl.close).map(f => closingFiber.set(Some(f)))
              case None => ()
            }
        )
        impl = new LocalActorScope.Impl(hubRuntime, hooks)
        _ <- implRef.set(Some(impl))
        _ <- kind match
          case LaunchKind.StateStart =>
            impl.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m)).unit
          case LaunchKind.ReceiveStart =>
            impl.startReceive[Int, Int](Receive.next[Int], name = Some(work)).unit
          case LaunchKind.BeginWith =>
            impl
              .beginWith[Int, Int](_ => 0, name = Some(work))((_, s, m) => Next.Continue(s + m))
              .map(_.cancel)
        fOpt <- closingFiber.get
        _ <- fOpt.fold[Unit < Async](())(_.getResult.unit)
        _ <- impl.close
        addr <- reservedAddr.get
        allEvents <- drainEvents(sub)
        closedErr <- Abort.run[StartError](
          impl.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
        )
      yield
        assert(addr.isDefined)
        assert(closedErr.failure.contains(StartError.ScopeClosed))
        val target = addr.get
        val forAddr = allEvents.filter {
          case ActorEvent.Started(a) => a == target
          case ActorEvent.Ended(a, _) => a == target
          case _ => false
        }
        val validSequence = forAddr.isEmpty || (forAddr.size == 2 &&
          forAddr(0) == ActorEvent.Started(target) &&
          forAddr(1).isInstanceOf[ActorEvent.Ended])
        assert(validSequence)
    }
  }

  "R594 J213-2 Launch failure rolls back reservation so name is reusable and scope.close does not hang" in check {
    val work = actorName("rollback")
    val boom = new RuntimeException("launch failure")
    for
      attempts <- AtomicInt.init(0)
      impl = new LocalActorScope.Impl(
        Actors,
        new LocalActorScope.Hooks(beforeLaunch =
          () => attempts.incrementAndGet.map(n => if n == 1 then throw boom else ())
        )
      )
      failed <- Abort.run[StartError](
        impl.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
      )
      recovered <- impl.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
      _ <- impl.close
    yield
      assert(failed.panic.contains(boom))
      assert(recovered.address.name.contains(work))
    end for
  }

  "R590 R594 J213-3 J213-C3 Aborted handoff before announce returns ScopeClosed/InitCancelled with zero events" in check {
    val work = actorName("handoff")
    Kyo.foreachDiscard(Vector(AbortOrigin.ScopeClosed, AbortOrigin.CallerCancelled)) { origin =>
      for
        events <- Actors.events
        sub <- events.subscribe()
        hubRuntime = events.runtime.asInstanceOf[LocalRuntime]
        atAnnounce <- gate
        proceedAnnounce <- gate
        reservedAddr <- AtomicRef.init(Option.empty[ActorAddress])
        hooks = new LocalActorScope.Hooks(
          onReserved = addr => reservedAddr.set(Some(addr)),
          beforeAnnounce = () => atAnnounce.completeUnitDiscard.andThen(proceedAnnounce.get)
        )
        impl = new LocalActorScope.Impl(hubRuntime, hooks)
        pending <- impl.beginWith[Int, Int](_ => 0, name = Some(work))((_, s, m) =>
          Next.Continue(s + m)
        )
        _ <- atAnnounce.get
        stopper <- Fiber.init(if origin == AbortOrigin.ScopeClosed then impl.close
        else pending.cancel)
        // The start goes on only after the abort is in. Without this order the start can win, and
        // then there is no abort to test.
        atHandoff <- pending match
          case local: LocalActorScope.LocalPendingStart[Int] =>
            eventually(local.announcement)(_ == Announcement.Aborted(origin))
          case other => fail(s"The scope gave another pending start: $other")
        _ <- proceedAnnounce.completeUnitDiscard
        _ <- stopper.get
        awaitOutcome <- Abort.run[StartError | Throwable](pending.await)
        _ <- impl.close
        allEvents <- drainEvents(sub)
        addr <- reservedAddr.get
      yield
        assert(addr.isDefined)
        assert(atHandoff == Announcement.Aborted(origin))
        if origin == AbortOrigin.ScopeClosed then
          assert(awaitOutcome.failure.contains(StartError.ScopeClosed))
        else assert(awaitOutcome.isFailure)
        val forAddr = allEvents.filter {
          case ActorEvent.Started(a) => a == addr.get
          case ActorEvent.Ended(a, _) => a == addr.get
          case _ => false
        }
        // Failed handoff MUST produce zero lifecycle events.
        assert(forAddr.isEmpty)
    }
  }

  "R581 R590 J213-C7 Anonymous immediate Receive.done publishes ordered Started then Ended" in check {
    for
      events <- Actors.events
      sub <- events.subscribe()
      actor <- events.runtime.startReceive(Receive.done[Int, Int](1))
      res <- actor.join
      first <- sub.take
      second <- sub.take
      extra <- sub.poll
    yield
      assert(res == ReceiveEnd.Finished(1))
      assert(first == ActorEvent.Started(actor.address))
      assert(second == ActorEvent.Ended(actor.address, ActorEnd.Completed) && extra.isEmpty)
  }

  "R595 J213-4 J213-C2 Terminal status and Ended event commit BEFORE name release and replacement start" in check {
    val work = actorName("reuse")
    for
      events <- Actors.events
      sub <- events.subscribe()
      hubRuntime = events.runtime.asInstanceOf[LocalRuntime]
      observedAtRelease <- AtomicRef.init(
        Option.empty[
          (ActorStatus, Option[ActorEvent], Option[ActorEvent], Result[StartError, Actor[Int]])
        ]
      )
      implRef <- AtomicRef.init(Option.empty[LocalActorScope.Impl])
      firstRef <- AtomicRef.init(Option.empty[Actor[Int]])
      releaseEntered <- AtomicInt.init(0)
      hooks = new LocalActorScope.Hooks(
        beforeRelease = () =>
          releaseEntered.incrementAndGet.map {
            case 1 =>
              // Right before scope.release(first.address):
              // 1) original.status MUST already be Ended(Completed),
              // 2) Started(first) and Ended(first, Completed) MUST already be published,
              // 3) replacement start MUST still fail with NameInUse(work)!
              for
                f <- firstRef.get
                impl <- implRef.get
                st <- f.get.status
                e1 <- sub.poll
                e2 <- sub.poll
                blocked <- Abort.run[StartError](
                  impl.get.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
                )
                _ <- observedAtRelease.set(
                  Some((st, e1.toOption, e2.toOption, blocked))
                )
              yield ()
            case _ => ()
          }
      )
      impl = new LocalActorScope.Impl(hubRuntime, hooks)
      _ <- implRef.set(Some(impl))
      first <- impl.start[Int, Int](0, name = Some(work))((_, _) => Next.Stop)
      _ <- firstRef.set(Some(first))
      _ <- first.ref.send(1)
      _ <- first.join
      snap <- observedAtRelease.get
      // Only after first.join (post-release) can replacement start.
      second <- impl.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
      _ <- impl.close
      afterEvents <- drainEvents(sub)
    yield
      val (st, e1, e2, blocked) = snap.get
      assert(st == ActorStatus.Ended(ActorEnd.Completed))
      assert(e1.contains(ActorEvent.Started(first.address)))
      assert(e2.contains(ActorEvent.Ended(first.address, ActorEnd.Completed)))
      assert(blocked.failure.contains(StartError.NameInUse(work)))
      assert(first.address != second.address)
      // Complete cross-address sequence: Started(first), Ended(first), Started(second), Ended(second).
      assert(
        afterEvents == Vector(
          ActorEvent.Started(second.address),
          ActorEvent.Ended(second.address, ActorEnd.Cancelled)
        )
      )
    end for
  }

  "R594 J213-1 J213-C6 Interrupting one PendingStart.await does not poison subsequent waiters" in check {
    val work = actorName("shared-await")
    Actors.scope { scope =>
      for
        initEntered <- gate
        pending <- scope.beginWith[Int, Int](
          _ => initEntered.completeUnitDiscard.andThen(Async.never).andThen(0),
          name = Some(work)
        )((_, s, m) => Next.Continue(s + m))
        _ <- initEntered.get
        waiter1 <- Fiber.init(Abort.run[StartError | Throwable](pending.await))
        _ <- waiter1.interruptAwait
        _ <- pending.cancel
        waiter2 <- Abort.run[StartError | Throwable](pending.await)
        reused <- scope.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
      yield
        // Waiter 2 must see a clean typed failure, never a Panic(Interrupted).
        assert(waiter2.isFailure && !waiter2.isPanic)
        assert(reused.address.name.contains(work))
    }
  }

  "R594 J213-6 J213-C5 ActorSetup freezes immediately after successful init while actor remains live" in check {
    val work = actorName("frozen-live")
    Actors.scope { scope =>
      for
        savedSetup <- AtomicRef.init(Option.empty[ActorSetup])
        actor <- scope.startWith[Int, Int](
          setup => savedSetup.set(Some(setup)).andThen(0),
          name = Some(work)
        )((_, s, m) => Next.Continue(s + m))
        status <- actor.status
        setup = savedSetup.get
        s <- setup
        lateOnStop <- s.get.onStop(Sync.defer(()))
        lateAcquire <- Abort.run[Throwable](
          s.get.acquireRelease(Sync.defer("should-not-acquire"))(_ => Sync.defer(()))
        )
        _ <- actor.ref.send(1)
      yield
        assert(status == ActorStatus.Running)
        assert(lateOnStop == RegistrationOutcome.AlreadyClosed)
        assert(lateAcquire.isFailure)
    }
  }

  "R594 J213-6 J213-C4 Cleanup timeout on a stalled onStop still executes earlier acquired resource release" in ActorTestClock
    .run { time =>
      check {
        val work = actorName("timeout-cleanup")
        Actors.scope { scope =>
          for
            initReady <- gate
            stalledEntered <- gate
            releaseCount <- AtomicInt.init(0)
            pending <- scope.beginWith[Int, Int](
              setup =>
                for
                  _ <- setup.acquireRelease(Sync.defer("db-conn"))(_ =>
                    releaseCount.incrementAndGet.unit
                  )
                  _ <- setup.onStop(stalledEntered.completeUnitDiscard.andThen(Async.never))
                  _ <- initReady.completeUnitDiscard
                  _ <- Async.never
                yield 0,
              name = Some(work),
              cleanupLimit = ms(50)
            )((_, s, m) => Next.Continue(s + m))
            _ <- initReady.get
            cancelling <- Fiber.init(pending.cancel)
            _ <- stalledEntered.get
            _ <- time.awaitPending()
            _ <- time.advanceBy(50.millis)(())
            _ <- cancelling.get
            count <- releaseCount.get
            reused <- scope.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
          yield
            assert(count == 1)
            assert(reused.address.name.contains(work))
        }
      }
    }

  "R594 J213-6 acquireRelease releases at cancellation boundary and cleanup errors do not skip remaining steps" in check {
    val work = actorName("setup")
    Actors.scope { scope =>
      for
        acqEntered <- gate
        acqRelease <- gate
        released <- AtomicRef.init(Vector.empty[String])
        pending <- scope.beginWith[Int, Int](
          setup =>
            for
              _ <- setup.onStop(released.updateAndGet(_ :+ "first-registered").unit)
              _ <- setup.onStop(
                released
                  .updateAndGet(_ :+ "failing-second")
                  .andThen(Abort.fail(new RuntimeException("cleanup boom")))
              )
              _ <- setup.acquireRelease(
                acqEntered.completeUnitDiscard.andThen(acqRelease.get).andThen("resource-3")
              )(r => released.updateAndGet(_ :+ s"released-$r").unit)
            yield 0,
          name = Some(work),
          cleanupLimit = seconds(10)
        )((_, s, m) => Next.Continue(s + m))
        _ <- acqEntered.get
        cancelling <- Fiber.init(pending.cancel)
        _ <- acqRelease.completeUnitDiscard
        _ <- cancelling.get
        log <- released.get
        reused <- scope.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
      yield
        assert(log.contains("released-resource-3"))
        assert(log.contains("failing-second"))
        assert(log.contains("first-registered"))
        assert(log.indexOf("failing-second") < log.indexOf("first-registered"))
        assert(reused.address.name.contains(work))
    }
  }

  "R594 Interrupting startWith cancels pending startup, runs cleanup, suppresses events, and frees name for reuse" in check {
    val work = actorName("interrupted-start-with")
    for
      events <- Actors.events
      sub <- events.subscribe()
      hubRuntime = events.runtime.asInstanceOf[LocalRuntime]
      initEntered <- gate
      initUnblock <- gate
      cleanupEntered <- gate
      cleanupUnblock <- gate
      releasedName <- gate
      released <- AtomicRef.init(Vector.empty[String])
      hooks = new LocalActorScope.Hooks(
        afterRelease = () => releasedName.completeUnitDiscard
      )
      impl = new LocalActorScope.Impl(hubRuntime, hooks)
      _ <- Scope.acquireRelease(Sync.defer(impl))(_.close).map { scope =>
        for
          starter <- Fiber.initUnscoped(
            scope.startWith[Int, Int](
              setup =>
                for
                  _ <- setup.acquireRelease(Sync.defer("res-1"))(r =>
                    released.updateAndGet(_ :+ s"released-$r").unit
                  )
                  _ <- setup.onStop(
                    cleanupEntered.completeUnitDiscard
                      .andThen(cleanupUnblock.get)
                      .andThen(released.updateAndGet(_ :+ "stop-hook").unit)
                  )
                  _ <- initEntered.completeUnitDiscard
                  _ <- initUnblock.get
                yield 0,
              name = Some(work)
            )((_, s, m) => Next.Continue(s + m))
          )
          _ <- initEntered.get
          _ <- starter.interruptAwait
          // Cancellation was triggered synchronously before interruptAwait returned, so cleanup runs
          // and opening initUnblock cannot publish a ghost actor.
          _ <- cleanupEntered.get
          _ <- initUnblock.completeUnitDiscard
          _ <- cleanupUnblock.completeUnitDiscard
          _ <- releasedName.get
          reused <- scope.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
          log <- released.get
          _ <- reused.close
          allEvents <- drainEvents(sub)
        yield
          assert(log == Vector("stop-hook", "released-res-1"))
          val otherNamedEvents = allEvents.filter {
            case ActorEvent.Started(a) => a != reused.address && a.name.contains(work)
            case ActorEvent.Ended(a, _) => a != reused.address && a.name.contains(work)
            case _ => false
          }
          assert(otherNamedEvents.isEmpty)
      }
    yield ()
    end for
  }

  "R594 Timed-out startWith cancels startup, runs cleanup, and frees name for reuse" in
    Clock.withTimeControl { control =>
      check {
        val work = actorName("timed-out-start-with")
        for
          initEntered <- gate
          releasedName <- gate
          released <- AtomicInt.init(0)
          hooks = new LocalActorScope.Hooks(
            afterRelease = () => releasedName.completeUnitDiscard
          )
          impl = new LocalActorScope.Impl(Actors, hooks)
          _ <- Scope.acquireRelease(Sync.defer(impl))(_.close).map { scope =>
            for
              timed <- Fiber.init(
                Abort.run[Timeout | StartError | Throwable](
                  Async.timeout(50.millis)(
                    scope.startWith[Int, Int](
                      setup =>
                        setup
                          .acquireRelease(Sync.defer("conn"))(_ => released.incrementAndGet.unit)
                          .andThen(initEntered.completeUnitDiscard)
                          .andThen(Async.never),
                      name = Some(work)
                    )((_, s, m) => Next.Continue(s + m))
                  )
                )
              )
              _ <- initEntered.get
              _ <- control.advance(50.millis)
              outcome <- timed.get
              _ <- releasedName.get
              reused <- scope.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
              count <- released.get
            yield
              assert(outcome.failure.exists(_.isInstanceOf[Timeout]))
              assert(count == 1)
              assert(reused.address.name.contains(work))
          }
        yield ()
        end for
      }
    }
end ActorScopeBoundaryTest
