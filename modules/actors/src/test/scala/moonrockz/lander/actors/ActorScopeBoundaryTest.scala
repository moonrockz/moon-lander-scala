package moonrockz.lander.actors

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** Deterministic race and boundary tests closing J213-1 through J213-6 and J213-C1 through C9. */
class ActorScopeBoundaryTest extends Test[Async]:
  private def gate = Fiber.Promise.init[Unit, Any]
  private def awaitUntil(cond: Boolean < Sync): Unit < Async =
    cond.map {
      case true => ()
      case false => Clock.let(Clock.live)(Async.sleep(1.milli)).andThen(awaitUntil(cond))
    }
  private def actorName(text: String): ActorName = must(ActorName.parse(text))
  private def ms(n: Int): TimeLimit = must(TimeLimit.ofMillis(n))
  private def seconds(n: Int): TimeLimit = must(TimeLimit.ofSeconds(n))
  private def onStop(cleanup: => Unit < (Async & Abort[Throwable])): ActorCleanup =
    ActorCleanup.Within(ActorCleanup.defaultLimit, () => cleanup)
  private def liftStart[A](effect: A < (Sync & Abort[StartError])): A < (Sync & Abort[Throwable]) =
    Abort
      .run[StartError](effect)
      .map(_.foldError(identity, err => Abort.fail(new IllegalStateException(err.toString))))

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
        stopRequested <- gate
        reservedAddr <- AtomicRef.init(Option.empty[ActorAddress])
        hooks = new LocalActorScope.Hooks(
          onReserved = addr => reservedAddr.set(Some(addr)),
          beforeAnnounce = () => atAnnounce.completeUnitDiscard.andThen(proceedAnnounce.get),
          afterStopRequested = () => stopRequested.completeUnitDiscard
        )
        impl = new LocalActorScope.Impl(hubRuntime, hooks)
        pending <- impl.beginWith[Int, Int](_ => 0, name = Some(work))((_, s, m) =>
          Next.Continue(s + m)
        )
        _ <- atAnnounce.get
        stopper <- Fiber.init(if origin == AbortOrigin.ScopeClosed then impl.close
        else pending.cancel)
        _ <- stopRequested.get
        _ <- proceedAnnounce.completeUnitDiscard
        _ <- stopper.get
        awaitOutcome <- Abort.run[StartError | Throwable](pending.await)
        _ <- impl.close
        allEvents <- drainEvents(sub)
        addr <- reservedAddr.get
      yield
        assert(addr.isDefined)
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
    for
      stopRequested <- gate
      hooks = new LocalActorScope.Hooks(
        afterStopRequested = () => stopRequested.completeUnitDiscard
      )
      scope <- Scope.acquireRelease(Sync.defer(new LocalActorScope.Impl(Actors, hooks)))(_.close)
      _ <-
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
          // Startup must not win the race: it would announce the actor and fail the scope.
          _ <- stopRequested.get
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
    yield ()
    end for
  }

  "R594 Interrupting startWith right after launch cancels startup and frees name for reuse" in check {
    val work = actorName("interrupted-after-launch")
    for
      go <- gate
      releasedName <- gate
      interruptCreator <- AtomicRef.init[() => Unit < Sync](() => ())
      hooks = new LocalActorScope.Hooks(
        afterLaunch = () => interruptCreator.get.map(_()),
        afterRelease = () => releasedName.completeUnitDiscard
      )
      impl = new LocalActorScope.Impl(Actors, hooks)
      _ <- Scope.acquireRelease(Sync.defer(impl))(_.close).map { scope =>
        for
          creator <- Fiber.initUnscoped(
            go.get.andThen(
              scope.startWith[Int, Int](_ => Async.never, name = Some(work))((_, s, m) =>
                Next.Continue(s + m)
              )
            )
          )
          _ <- interruptCreator.set(() => creator.interrupt.unit)
          _ <- go.completeUnitDiscard
          outcome <- creator.getResult
          _ <- Async.timeout(10.seconds)(releasedName.get)
          _ <- interruptCreator.set(() => ())
          reused <- scope.start[Int, Int](0, name = Some(work))((s, m) => Next.Continue(s + m))
        yield
          assert(outcome.isPanic)
          assert(reused.address.name.contains(work))
      }
    yield ()
    end for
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

  // --- J2.14 Deterministic race & boundary tests (J214-2, J214-3, J214-4, J214-5, J214-6) ---

  private enum SubRaceKind derives CanEqual:
    case ScopeCloses, TopicCloses

  "R607 J214-5 J214-C7 Gated scope.subscribe racing scope.close, topic.close, and caller interruption leaves zero orphans while the opposite side stays open" in check {
    Kyo
      .foreachDiscard(Vector(SubRaceKind.ScopeCloses, SubRaceKind.TopicCloses)) { race =>
        for
          topic <- Topic.create[Int]
          implRef <- AtomicRef.init(Option.empty[LocalActorScope.Impl])
          closingFiber <- AtomicRef.init(Option.empty[Fiber[Unit, Any]])
          closeStarted <- gate
          hooks = new LocalActorScope.Hooks(
            beforeTopicAttach = () =>
              race match
                case SubRaceKind.TopicCloses => topic.close
                case SubRaceKind.ScopeCloses =>
                  implRef.get.map {
                    case Some(impl) =>
                      // Close the scope right after addExit and before topic.attach!
                      Fiber
                        .initUnscoped(closeStarted.completeUnitDiscard.andThen(impl.close))
                        .map(f => closingFiber.set(Some(f)))
                    case None => ()
                  }
          )
          impl = new LocalActorScope.Impl(Actors, hooks)
          _ <- implRef.set(Some(impl))
          dest = Destination.from[Int](_ => SendOutcome.Admitted, _ => Admission.Accepted)
          subRes <- Abort.run[TopicError](impl.subscribe(topic, dest))
          fOpt <- closingFiber.get
          _ <- fOpt.fold[Unit < Async](())(_.getResult.unit)
          // Inspect the opposite object BEFORE closing it so any orphan would be exposed (J214-C7).
          subCountWhileOpen <- topic.subscriberCount
          exitHooksWhileOpen = impl.exitHookCount
          _ <- impl.close
          _ <- topic.close
        yield
          race match
            case SubRaceKind.TopicCloses =>
              assert(subRes.failure.contains(TopicError.TopicClosed))
              assert(exitHooksWhileOpen == ActorCount.zero)
            case SubRaceKind.ScopeCloses =>
              assert(subRes.isSuccess || subRes.failure.contains(TopicError.ScopeClosed))
              assert(subCountWhileOpen == ActorCount.zero)
          assert(impl.exitHookCount == ActorCount.zero)
      }
      .andThen {
        // Interruption AFTER topic.attach succeeded and BEFORE subscribe returns must roll back BOTH
        // the scope exit hook AND the topic entry while both scope and topic remain open (J214-C7).
        for
          topic <- Topic.create[Int]
          hooks = new LocalActorScope.Hooks(
            afterTopicAttach = () => Sync.defer(throw Interrupted(summon[Frame]))
          )
          impl = new LocalActorScope.Impl(Actors, hooks)
          dest = Destination.from[Int](_ => SendOutcome.Admitted, _ => Admission.Accepted)
          subFiber <- Fiber.init(impl.subscribe(topic, dest))
          res <- subFiber.getResult
          topicCountWhileBothOpen <- topic.subscriberCount
          scopeHooksWhileBothOpen = impl.exitHookCount
          _ <- impl.close
          _ <- topic.close
        yield
          assert(res.isPanic)
          assert(topicCountWhileBothOpen == ActorCount.zero)
          assert(scopeHooksWhileBothOpen == ActorCount.zero)
      }
  }

  "R607 J214-5 100-cycle unsubscribe, closed destination pruning, and topic close leave zero exit hooks (lifetime_wbtest.mbt:62)" in check {
    val impl = new LocalActorScope.Impl(Actors, LocalActorScope.Hooks.none)
    for
      topic <- Topic.create[Int]
      live = Destination.from[Int](_ => SendOutcome.Admitted, _ => Admission.Accepted)
      _ <- Kyo.foreachDiscard((0 until 100).toVector) { _ =>
        impl.subscribe(topic, live).map(_.unsubscribe)
      }
      after100 = impl.exitHookCount
      closedDest = Destination.from[Int](_ => SendOutcome.Rejected, _ => Admission.Closed)
      _ <- impl.subscribe(topic, closedDest)
      beforePrune = impl.exitHookCount
      _ <- topic.publish(1)
      afterPrune = impl.exitHookCount
      _ <- impl.subscribe(topic, live)
      _ <- impl.subscribe(topic, live)
      _ <- topic.close
      afterClose = impl.exitHookCount
      _ <- impl.close
    yield
      assert(after100 == ActorCount.zero)
      assert(beforePrune.value == 1)
      assert(afterPrune == ActorCount.zero)
      assert(afterClose == ActorCount.zero)
    end for
  }

  "R606 J214-6 Destination.contramap and forwarding ActorRef preserve Origin.Asked discard on close and actor failure" in check {
    final case class Crash(msg: String) extends Exception(msg)
    enum TargetMsg:
      case Slow(reply: Reply[Int])
      case Get(reply: Reply[Int])
      case Boom(reply: Reply[Int])

    Actors.scope { scope =>
      for
        started <- gate
        release <- gate
        target <- scope.start(0) { (s, msg: TargetMsg) =>
          msg match
            case TargetMsg.Slow(reply) =>
              started.completeUnitDiscard
                .andThen(release.get)
                .andThen(reply.send(s + 1))
                .andThen(Next.Continue(s + 1))
            case TargetMsg.Get(reply) => reply.send(s).andThen(Next.Continue(s))
            case TargetMsg.Boom(_) => Abort.fail(Crash("target-boom"))
        }
        // Forwarding actor that forwards requests to target via mapped Destination
        mappedTarget: Destination[Reply[Int]] =
          target.ref.toDestination.contramap[Reply[Int]](TargetMsg.Get.apply)
        slowCall <- Fiber.init(target.ref.ask(TargetMsg.Slow.apply))
        _ <- started.get
        queuedViaMapped <- Fiber.init(Abort.run[ActorError](mappedTarget.ask[Int](identity)))
        _ <- awaitUntil(target.ref.queuedCount.map(_ == 1))
        _ <- target.close
        queuedOutcome <- queuedViaMapped.get
        _ <- release.completeUnitDiscard
        slowVal <- slowCall.get
        // Failure observation through contramap in a nested scope
        failOutcome <- Abort.run[StartError | Throwable] {
          Actors.scope { inner =>
            for
              failing <- inner.start(0) { (_, msg: TargetMsg) =>
                msg match
                  case TargetMsg.Boom(_) => Abort.fail(Crash("mapped-boom"))
                  case _ => Next.Continue(0)
              }
              mappedFail = failing.ref.toDestination.contramap[Reply[Int]](TargetMsg.Boom.apply)
              res <- Abort.run[ActorError](mappedFail.ask[Int](identity))
            yield assert(res.failure.contains(ActorError.Failed(Crash("mapped-boom"))))
          }
        }
      yield
        assert(queuedOutcome.failure.contains(ActorError.Closed))
        assert(slowVal == 1)
        assert(failOutcome.failure.contains(Crash("mapped-boom")))
    }
  }

  "R606 J214-6 External destination ask covers blocked admission and response under one deadline and expires late replies" in ActorTestClock
    .run { time =>
      check {
        for
          admitGate <- gate
          capturedReply <- Fiber.Promise.init[Reply[Int], Any]
          dest = Destination.from[Reply[Int]](
            send = reply =>
              admitGate.get
                .andThen(capturedReply.completeDiscard(Result.succeed(reply)))
                .andThen(SendOutcome.Admitted),
            trySend = _ => Admission.Full
          )
          // Total limit 100ms: spend 60ms waiting for admission, then 40ms waiting for reply -> expires!
          asked <- Fiber.init(
            Abort.run[ActorError](dest.ask[Int](identity, wait = WaitPolicy.Within(ms(100))))
          )
          _ <- time.awaitPending()
          _ <- time.advanceBy(60.millis)(())
          _ <- admitGate.completeUnitDiscard
          reply <- capturedReply.get
          _ <- time.advanceBy(39.millis)(())
          stillWaiting <- asked.done
          _ <- time.advanceBy(1.millis)(())
          outcome <- asked.get
          lateSend <- reply.send(123)
        yield
          assert(!stillWaiting)
          assert(outcome.failure.contains(ActorError.TimedOut(ms(100))))
          assert(lateSend == ReplyOutcome.Expired)
      }
    }

  "R608 J214-2 Structured scope handles body return, body abort, sibling failure, concurrent close, outer interrupt, and shutdown cleanup failure" in check {
    final case class TypedBodyErr(code: Int)
    final case class Boom(label: String) extends Exception(label)
    for
      // 1) Body typed abort settles owned actor exactly once and preserves typed error
      abortCleanups <- AtomicInt.init(0)
      bodyAbortRes <- Abort.run[TypedBodyErr | StartError | Throwable] {
        Actors.scope[TypedBodyErr | StartError, Unit] { scope =>
          for
            _ <- scope.start(0, cleanup = onStop(abortCleanups.incrementAndGet.unit))((s, _: Int) =>
              Next.Continue(s)
            )
            _ <- Abort.fail(TypedBodyErr(42))
          yield ()
        }
      }
      c1 <- abortCleanups.get
      // 2) Concurrent impl.close callers wait on ONE shared Closing settlement
      cleanupGate <- gate
      cleanupEntered <- gate
      sharedCleanups <- AtomicInt.init(0)
      impl = new LocalActorScope.Impl(Actors, LocalActorScope.Hooks.none)
      _ <- impl.start(
        0,
        cleanup = onStop(
          cleanupEntered.completeUnitDiscard
            .andThen(cleanupGate.get)
            .andThen(sharedCleanups.incrementAndGet.unit)
        )
      )((s, _: Int) => Next.Continue(s))
      closer1 <- Fiber.init(impl.closeAndGetFailure)
      _ <- cleanupEntered.get
      closer2 <- Fiber.init(impl.closeAndGetFailure)
      _ <- Async.defer(())
      c2DoneBefore <- closer2.done
      _ <- cleanupGate.completeUnitDiscard
      f1 <- closer1.get
      f2 <- closer2.get
      cShared <- sharedCleanups.get
      // 3) Outer interruption of ScopeRuntime.scope triggers cleanup once
      interruptCleanups <- AtomicInt.init(0)
      outerEntered <- gate
      outerReleased <- gate
      outerFiber <- Fiber.init {
        Actors.scope { scope =>
          for
            _ <- scope.start(
              0,
              cleanup = onStop(
                interruptCleanups.incrementAndGet.andThen(outerReleased.completeUnitDiscard)
              )
            )((s, _: Int) => Next.Continue(s))
            _ <- outerEntered.completeUnitDiscard
            _ <- Async.never
          yield ()
        }
      }
      _ <- outerEntered.get
      _ <- outerFiber.interruptAwait
      _ <- outerReleased.get
      cInt <- interruptCleanups.get
      // 4) Shutdown cleanup failure on normal body return fails ScopeRuntime.scope with CleanupFailed
      shutdownFail <- Abort.run[StartError | Throwable] {
        Actors.scope { scope =>
          scope
            .start(0, cleanup = onStop(Abort.fail(Boom("shutdown-cleanup"))))((s, _: Int) =>
              Next.Continue(s)
            )
            .unit
        }
      }
    yield
      assert(bodyAbortRes.failure.contains(TypedBodyErr(42)))
      assert(c1 == 1)
      assert(!c2DoneBefore)
      assert(f1 == ScopeFailure.None && f2 == ScopeFailure.None)
      assert(cShared == 1)
      assert(cInt == 1)
      assert(shutdownFail.failure.contains(CleanupFailed(Boom("shutdown-cleanup"), None)))
    end for
  }

  "R610 J214-3 In-flight, queued, blocked-on-full-mailbox, and parent-completion asks wake BEFORE cleanup completes (close_test.mbt:481,537,748)" in check {
    final case class HandlerErr(msg: String) extends Exception(msg)
    enum ProbeMsg:
      case SlowFail(reply: Reply[Int])
      case Filler
      case Req(reply: Reply[Int])

    for
      // Probe A (close_test.mbt:481 & 537): active + queued + blocked asks wake with Failed before cleanupGate opens
      started <- gate
      failGate <- gate
      cleanupEntered <- gate
      cleanupGate <- gate
      ready <- Fiber.Promise.init[Actor[ProbeMsg], Any]
      owner <- Fiber.init {
        Abort.run[StartError | Throwable] {
          Actors.scope { scope =>
            for
              actor <- scope.start(
                (),
                mailbox = MailboxPolicy.Bounded(must(MailboxCapacity.of(1))),
                cleanup = onStop(cleanupEntered.completeUnitDiscard.andThen(cleanupGate.get))
              ) { (_, msg: ProbeMsg) =>
                msg match
                  case ProbeMsg.SlowFail(_) =>
                    started.completeUnitDiscard
                      .andThen(failGate.get)
                      .andThen(Abort.fail(HandlerErr("boom")))
                  case ProbeMsg.Filler => Next.Continue(())
                  case ProbeMsg.Req(reply) => reply.send(1).andThen(Next.Continue(()))
              }
              _ <- ready.completeDiscard(Result.succeed(actor))
              _ <- actor.join
            yield ()
          }
        }
      }
      actor <- ready.get
      activeAsk <- Fiber.init(Abort.run[ActorError](actor.ref.ask(ProbeMsg.SlowFail.apply)))
      _ <- started.get
      queuedAsk <- Fiber.init(Abort.run[ActorError](actor.ref.ask(ProbeMsg.Req.apply)))
      _ <- awaitUntil(actor.ref.queuedCount.map(_ == 1))
      blockedAsk <- Fiber.init(Abort.run[ActorError](actor.ref.ask(ProbeMsg.Req.apply)))
      _ <- awaitUntil(actor.ref.waitingSenders.map(_ == 1))
      _ <- failGate.completeUnitDiscard
      _ <- cleanupEntered.get
      // Cleanup is still gated; all three asks MUST already have woken with Failed(HandlerErr),
      // status MUST be Closing, and plain trySend MUST return Closed!
      a1 <- activeAsk.get
      a2 <- queuedAsk.get
      a3 <- blockedAsk.get
      midStatus <- actor.status
      midTrySend <- actor.ref.trySend(ProbeMsg.Filler)
      lateAsk <- Abort.run[ActorError](actor.ref.ask(ProbeMsg.Req.apply))
      _ <- cleanupGate.completeUnitDiscard
      _ <- owner.get
      // Probe B (close_test.mbt:748): parent closes admission and wakes asks BEFORE child cleanup completes
      childCleaning <- gate
      childGate <- gate
      parentEvents <- Actors.scope { scope =>
        for
          parent <- scope.startReceiveWith[Option[Reply[Int]], Unit]() { ctx =>
            Receive
              .eval {
                liftStart(
                  ctx.scope
                    .start(
                      (),
                      cleanup = onStop(childCleaning.completeUnitDiscard.andThen(childGate.get))
                    )((_, _: Int) => Next.Continue(()))
                ).unit
              }
              .andThen(Receive.next[Option[Reply[Int]]].map(_ => ()))
          }
          asked <- Fiber.init(Abort.run[ActorError](parent.ref.ask(reply => Some(reply))))
          _ <- childCleaning.get
          askOutcome <- asked.get
          pStatus <- parent.status
          pTrySend <- parent.ref.trySend(None)
          _ <- childGate.completeUnitDiscard
          _ <- parent.join
        yield (askOutcome, pStatus, pTrySend)
      }
    yield
      val expected = ActorError.Failed(HandlerErr("boom"))
      assert(a1.failure.contains(expected))
      assert(a2.failure.contains(expected))
      assert(a3.failure.contains(expected))
      assert(lateAsk.failure.contains(expected))
      assert(midStatus == ActorStatus.Closing)
      assert(midTrySend == Admission.Closed)
      val (pAsk, pStatus, pTrySend) = parentEvents
      assert(pAsk.failure.contains(ActorError.Closed))
      assert(pStatus == ActorStatus.Closing)
      assert(pTrySend == Admission.Closed)
    end for
  }

  "R609 J214-4 Virtual-time cumulative 40ms + 40ms > 50ms cleanup timeout still releases acquired resource and preserves primary cause" in ActorTestClock
    .run { time =>
      check {
        final case class Primary(msg: String) extends Exception(msg)
        for
          step1Started <- gate
          step1Release <- gate
          step2Started <- gate
          acquiredReleased <- AtomicInt.init(0)
          run <- Fiber.init {
            Abort.run[StartError | ActorError | Throwable] {
              Actors.scope { scope =>
                for
                  actor <- scope.startWith[Int, Int](
                    setup =>
                      for
                        _ <- setup.acquireRelease(Sync.defer("db-handle"))(_ =>
                          acquiredReleased.incrementAndGet.unit
                        )
                        // Registered first -> runs SECOND in LIFO (after step1 uses 40ms of the 50ms cumulative budget!)
                        _ <- setup.onStop(
                          step2Started.completeUnitDiscard.andThen(Async.never)
                        )
                        // Registered last -> runs FIRST in LIFO for 40ms
                        _ <- setup.onStop(
                          step1Started.completeUnitDiscard.andThen(step1Release.get)
                        )
                      yield 0,
                    cleanupLimit = ms(50)
                  )((_, _, _) => Abort.fail(Primary("boom")))
                  _ <- actor.ref.send(1)
                  _ <- Async.never
                yield ()
              }
            }
          }
          _ <- step1Started.get
          _ <- time.awaitPending()
          // Consume 40ms of the shared 50ms cumulative budget on step1
          _ <- time.advanceBy(40.millis)(())
          _ <- step1Release.completeUnitDiscard
          _ <- step2Started.get
          _ <- time.awaitPending()
          // Only 10ms remain in the cumulative budget (NOT a fresh 50ms)!
          _ <- time.advanceBy(9.millis)(())
          doneAt49 <- run.done
          _ <- time.advanceBy(1.millis)(())
          outcome <- run.get
          relCount <- acquiredReleased.get
        yield
          assert(!doneAt49)
          assert(outcome.failure.contains(CleanupTimedOut(ms(50), Some(Primary("boom")))))
          assert(relCount == 1)
        end for
      }
    }

  // --- J2.14 Independent code review regression tests (J214-C1..C17) ---

  "R608 J214-C1 Ambient Actors.startWith closes its actor-owned child scope before parent join while enclosing Kyo Scope stays open" in check {
    final case class ParentBoom(msg: String) extends Exception(msg)
    enum ParentCmd:
      case SpawnThenStop, SpawnThenFail, SpawnThenHold

    for
      // 1) Normal stop: child cleans up before parent join and retained context.scope rejects starts
      stopLog <- AtomicRef.init(Vector.empty[String])
      retainedStop <- AtomicRef.init(Option.empty[ActorScope])
      p1 <- Actors.startWith[Unit, ParentCmd](
        (),
        onStop = () => stopLog.updateAndGet(_ :+ "parent-onStop").unit
      ) { (ctx, _, _) =>
        for
          _ <- retainedStop.set(Some(ctx.scope))
          _ <- liftStart(
            ctx.scope.start(
              (),
              cleanup = onStop(stopLog.updateAndGet(_ :+ "child-cleanup").unit)
            )((_, _: Int) => Next.Continue(()))
          )
        yield Next.Stop
      }
      _ <- p1.ref.send(ParentCmd.SpawnThenStop)
      e1 <- p1.join
      _ <- stopLog.updateAndGet(_ :+ "parent-joined")
      l1 <- stopLog.get
      s1 <- retainedStop.get
      lateStart1 <- Abort.run[StartError](s1.get.start(())((_, _: Int) => Next.Continue(())))

      // 2) Parent failure: child cleans up before parent join
      failLog <- AtomicRef.init(Vector.empty[String])
      p2 <- Actors.startWith[Unit, ParentCmd](
        (),
        onStop = () => failLog.updateAndGet(_ :+ "parent-onStop").unit
      ) { (ctx, _, _) =>
        liftStart(
          ctx.scope.start(
            (),
            cleanup = onStop(failLog.updateAndGet(_ :+ "child-cleanup").unit)
          )((_, _: Int) => Next.Continue(()))
        ).andThen(Abort.fail(ParentBoom("ambient-parent")))
      }
      _ <- p2.ref.send(ParentCmd.SpawnThenFail)
      e2 <- p2.join
      _ <- failLog.updateAndGet(_ :+ "parent-joined")
      l2 <- failLog.get

      // 3) Parent cancellation: child cleans up before parent join
      cancelLog <- AtomicRef.init(Vector.empty[String])
      childSpawned <- gate
      p3 <- Actors.startWith[Unit, ParentCmd](
        (),
        onStop = () => cancelLog.updateAndGet(_ :+ "parent-onStop").unit
      ) { (ctx, _, _) =>
        liftStart(
          ctx.scope.start(
            (),
            cleanup = onStop(cancelLog.updateAndGet(_ :+ "child-cleanup").unit)
          )((_, _: Int) => Next.Continue(()))
        ).andThen(childSpawned.completeUnitDiscard).andThen(Next.Continue(()))
      }
      _ <- p3.ref.send(ParentCmd.SpawnThenHold)
      _ <- childSpawned.get
      e3 <- p3.cancel
      _ <- cancelLog.updateAndGet(_ :+ "parent-joined")
      l3 <- cancelLog.get
    yield
      assert(e1 == ActorEnd.Completed)
      assert(l1 == Vector("child-cleanup", "parent-onStop", "parent-joined"))
      assert(lateStart1.failure.contains(StartError.ScopeClosed))
      assert(e2 == ActorEnd.Failed(ParentBoom("ambient-parent")))
      assert(l2 == Vector("child-cleanup", "parent-onStop", "parent-joined"))
      assert(e3 == ActorEnd.Cancelled)
      assert(l3 == Vector("child-cleanup", "parent-onStop", "parent-joined"))
    end for
  }

  "R608 J214-C2 Interruption between raceFirst and closeAndGetFailure still closes scope via Scope.acquireRelease backstop" in check {
    for
      enteredGap <- gate
      cleanupDone <- gate
      cleaned <- AtomicInt.init(0)
      topic <- Topic.create[Int]
      escapedScope <- AtomicRef.init(Option.empty[ActorScope])
      hooks = new LocalActorScope.Hooks(
        beforeStructuredClose = () => enteredGap.completeUnitDiscard.andThen(Async.never)
      )
      runner <- Fiber.init {
        LocalActorScope.runStructuredWithHooks[StartError | TopicError, Unit](Actors, hooks) {
          scope =>
            for
              _ <- escapedScope.set(Some(scope))
              _ <- scope.start(
                0,
                cleanup = onStop(cleaned.incrementAndGet.andThen(cleanupDone.completeUnitDiscard))
              )((s, _: Int) => Next.Continue(s))
              _ <- scope.subscribe(
                topic,
                Destination.from[Int](_ => SendOutcome.Admitted, _ => Admission.Accepted)
              )
            yield ()
        }
      }
      _ <- enteredGap.get
      _ <- runner.interruptAwait
      _ <- cleanupDone.get
      sc <- escapedScope.get
      // Joining the already-triggered settlement confirms shared settlement + exit-hook completion without duplicate cleanup.
      _ <- sc.get.asInstanceOf[LocalActorScope.Impl].close
      c <- cleaned.get
      subs <- topic.subscriberCount
      late <- Abort.run[StartError](sc.get.start(0)((s, _: Int) => Next.Continue(s)))
    yield
      assert(c == 1)
      assert(subs == ActorCount.zero)
      assert(late.failure.contains(StartError.ScopeClosed))
    end for
  }

  "R609 J214-C3 J214-C10 Suspended AcquiredRelease crosses deadline uninterruptibly in LIFO order, exact fractional deadline, and user-thrown CleanupTimedOut stays CleanupFailed" in ActorTestClock
    .run { time =>
      check {
        final case class Root(msg: String) extends Exception(msg)
        for
          // 1) StopHook uses 40ms of 50ms budget; AcquiredRelease needs 20ms (crosses deadline) +
          //    second AcquiredRelease starts AFTER exhaustion -> BOTH finish uninterruptibly in LIFO!
          hook1Started <- gate
          hook1Done <- gate
          rel2Started <- gate
          rel2Done <- gate
          rel1Started <- gate
          rel1Done <- gate
          skippedHook <- AtomicInt.init(0)
          order <- AtomicRef.init(Vector.empty[String])
          run1 <- Fiber.init {
            Abort.run[StartError | ActorError | Throwable] {
              Actors.scope { scope =>
                for
                  a <- scope.startWith[Int, Int](
                    setup =>
                      for
                        _ <- setup.onStop(skippedHook.incrementAndGet.unit)
                        _ <- setup.acquireRelease(Sync.defer("r1"))(_ =>
                          rel1Started.completeUnitDiscard
                            .andThen(rel1Done.get)
                            .andThen(order.updateAndGet(_ :+ "r1").unit)
                        )
                        _ <- setup.acquireRelease(Sync.defer("r2"))(_ =>
                          rel2Started.completeUnitDiscard
                            .andThen(rel2Done.get)
                            .andThen(order.updateAndGet(_ :+ "r2").unit)
                        )
                        _ <- setup.onStop(
                          hook1Started.completeUnitDiscard
                            .andThen(hook1Done.get)
                            .andThen(order.updateAndGet(_ :+ "h1").unit)
                        )
                      yield 0,
                    cleanupLimit = ms(50)
                  )((_, _, _) => Abort.fail(Root("boom")))
                  _ <- a.ref.send(1)
                  _ <- Async.never
                yield ()
              }
            }
          }
          _ <- hook1Started.get
          _ <- time.awaitPending()
          _ <- time.advanceBy(40.millis)(())
          _ <- hook1Done.completeUnitDiscard
          _ <- rel2Started.get
          // Advance 20ms (past 50ms deadline!) while r2 is suspended; r2 MUST NOT be interrupted!
          _ <- time.advanceBy(20.millis)(())
          doneWhileR2Running <- run1.done
          _ <- rel2Done.completeUnitDiscard
          // r1 starts AFTER deadline exhaustion; it MUST still run uninterruptibly!
          _ <- rel1Started.get
          _ <- time.advanceBy(30.millis)(())
          _ <- rel1Done.completeUnitDiscard
          res1 <- run1.get
          ord1 <- order.get
          sk <- skippedHook.get

          // 2) Exact fractional remainder (0.5ms left after 49.5ms) does not round up to 1ms
          f1Started <- gate
          f1Done <- gate
          f2Started <- gate
          run2 <- Fiber.init {
            Abort.run[StartError | Throwable] {
              Actors.scope { scope =>
                scope
                  .startWith[Int, Int](
                    setup =>
                      for
                        _ <- setup.onStop(f2Started.completeUnitDiscard.andThen(Async.never))
                        _ <- setup.onStop(f1Started.completeUnitDiscard.andThen(f1Done.get))
                      yield 0,
                    cleanupLimit = ms(50)
                  )((_, s, m) => Next.Continue(s + m))
                  .unit
              }
            }
          }
          _ <- f1Started.get
          _ <- time.awaitPending()
          _ <- time.advanceBy(49_500_000.nanos)(())
          _ <- f1Done.completeUnitDiscard
          _ <- f2Started.get
          _ <- time.awaitPending()
          _ <- time.advanceBy(499_999.nanos)(())
          doneBeforeFrac <- run2.done
          _ <- time.advanceBy(1.nano)(())
          res2 <- run2.get

          // 3) User hook throwing CleanupTimedOut(otherLimit) is CleanupFailed, NOT owner budget timeout,
          //    and does NOT skip later stop hooks!
          laterHookRan <- AtomicInt.init(0)
          otherLimit = ms(99)
          res3 <- Abort.run[StartError | Throwable] {
            Actors.scope { scope =>
              scope
                .startWith[Int, Int](
                  setup =>
                    for
                      _ <- setup.onStop(laterHookRan.incrementAndGet.unit)
                      _ <- setup.onStop(Abort.fail(CleanupTimedOut(otherLimit)))
                    yield 0,
                  cleanupLimit = ms(50)
                )((_, s, m) => Next.Continue(s + m))
                .unit
            }
          }
          laterCount <- laterHookRan.get
        yield
          assert(!doneWhileR2Running)
          assert(res1.failure.contains(CleanupTimedOut(ms(50), Some(Root("boom")))))
          assert(ord1 == Vector("h1", "r2", "r1"))
          assert(sk == 0)
          assert(!doneBeforeFrac)
          assert(res2.failure.contains(CleanupTimedOut(ms(50))))
          assert(res3.failure.contains(CleanupFailed(CleanupTimedOut(otherLimit), None)))
          assert(laterCount == 1)
        end for
      }
    }

  "R608 R609 J214-C4 Both context.runtime and context.scope children tear down strictly BEFORE parent cleanup" in check {
    for
      log1 <- AtomicRef.init(Vector.empty[String])
      spawned1 <- gate
      _ <- Actors.scope { scope =>
        for
          parent <- scope.startWith[Unit, Int](setup =>
            setup.onStop(log1.updateAndGet(_ :+ "parent-cleanup").unit).andThen(())
          ) { (ctx, _, _: Int) =>
            for
              _ <- ctx.runtime.start(
                (),
                onStop = () => log1.updateAndGet(_ :+ "runtime-child-cleanup").unit
              )((_, _: Int) => Next.Continue(()))
              _ <- liftStart(
                ctx.scope.start(
                  (),
                  cleanup = onStop(log1.updateAndGet(_ :+ "scope-child-cleanup").unit)
                )((_, _: Int) => Next.Continue(()))
              )
              _ <- spawned1.completeUnitDiscard
            yield Next.Stop
          }
          _ <- parent.ref.send(1)
          _ <- spawned1.get
          _ <- parent.join
        yield ()
      }
      entries1 <- log1.get

      log2 <- AtomicRef.init(Vector.empty[String])
      _ <- Actors.scope { scope =>
        for
          parent <- scope.startReceiveWith[Int, Int](
            cleanup = onStop(log2.updateAndGet(_ :+ "parent-cleanup").unit)
          ) { ctx =>
            Receive
              .eval {
                liftStart(
                  ctx.scope.start(
                    (),
                    cleanup = onStop(log2.updateAndGet(_ :+ "scope-child-cleanup").unit)
                  )((_, _: Int) => Next.Continue(()))
                ).unit
              }
              .andThen(Receive.done(7))
          }
          _ <- parent.join
        yield ()
      }
      entries2 <- log2.get
    yield
      assert(entries1.lastOption.contains("parent-cleanup"))
      assert(
        entries1.toSet == Set("runtime-child-cleanup", "scope-child-cleanup", "parent-cleanup")
      )
      assert(entries2 == Vector("scope-child-cleanup", "parent-cleanup"))
    end for
  }

  "R610 J214-C5 Failing child commits Failed before interrupting parked parent so asks never see Closed" in check {
    final case class ChildCrash(msg: String) extends Exception(msg)
    enum ParentReq:
      case SpawnChild
      case Ping(reply: Reply[Int])

    for
      childStarted <- gate
      childFailGate <- gate
      ready <- Fiber.Promise.init[Actor[ParentReq], Any]
      owner <- Fiber.init {
        Abort.run[StartError | Throwable] {
          Actors.scope { scope =>
            for
              parent <- scope.startWith[Unit, ParentReq](_ => ()) { (ctx, _, msg) =>
                msg match
                  case ParentReq.SpawnChild =>
                    for
                      child <- liftStart(ctx.scope.start(()) { (_, _: Int) =>
                        childStarted.completeUnitDiscard
                          .andThen(childFailGate.get)
                          .andThen(Abort.fail(ChildCrash("child-dead")))
                      })
                      _ <- child.ref.trySend(1)
                    yield Next.Continue(())
                  case ParentReq.Ping(reply) => reply.send(1).andThen(Next.Continue(()))
              }
              _ <- ready.completeDiscard(Result.succeed(parent))
              _ <- parent.join
            yield ()
          }
        }
      }
      parent <- ready.get
      _ <- parent.ref.send(ParentReq.SpawnChild)
      _ <- childStarted.get
      _ <- childFailGate.completeUnitDiscard
      ownerRes <- owner.get
      lateAsk <- Abort.run[ActorError](parent.ref.ask(ParentReq.Ping.apply))
      st <- parent.status
    yield
      val cause = ChildCrash("child-dead")
      assert(ownerRes.failure.contains(cause))
      assert(lateAsk.failure.contains(ActorError.Failed(cause)))
      assert(st == ActorStatus.Ended(ActorEnd.Failed(cause)))
    end for
  }

  "R562 R594 J214-C6 Observed structured scope immediate Receive.done and immediate failure always emit ordered Started then Ended" in check {
    final case class ImmediateErr(msg: String) extends Exception(msg)
    enum FailPacing derives CanEqual:
      case Direct, YieldBeforeRecord

    def verifyOnce(pacing: FailPacing) =
      Actors.events.map { events =>
        for
          log <- AtomicRef.init(Vector.empty[ActorEvent])
          observer <- events.runtime.start(()) { (_, ev: ActorEvent) =>
            log.updateAndGet(_ :+ ev).andThen(Next.Continue(()))
          }
          reg <- events.subscribe(observer.ref.eventTarget(identity))
          addrs <- events.runtime.scope { scope =>
            for
              a1 <- scope.startReceive(Receive.done[Int, Int](42))
              r1 <- a1.join
              a2 <- scope.startReceiveWith[Int, Int]()(_ => Receive.done(99))
              r2 <- a2.join
            yield (a1.address, a2.address, r1, r2)
          }
          failAddrCell <- AtomicRef.init(Option.empty[ActorAddress])
          failRes <- Abort.run[StartError | Throwable] {
            events.runtime.scope { scope =>
              for
                a3 <- scope.startReceive(Receive.eval[Int, Int](Abort.fail(ImmediateErr("now"))))
                // When `a3` fails immediately it can cancel this owner scope (R608) before the
                // next step executes, so `failAddrCell` may stay `None`.
                _ <- pacing match
                  case FailPacing.Direct => Sync.defer(())
                  case FailPacing.YieldBeforeRecord => Clock.let(Clock.live)(Async.sleep(5.millis))
                _ <- failAddrCell.set(Some(a3.address))
                _ <- a3.join
              yield ()
            }
          }
          // `events.runtime.scope` returns only after `a1`, `a2`, and `a3` have published `Ended`
          // to `EventHub` and settled; draining `observer` delivers every queued event without
          // busy-spinning and fails fast if any event were ever lost or delayed past scope exit.
          _ <- reg.unsubscribe
          _ <- observer.drain
          capturedA3 <- failAddrCell.get
          allEvents <- log.get
        yield
          assert(addrs._3 == ReceiveEnd.Finished(42) && addrs._4 == ReceiveEnd.Finished(99))
          val e1 = allEvents.collect {
            case e @ ActorEvent.Started(a) if a == addrs._1 => e
            case e @ ActorEvent.Ended(a, _) if a == addrs._1 => e
          }
          val e2 = allEvents.collect {
            case e @ ActorEvent.Started(a) if a == addrs._2 => e
            case e @ ActorEvent.Ended(a, _) if a == addrs._2 => e
          }
          val otherAddrs = allEvents.collect {
            case ActorEvent.Started(a) if a != addrs._1 && a != addrs._2 => a
            case ActorEvent.Ended(a, _) if a != addrs._1 && a != addrs._2 => a
          }.distinct
          assert(otherAddrs.size == 1)
          val a3Addr = otherAddrs.head
          assert(capturedA3.forall(_ == a3Addr))
          val e3 = allEvents.collect {
            case e @ ActorEvent.Started(a) if a == a3Addr => e
            case e @ ActorEvent.Ended(a, _) if a == a3Addr => e
          }
          assert(
            e1 == Vector(
              ActorEvent.Started(addrs._1),
              ActorEvent.Ended(addrs._1, ActorEnd.Completed)
            )
          )
          assert(
            e2 == Vector(
              ActorEvent.Started(addrs._2),
              ActorEvent.Ended(addrs._2, ActorEnd.Completed)
            )
          )
          assert(failRes.failure.contains(ImmediateErr("now")))
          assert(
            e3 == Vector(
              ActorEvent.Started(a3Addr),
              ActorEvent.Ended(a3Addr, ActorEnd.Failed(ImmediateErr("now")))
            )
          )
        end for
      }

    for
      _ <- Kyo.foreachDiscard(1 to 20)(_ => verifyOnce(FailPacing.Direct).unit)
      _ <- verifyOnce(FailPacing.YieldBeforeRecord).unit
    yield ()
  }

  "R606 J214-C8 External Destination reply reports Expired whenever timeout or cancellation wins" in ActorTestClock
    .run { time =>
      check {
        for
          captured <- Fiber.Promise.init[Reply[Int], Any]
          dest = Destination.from[Reply[Int]](
            send = r => captured.completeDiscard(Result.succeed(r)).andThen(SendOutcome.Admitted),
            trySend = _ => Admission.Accepted
          )
          asked <- Fiber.init(
            Abort.run[ActorError](dest.ask[Int](identity, wait = WaitPolicy.Within(ms(10))))
          )
          r1 <- captured.get
          _ <- time.awaitPending()
          _ <- time.advanceBy(10.millis)(())
          res1 <- asked.get
          out1 <- r1.send(1)

          captured2 <- Fiber.Promise.init[Reply[Int], Any]
          dest2 = Destination.from[Reply[Int]](
            send = r => captured2.completeDiscard(Result.succeed(r)).andThen(SendOutcome.Admitted),
            trySend = _ => Admission.Accepted
          )
          asked2 <- Fiber.init(Abort.run[ActorError](dest2.ask[Int](identity)))
          r2 <- captured2.get
          _ <- asked2.interruptAwait
          out2 <- r2.send(2)
        yield
          assert(res1.failure.contains(ActorError.TimedOut(ms(10))))
          assert(out1 == ReplyOutcome.Expired)
          assert(out2 == ReplyOutcome.Expired)
      }
    }

  "R608 J214-C9 Interrupting the winning closeAndGetFailure closer still completes a second closer with the same settlement" in check {
    for
      cleanupEntered <- gate
      cleanupGate <- gate
      cleanups <- AtomicInt.init(0)
      impl = new LocalActorScope.Impl(Actors, LocalActorScope.Hooks.none)
      _ <- impl.start(
        0,
        cleanup = onStop(
          cleanupEntered.completeUnitDiscard
            .andThen(cleanupGate.get)
            .andThen(cleanups.incrementAndGet.unit)
        )
      )((s, _: Int) => Next.Continue(s))
      closer1 <- Fiber.init(impl.closeAndGetFailure)
      _ <- cleanupEntered.get
      closer2 <- Fiber.init(impl.closeAndGetFailure)
      _ <- closer1.interruptAwait
      _ <- cleanupGate.completeUnitDiscard
      f2 <- closer2.get
      c <- cleanups.get
    yield
      assert(f2 == ScopeFailure.None)
      assert(c == 1)
  }

  "R608 R609 J214-C14 Failing actor cancels siblings immediately at processing end so cleanup waiting on sibling stop succeeds and cleanup errors still upgrade scope failure" in check {
    final case class PrimaryErr(msg: String) extends Exception(msg)
    final case class CleanupErr(msg: String) extends Exception(msg)
    for
      // 1) Failing actor's cleanup waits on sibling's stop signal -> succeeds instead of timing out!
      siblingStopped <- gate
      res1 <- Abort.run[StartError | ActorError | Throwable] {
        Actors.scope { scope =>
          for
            _ <- scope.start(0, cleanup = onStop(siblingStopped.completeUnitDiscard))((s, _: Int) =>
              Next.Continue(s)
            )
            failing <- scope.start(0, cleanup = onStop(siblingStopped.get))((_, _: Int) =>
              Abort.fail(PrimaryErr("p1"))
            )
            _ <- failing.ref.send(1)
            _ <- Async.never
          yield ()
        }
      }
      // 2) Same immediate cancellation, PLUS failing actor's cleanup fails -> scope receives CleanupFailed(c, Some(p))!
      siblingStopped2 <- gate
      res2 <- Abort.run[StartError | ActorError | Throwable] {
        Actors.scope { scope =>
          for
            _ <- scope.start(0, cleanup = onStop(siblingStopped2.completeUnitDiscard))(
              (s, _: Int) => Next.Continue(s)
            )
            failing <- scope.start(
              0,
              cleanup = onStop(siblingStopped2.get.andThen(Abort.fail(CleanupErr("c2"))))
            )((_, _: Int) => Abort.fail(PrimaryErr("p2")))
            _ <- failing.ref.send(1)
            _ <- Async.never
          yield ()
        }
      }
    yield
      assert(res1.failure.contains(PrimaryErr("p1")))
      assert(res2.failure.contains(CleanupFailed(CleanupErr("c2"), Some(PrimaryErr("p2")))))
    end for
  }

  "R612 J214-C15 Repeated cancelled joins against a live actor leave zero retained waiters" in check {
    Actors.scope { scope =>
      for
        scopedActor <- scope.startReceive(Receive.next[Int])
        ambientActor <- Actors.startReceive(Receive.next[Int])
        _ <- Kyo.foreachDiscard((0 until 200).toVector) { _ =>
          for
            f1 <- Fiber.init(scopedActor.join)
            f2 <- Fiber.init(ambientActor.join)
            _ <- f1.interruptAwait
            _ <- f2.interruptAwait
          yield ()
        }
        scopedWaiters = scopedActor match
          case hw: HasJoinWaiters => hw.joinWaiterCount
          case _ => fail("expected HasJoinWaiters on scoped actor")
        ambientWaiters = ambientActor match
          case hw: HasJoinWaiters => hw.joinWaiterCount
          case _ => fail("expected HasJoinWaiters on ambient actor")
        _ <- scopedActor.ref.send(1)
        _ <- ambientActor.ref.send(2)
        r1 <- scopedActor.join
        r2 <- ambientActor.join
      yield
        assert(scopedWaiters == ActorCount.zero)
        assert(ambientWaiters == ActorCount.zero)
        assert(r1 == ReceiveEnd.Finished(1))
        assert(r2 == ReceiveEnd.Finished(2))
    }
  }

  "R594 J214-C17 Interruption immediately after reserveEntry or beginAcquire rolls back cleanly for name reuse and bounded close" in check {
    for
      // 1) Interruption immediately after reserveEntry (before launch)
      n1 = must(ActorName.parse("post-reserve"))
      reserveHits <- AtomicInt.init(0)
      hooks1 = new LocalActorScope.Hooks(
        onReserved = _ =>
          reserveHits.incrementAndGet.map { n =>
            if n == 1 then throw Interrupted(summon[Frame]) else ()
          }
      )
      impl1 = new LocalActorScope.Impl(Actors, hooks1)
      f1 <- Fiber.init(impl1.start(0, name = Some(n1))((s, _: Int) => Next.Continue(s)))
      r1 <- f1.getResult
      reused1 <- impl1.start(0, name = Some(n1))((s, _: Int) => Next.Continue(s))
      _ <- impl1.close

      // 2) Interruption immediately after beginAcquire (before acquisition fiber starts)
      n2 = must(ActorName.parse("post-begin-acquire"))
      acquireHits <- AtomicInt.init(0)
      hooks2 = new LocalActorScope.Hooks(
        afterAcquireBegin = () =>
          acquireHits.incrementAndGet.map { n =>
            if n == 1 then throw Interrupted(summon[Frame]) else ()
          }
      )
      impl2 = new LocalActorScope.Impl(Actors, hooks2)
      pending <- impl2.beginWith[Int, Int](
        setup => setup.acquireRelease(Sync.defer(1))(_ => ()),
        name = Some(n2)
      )((_, s, m) => Next.Continue(s + m))
      awaitRes <- Abort.run[StartError | Throwable](pending.await)
      reused2 <- impl2.start(0, name = Some(n2))((s, _: Int) => Next.Continue(s))
      _ <- impl2.close
    yield
      assert(r1.isPanic)
      assert(reused1.address.name.contains(n1))
      assert(awaitRes.isFailure || awaitRes.isPanic)
      assert(reused2.address.name.contains(n2))
    end for
  }
end ActorScopeBoundaryTest
