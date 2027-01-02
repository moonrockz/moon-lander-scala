package moonrockz.lander.actors.tck

import kyo.{Admission as _, *}
import moonrockz.lander.testkit.LongFor.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** Public black-box conformance suite for J2.14: automatic request responders, serialized services,
  * typed destinations, scoped topics, structured actor ownership, cleanup bounds, and full pinned
  * `actors` parity (`R603`–`R612`).
  */
abstract class ServiceAndTopicContract extends Test[Async]:
  def runtime: ScopeRuntime & ActorPlatform

  private[tck] def check(body: Unit < (Async & Scope & Abort[Any]))(using
      AssertScope
  ): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private[tck] def gate = Fiber.Promise.init[Unit, Any]
  private[tck] def awaitUntil(cond: Boolean < Sync): Unit < Async =
    cond.map {
      case true => ()
      case false => Fiber.use(Async.defer(()))(_.get).andThen(awaitUntil(cond))
    }
  private[tck] val limit1ms: TimeLimit = must(TimeLimit.ofMillis(1))
  private[tck] val limit9ms: TimeLimit = must(TimeLimit.ofMillis(9))
  private[tck] val limit20ms: TimeLimit = must(TimeLimit.ofMillis(20))
  private[tck] val limit25ms: TimeLimit = must(TimeLimit.ofMillis(25))
  private[tck] val limit50ms: TimeLimit = must(TimeLimit.ofMillis(50))
  private[tck] val limit99ms: TimeLimit = must(TimeLimit.ofMillis(99))
  private[tck] val limit150ms: TimeLimit = must(TimeLimit.ofMillis(150))
  private[tck] val limit250ms: TimeLimit = must(TimeLimit.ofMillis(250))
  private[tck] val cap1: MailboxPolicy = MailboxPolicy.Bounded(must(MailboxCapacity.of(1)))
  private[tck] val cap4: MailboxPolicy = MailboxPolicy.Bounded(must(MailboxCapacity.of(4)))
  private[tck] def onStop(cleanup: => Unit < (Async & Abort[Throwable])): ActorCleanup =
    ActorCleanup.Within(ActorCleanup.defaultLimit, () => cleanup)
  private[tck] def onStopWithin(
      limit: TimeLimit,
      cleanup: => Unit < (Async & Abort[Throwable])
  ): ActorCleanup =
    ActorCleanup.Within(limit, () => cleanup)
  private[tck] def liftStart[A](
      effect: A < (Sync & Abort[StartError])
  ): A < (Sync & Abort[Throwable]) =
    Abort
      .run[StartError](effect)
      .map(_.foldError(identity, err => Abort.fail(new IllegalStateException(err.toString))))

  final private case class ReplyProbe(
      first: Admission,
      second: Admission,
      third: Maybe[ActorError]
  )

  private def forwardRef[M](delegate: ActorRef[M]): ActorRef[M] = new ActorRef[M]:
    def eventTarget(wrap: ActorEvent => M): EventTarget = delegate.eventTarget(wrap)
    def address: ActorAddress = delegate.address
    def queuedCount: Int < Sync = delegate.queuedCount
    def waitingSenders: Int < Sync = delegate.waitingSenders
    def trySend(message: M): Admission < Sync = delegate.trySend(message)
    def send(message: M): Unit < (Async & Abort[ActorError]) = delegate.send(message)
    def sendTick(message: M, admission: TimerAdmission): Unit < (Async & Abort[ActorError]) =
      delegate.sendTick(message, admission)
    def ask[A](build: Reply[A] => M, wait: WaitPolicy): A < (Async & Abort[ActorError]) =
      delegate.ask(build, wait)

  final private class Account(var balance: Int, var log: Vector[String] = Vector.empty)
  final private case class Refused(reason: String) extends Exception(reason)
  final private case class Boom(reason: String) extends Exception(reason)
  private case object Unwritable extends Exception("unwritable")

  private enum CounterMsg:
    case Increment
    case Read(reply: Reply[Int])
    case Describe(reply: Reply[String])
    case Halt

  private enum DeskMsg:
    case Hold(reply: Reply[String])
    case Release(reply: Reply[String])
    case Twice(reply: Reply[Int])
    case Slow(reply: Reply[Int])
    case Count(reply: Reply[Int])
    case Quit(reply: Reply[Int])
    case Fail(reply: Reply[Int])
    case ViaDest(reply: Reply[Int])
    case Noted(text: String)

  private enum WorkMsg:
    case Block
    case Item(value: Int)
    case End

  private enum LoadMsg:
    case Block
    case Filler
    case Request(reply: Reply[Int])

  private def handleCounter(
      count: Int,
      msg: CounterMsg
  ): Next[Int] < (Async & Abort[Throwable]) =
    msg match
      case CounterMsg.Increment => Next.Continue(count + 1)
      case CounterMsg.Read(reply) => reply.send(count).andThen(Next.Continue(count))
      case CounterMsg.Describe(reply) => reply.send(s"count $count").andThen(Next.Continue(count))
      case CounterMsg.Halt => Next.Stop

  private def recorder(
      label: String,
      log: AtomicRef[Vector[String]]
  ): Destination[Int] =
    Destination.from[Int](
      send = event => log.updateAndGet(_ :+ s"$label $event").andThen(SendOutcome.Admitted),
      trySend = event => log.updateAndGet(_ :+ s"$label $event").andThen(Admission.Accepted)
    )

  // --- R603: Automatic request responder ---

  "R603 No explicit reply plumbing" in check {
    runtime.scope { scope =>
      for
        doubler <- scope.respond[Int, Int]()(value => Async.defer(value * 2))
        a <- doubler.ask(21)
        b <- doubler.tryAsk(4)
      yield
        assert(a == 42)
        assert(b == Present(8))
    }
  }

  "R603 Expected rejection" in check {
    runtime.scope { scope =>
      for
        checker <- scope.respond[Int, Result[String, Int]]() { value =>
          if value < 0 then Result.fail("negative")
          else Result.succeed(value)
        }
        first <- checker.ask(-1)
        second <- checker.ask(5)
        st <- checker.status
      yield
        assert(first == Result.fail("negative"))
        assert(second == Result.succeed(5))
        assert(st == ActorStatus.Running)
    }
  }

  "R603 Responder handler failure wakes pending callers" in check {
    for
      started <- gate
      release <- gate
      ready <- Fiber.Promise.init[RequestActor[Int, Int], Any]
      owner <- Fiber.init {
        Abort.run[StartError | Throwable] {
          runtime.scope { scope =>
            for
              failing <- scope.respond[Int, Int]() { value =>
                started.completeUnitDiscard.andThen(release.get).andThen {
                  if value == 0 then Abort.fail(Refused("zero"))
                  else value
                }
              }
              _ <- ready.completeDiscard(Result.succeed(failing))
              _ <- failing.join
            yield ()
          }
        }
      }
      failing <- ready.get
      first <- Fiber.init(Abort.run[ActorError](failing.ask(0)))
      _ <- started.get
      secondEntered <- gate
      second <- Fiber.init(
        secondEntered.completeUnitDiscard.andThen(Abort.run[ActorError](failing.ask(1)))
      )
      _ <- secondEntered.get
      _ <- release.completeUnitDiscard
      r1 <- first.get
      r2 <- second.get
      ownerRes <- owner.get
    yield
      assert(r1.failure.contains(ActorError.Failed(Refused("zero"))))
      assert(r2.failure.contains(ActorError.Failed(Refused("zero"))))
      assert(ownerRes.failure.contains(Refused("zero")))
  }

  // --- R604: Serialized service invocation ---

  "R604 Heterogeneous return types" in check {
    runtime.scope { scope =>
      for
        account <- scope.create(new Account(10))
        balance: Int <- account.ask(_.balance)
        text: String <- account.ask(s => Async.defer(s"balance ${s.balance}"))
      yield
        assert(balance == 10)
        assert(text == "balance 10")
    }
  }

  "R604 Ask error permits later calls" in check {
    runtime.scope { scope =>
      for
        account <- scope.create(new Account(10))
        failed <- Abort.run[ActorError | Throwable](
          account.ask { s =>
            s.balance -= 30
            if s.balance < 0 then Abort.fail(Refused("overdrawn"))
            else s.balance
          }
        )
        after <- account.ask(_.balance)
        st <- account.status
      yield
        assert(failed.failure.contains(Refused("overdrawn")))
        assert(after == -20)
        assert(st == ActorStatus.Running)
    }
  }

  "R604 Serialized calls run one at a time on the service task" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        account <- scope.create(new Account(0))
        first <- Fiber.init(
          account.ask { s =>
            s.log = s.log :+ "first starts"
            started.completeUnitDiscard.andThen(release.get).andThen {
              s.log = s.log :+ "first ends"
            }
          }
        )
        _ <- started.get
        secondEntered <- gate
        second <- Fiber.init(
          secondEntered.completeUnitDiscard.andThen(account.ask(s => s.log = s.log :+ "second"))
        )
        _ <- secondEntered.get
        secondDoneWhileBlocked <- second.done
        _ <- release.completeUnitDiscard
        _ <- first.get
        _ <- second.get
        log <- account.ask(_.log)
      yield
        assert(!secondDoneWhileBlocked)
        assert(log == Vector("first starts", "first ends", "second"))
    }
  }

  "R604 Tell failure reaches owner" in check {
    for
      cleanups <- AtomicInt.init(0)
      ownerOutcome <- Abort.run[StartError | ActorError | Throwable] {
        runtime.scope { scope =>
          for
            account <- scope.create(
              new Account(0),
              cleanup = onStop(cleanups.incrementAndGet.unit)
            )
            _ <- account.tell(_ => Abort.fail(Refused("tell")))
            _ <- Async.never
          yield ()
        }
      }
      count <- cleanups.get
    yield
      assert(ownerOutcome.failure.contains(Refused("tell")))
      assert(count == 1)
  }

  // --- R605: Service lifecycle operations ---

  "R605 Close a service with queued calls" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        account <- scope.create(new Account(0))
        running <- Fiber.init(
          account.ask { s =>
            started.completeUnitDiscard.andThen(release.get).andThen {
              s.balance += 1
              s.balance
            }
          }
        )
        _ <- started.get
        queuedEntered <- gate
        queued <- Fiber.init(
          queuedEntered.completeUnitDiscard.andThen(
            Abort.run[ActorError | Throwable](account.ask(_.balance))
          )
        )
        _ <- queuedEntered.get
        queuedDoneBeforeClose <- queued.done
        _ <- account.close
        queuedOutcome <- queued.get
        _ <- release.completeUnitDiscard
        runningValue <- running.get
        end <- account.join
        st <- account.status
      yield
        assert(!queuedDoneBeforeClose)
        assert(queuedOutcome.failure.contains(ActorError.Closed))
        assert(runningValue == 1)
        assert(end == ActorEnd.Completed)
        assert(st == ActorStatus.Ended(ActorEnd.Completed))
    }
  }

  "R605 Service drain and cancel" in check {
    runtime.scope { scope =>
      for
        observed <- AtomicInt.init(0)
        account <- scope.create(new Account(0))
        _ <- account.tell { s =>
          s.balance += 5
          observed.set(s.balance)
        }
        drained <- account.drain
        applied <- observed.get
        late <- Abort.run[ActorError](account.tell(_.balance += 1))
        other <- scope.create(new Account(0))
        cancelled <- other.cancel
        st <- other.status
      yield
        assert(drained == ActorEnd.Completed)
        assert(applied == 5)
        assert(late.failure.contains(ActorError.Closed))
        assert(cancelled == ActorEnd.Cancelled)
        assert(st == ActorStatus.Ended(ActorEnd.Cancelled))
    }
  }

  "R605 Service and responder share bounded admission timeout rules" in ActorTestClock.run { time =>
    check {
      runtime.scope { scope =>
        for
          started <- gate
          release <- gate
          account <- scope.create(new Account(0), mailbox = cap1)
          _ <- account.tell(_ => started.completeUnitDiscard.andThen(release.get))
          _ <- started.get
          _ <- account.tell(_.balance += 1)
          timed <- Fiber.init(
            Abort.run[ActorError | Throwable](
              account.ask(_.balance, wait = WaitPolicy.Within(limit20ms))
            )
          )
          _ <- time.awaitPending()
          _ <- time.advance(limit20ms)
          timedRes <- timed.get
          _ <- release.completeUnitDiscard
          bal <- account.ask(_.balance)
          responder <- scope.respond[Int, Int](mailbox = cap1)(n => n)
          _ <- responder.close
          closedRes <- Abort.run[ActorError](responder.ask(1))
        yield
          assert(timedRes.failure.contains(ActorError.TimedOut(limit20ms)))
          assert(bal == 1)
          assert(closedRes.failure.contains(ActorError.Closed))
      }
    }
  }

  // --- R606: Typed message destinations ---

  "R606 Map an event to a protocol" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        log <- AtomicRef.init(Vector.empty[String])
        desk <- scope.start(0, mailbox = cap1) { (count, msg: DeskMsg) =>
          msg match
            case DeskMsg.Slow(reply) =>
              started.completeUnitDiscard
                .andThen(release.get)
                .andThen(reply.send(count + 1))
                .andThen(Next.Continue(count + 1))
            case DeskMsg.Noted(text) =>
              log.updateAndGet(_ :+ text).andThen(Next.Continue(count))
            case DeskMsg.Count(reply) =>
              reply.send(count).andThen(Next.Continue(count))
            case _ => Next.Continue(count)
        }
        dest = desk.ref.toDestination
        mapped: Destination[Int] = dest.contramap(n => DeskMsg.Noted(s"n=$n"))
        slowCall <- Fiber.init(desk.ref.ask(DeskMsg.Slow.apply))
        _ <- started.get
        admitted <- mapped.trySend(1)
        q1 <- desk.ref.queuedCount
        directFull <- dest.trySend(DeskMsg.Noted("direct"))
        mappedFull <- mapped.trySend(2)
        _ <- release.completeUnitDiscard
        slowVal <- slowCall.get
        _ <- dest.send(DeskMsg.Noted("after"))
        total <- desk.ref.ask(DeskMsg.Count.apply)
        entries <- log.get
      yield
        assert(admitted == Admission.Accepted)
        assert(q1 == 1)
        assert(directFull == Admission.Full)
        assert(mappedFull == Admission.Full)
        assert(slowVal == 1)
        assert(total == 1)
        assert(entries == Vector("n=1", "after"))
    }
  }

  "R606 Ask a custom destination" in ActorTestClock.run { time =>
    check {
      for
        lateOutcome <- AtomicRef.init(Option.empty[ReplyOutcome])
        heldReply <- Fiber.Promise.init[Reply[Int], Any]
        answering = Destination.from[Reply[Int]](
          send = reply => reply.send(77).andThen(SendOutcome.Admitted),
          trySend = _ => Admission.Accepted
        )
        silent = Destination.from[Reply[Int]](
          send =
            reply => heldReply.completeDiscard(Result.succeed(reply)).andThen(SendOutcome.Admitted),
          trySend = _ => Admission.Accepted
        )
        refusing = Destination.from[Reply[Int]](
          send = _ => SendOutcome.Rejected,
          trySend = _ => Admission.Closed
        )
        ok <- answering.ask[Int](identity)
        timedTry <- Fiber.init(silent.tryAsk[Int](identity, wait = WaitPolicy.Within(limit25ms)))
        _ <- heldReply.get
        _ <- time.awaitPending()
        _ <- time.advance(limit25ms)
        tryRes <- timedTry.get
        reply <- heldReply.get
        exp <- reply.send(99)
        _ <- lateOutcome.set(Some(exp))
        refused <- Abort.run[ActorError](refusing.ask[Int](identity))
      yield
        assert(ok == 77)
        assert(tryRes == Absent)
        assert(exp == ReplyOutcome.Expired)
        assert(refused.failure.contains(ActorError.DestinationClosed))
    }
  }

  "R606 Adapt replies, channels, and actor references" in check {
    runtime.scope { scope =>
      for
        replyProbe <- AtomicRef.init(Option.empty[ReplyProbe])
        logged <- gate
        desk <- scope.start(42) { (count, msg: DeskMsg) =>
          msg match
            case DeskMsg.ViaDest(reply) =>
              val dest = Destination.fromReply(reply)
              for
                first <- dest.trySend(count)
                second <- dest.trySend(count)
                third <- Abort.run[ActorError](dest.send(count))
                _ <- replyProbe.set(Some(ReplyProbe(first, second, third.failure)))
                _ <- logged.completeUnitDiscard
              yield Next.Continue(count)
            case _ => Next.Continue(count)
        }
        viaReply <- desk.ref.ask(DeskMsg.ViaDest.apply)
        _ <- logged.get
        observedProbe <- replyProbe.get
        ch <- Channel.init[Int](1)
        chDest = Destination.fromChannel(ch)
        _ <- chDest.send(1)
        chFull <- chDest.trySend(2)
        taken <- ch.take
        _ <- ch.close
        chClosedTry <- chDest.trySend(3)
        chClosedSend <- Abort.run[ActorError](chDest.send(4))
        // Genuine forwarding ActorRef wrapper + contramap preserve ask close and failure semantics (J214-C13).
        started <- gate
        release <- gate
        target <- scope.start(0) { (s, msg: DeskMsg) =>
          msg match
            case DeskMsg.Slow(reply) =>
              started.completeUnitDiscard
                .andThen(release.get)
                .andThen(reply.send(s + 1))
                .andThen(Next.Continue(s + 1))
            case DeskMsg.Count(reply) => reply.send(s).andThen(Next.Continue(s))
            case _ => Next.Continue(s)
        }
        forwarded: ActorRef[DeskMsg] = forwardRef(target.ref)
        mappedAsk = forwarded.toDestination.contramap[Reply[Int]](DeskMsg.Count.apply)
        slow <- Fiber.init(target.ref.ask(DeskMsg.Slow.apply))
        _ <- started.get
        queued <- Fiber.init(Abort.run[ActorError](mappedAsk.ask[Int](identity)))
        _ <- awaitUntil(target.ref.queuedCount.map(_ == 1))
        _ <- target.close
        queuedRes <- queued.get
        _ <- release.completeUnitDiscard
        slowVal <- slow.get
        fwdFailRes <- Abort.run[StartError | Throwable] {
          runtime.scope { inner =>
            for
              failing <- inner.start(0) { (_, msg: DeskMsg) =>
                msg match
                  case DeskMsg.Fail(_) => Abort.fail(Boom("fwd"))
                  case _ => Next.Continue(0)
              }
              fwdFailDest =
                forwardRef(failing.ref).toDestination.contramap[Reply[Int]](DeskMsg.Fail.apply)
              res <- Abort.run[ActorError](fwdFailDest.ask[Int](identity))
            yield assert(res.failure.contains(ActorError.Failed(Boom("fwd"))))
          }
        }
      yield
        assert(viaReply == 42)
        assert(
          observedProbe.contains(
            ReplyProbe(Admission.Accepted, Admission.Closed, Present(ActorError.DestinationClosed))
          )
        )
        assert(chFull == Admission.Full)
        assert(taken == 1)
        assert(chClosedTry == Admission.Closed)
        assert(chClosedSend.failure.contains(ActorError.DestinationClosed))
        assert(queuedRes.failure.contains(ActorError.Closed))
        assert(slowVal == 1)
        assert(fwdFailRes.failure.contains(Boom("fwd")))
    }
  }

  // --- R607: Scoped publish and subscribe ---

  "R607 Fan-out to actors" in check {
    runtime.scope { scope =>
      for
        release <- gate
        slowSum <- AtomicInt.init(0)
        fastSum <- AtomicInt.init(0)
        topic <- Topic.create[Int]
        slow <- scope.start(0) { (sum, event: Int) =>
          release.get
            .andThen(slowSum.set(sum + event))
            .andThen(Next.Continue(sum + event))
        }
        fast <- scope.start(0) { (sum, event: Int) =>
          fastSum.set(sum + event).andThen(Next.Continue(sum + event))
        }
        _ <- scope.subscribe(topic, slow.ref.toDestination)
        _ <- scope.subscribe(topic, fast.ref.toDestination)
        _ <- topic.publish(5)
        _ <- topic.publish(6)
        _ <- awaitUntil(fastSum.get.map(_ == 11))
        _ <- release.completeUnitDiscard
        _ <- awaitUntil(slowSum.get.map(_ == 11))
        sTotal <- slowSum.get
        fTotal <- fastSum.get
      yield
        assert(sTotal == 11)
        assert(fTotal == 11)
    }
  }

  "R607 Scope removes subscriptions" in check {
    for
      log <- AtomicRef.init(Vector.empty[String])
      countAfterInner <- runtime.scope { outer =>
        for
          topic <- Topic.create[Int]
          _ <- outer.subscribe(topic, recorder("outer", log))
          _ <- runtime.scope { inner =>
            for
              _ <- inner.subscribe(topic, recorder("inner", log))
              _ <- topic.publish(1)
            yield ()
          }
          count <- topic.subscriberCount
          _ <- topic.publish(2)
        yield count
      }
      entries <- log.get
    yield
      assert(countAfterInner.value == 1)
      assert(entries == Vector("outer 1", "inner 1", "outer 2"))
  }

  "R607 Subscriber backpressure and partial delivery" in check {
    for
      log <- AtomicRef.init(Vector.empty[String])
      started <- gate
      release <- gate
      _ <- runtime.scope { scope =>
        for
          topic <- Topic.create[Int]
          full <- scope.start((), mailbox = cap1) { (_, event: Int) =>
            log
              .updateAndGet(_ :+ s"full got $event")
              .andThen(started.completeUnitDiscard)
              .andThen(release.get)
              .andThen(Next.Continue(()))
          }
          _ <- full.ref.send(0)
          _ <- started.get
          _ <- full.ref.send(0)
          firstDelivered <- gate
          firstDest = Destination.from[Int](
            send = e =>
              log
                .updateAndGet(_ :+ s"first $e")
                .andThen(firstDelivered.completeUnitDiscard)
                .andThen(SendOutcome.Admitted),
            trySend = _ => Admission.Accepted
          )
          _ <- scope.subscribe(topic, firstDest)
          _ <- scope.subscribe(topic, full.ref.toDestination)
          _ <- scope.subscribe(topic, recorder("third", log))
          pub <- Fiber.init(topic.publish(7))
          _ <- firstDelivered.get
          _ <- awaitUntil(full.ref.waitingSenders.map(_ == 1))
          qBefore <- full.ref.queuedCount
          _ <- pub.interruptAwait
          qAfter <- full.ref.queuedCount
          _ <- release.completeUnitDiscard
        yield
          assert(qBefore == 1)
          assert(qAfter == 1)
      }
      entries <- log.get
    yield
      assert(entries.contains("first 7"))
      assert(!entries.exists(_.startsWith("third")))
      assert(!entries.contains("full got 7"))
  }

  "R607 Snapshot stability, closed pruning, and topic close" in check {
    for
      snapLog <- AtomicRef.init(Vector.empty[String])
      started <- gate
      release <- gate
      _ <- runtime.scope { scope =>
        for
          topic <- Topic.create[Int]
          blocking = Destination.from[Int](
            send = e =>
              snapLog
                .updateAndGet(_ :+ s"blocking $e")
                .andThen(started.completeUnitDiscard)
                .andThen(release.get)
                .andThen(SendOutcome.Admitted),
            trySend = _ => Admission.Accepted
          )
          _ <- scope.subscribe(topic, blocking)
          leaver <- scope.subscribe(topic, recorder("leaver", snapLog))
          pub1 <- Fiber.init(topic.publish(1))
          _ <- started.get
          _ <- scope.subscribe(topic, recorder("joiner", snapLog))
          _ <- leaver.unsubscribe
          _ <- release.completeUnitDiscard
          _ <- pub1.get
          _ <- topic.publish(2)
        yield ()
      }
      entries <- snapLog.get
      // Closed destination pruning + custom error + topic close
      pruneLog <- AtomicRef.init(Vector.empty[String])
      errLog <- AtomicRef.init(Vector.empty[String])
      results <- runtime.scope { scope =>
        for
          topic <- Topic.create[Int]
          ended <- scope.start(())((_, _: Int) => Next.Stop)
          _ <- ended.ref.send(0)
          _ <- ended.join
          _ <- scope.subscribe(topic, ended.ref.toDestination)
          _ <- scope.subscribe(topic, recorder("live", pruneLog))
          beforeCount <- topic.subscriberCount
          _ <- topic.publish(1)
          afterCount <- topic.subscriberCount
          _ <- topic.close
          afterCloseCount <- topic.subscriberCount
          pubClosed <- Abort.run[TopicError | Throwable](topic.publish(2))
          subClosed <- Abort.run[TopicError](scope.subscribe(topic, recorder("late", pruneLog)))
          // Custom destination error stops later deliveries after earlier admission
          errTopic <- Topic.create[Int]
          _ <- scope.subscribe(errTopic, recorder("first", errLog))
          _ <- scope.subscribe(
            errTopic,
            Destination.from[Int](
              send = _ => Abort.fail(Unwritable),
              trySend = _ => Admission.Closed
            )
          )
          _ <- scope.subscribe(errTopic, recorder("third", errLog))
          pubErr <- Abort.run[TopicError | Throwable](errTopic.publish(9))
        yield (beforeCount, afterCount, afterCloseCount, pubClosed, subClosed, pubErr)
      }
      prunedEntries <- pruneLog.get
      errEntries <- errLog.get
    yield
      assert(entries == Vector("blocking 1", "leaver 1", "blocking 2", "joiner 2"))
      val (beforeCount, afterCount, afterCloseCount, pubClosed, subClosed, pubErr) = results
      assert(beforeCount.value == 2)
      assert(afterCount.value == 1)
      assert(prunedEntries == Vector("live 1"))
      assert(afterCloseCount.value == 0)
      assert(pubClosed.failure.contains(TopicError.TopicClosed))
      assert(subClosed.failure.contains(TopicError.TopicClosed))
      assert(pubErr.failure.contains(Unwritable))
      assert(errEntries == Vector("first 9"))
  }

  // --- R608: Structured actor ownership ---

  "R608 Idle actor on normal scope exit" in check {
    for
      cleanups <- AtomicInt.init(0)
      pair <- runtime.scope { scope =>
        for
          idle <- scope.start(0, cleanup = onStop(cleanups.incrementAndGet.unit))((s, _: Int) =>
            Next.Continue(s)
          )
          receiver <- scope.startReceive(
            Receive.next[String],
            cleanup = onStop(cleanups.incrementAndGet.unit)
          )
        yield (idle, receiver)
      }
      (idle, receiver) = pair
      c <- cleanups.get
      idleEnd <- idle.join
      recvEnd <- receiver.join
      idleSt <- idle.status
      recvSt <- receiver.status
      late <- idle.ref.trySend(1)
    yield
      assert(c == 2)
      assert(idleEnd == ActorEnd.Cancelled)
      assert(recvEnd == ReceiveEnd.Cancelled)
      assert(idleSt == ActorStatus.Ended(ActorEnd.Cancelled))
      assert(recvSt == ActorStatus.Ended(ActorEnd.Cancelled))
      assert(late == Admission.Closed)
  }

  "R608 Parent completes normally" in check {
    for
      log <- AtomicRef.init(Vector.empty[String])
      grandchildReady <- gate
      childCell <- AtomicRef.init(Option.empty[ReceiveActor[Int, Int]])
      result <- runtime.scope { scope =>
        for
          parent <- scope.startReceiveWith[Int, Int]() { ctx =>
            Receive
              .eval {
                liftStart(
                  ctx.scope
                    .startReceiveWith[Int, Int](
                      cleanup = onStop(log.updateAndGet(_ :+ "child cleanup").unit)
                    ) { innerCtx =>
                      Receive
                        .eval {
                          liftStart(
                            innerCtx.scope
                              .start(
                                (),
                                cleanup = onStop(log.updateAndGet(_ :+ "grandchild cleanup").unit)
                              )((_, _: Int) => Next.Continue(()))
                          ).andThen(grandchildReady.completeUnitDiscard)
                        }
                        .andThen(Receive.next[Int])
                    }
                ).map(c => childCell.set(Some(c)))
                  .andThen(grandchildReady.get)
              }
              .andThen(Receive.done(42))
          }
          res <- parent.join
          _ <- log.updateAndGet(_ :+ "parent joined")
          child <- childCell.get
          childTry <- child.get.ref.trySend(1)
          childEnd <- child.get.join
        yield (res, childTry, childEnd)
      }
      entries <- log.get
    yield
      val (res, childTry, childEnd) = result
      assert(res == ReceiveEnd.Finished(42))
      assert(childTry == Admission.Closed)
      assert(childEnd == ReceiveEnd.Cancelled)
      assert(entries == Vector("grandchild cleanup", "child cleanup", "parent joined"))
  }

  "R608 Failure cancels siblings" in check {
    for
      siblingCleaned <- AtomicInt.init(0)
      siblingCell <- AtomicRef.init(Option.empty[Actor[Int]])
      outcome <- Abort.run[StartError | ActorError | Throwable] {
        runtime.scope { scope =>
          for
            sibling <- scope.start(
              0,
              cleanup = onStop(siblingCleaned.incrementAndGet.unit)
            )((s, _: Int) => Next.Continue(s))
            _ <- siblingCell.set(Some(sibling))
            failing <- scope.start(0)((_, _: Int) => Abort.fail(Boom("sibling")))
            _ <- failing.ref.send(1)
            _ <- Async.never
          yield ()
        }
      }
      c <- siblingCleaned.get
      sib <- siblingCell.get
      sibSt <- sib.get.status
    yield
      assert(outcome.failure.contains(Boom("sibling")))
      assert(c == 1)
      assert(sibSt == ActorStatus.Ended(ActorEnd.Cancelled))
  }

  "R608 Recovered receive" in check {
    runtime.scope { scope =>
      val program =
        Receive
          .next[Int]
          .flatMap { n =>
            if n < 0 then Receive.eval(Abort.fail(Boom("neg")))
            else Receive.done(n)
          }
          .recover(_ => Receive.next[Int])
      for
        actor <- scope.startReceive(program)
        _ <- actor.ref.send(-1)
        _ <- actor.ref.send(99)
        res <- actor.join
      yield assert(res == ReceiveEnd.Finished(99))
    }
  }

  "R608 Escaped scope handle" in check {
    for
      escaped <- runtime.scope(scope => scope)
      topic <- Topic.create[Int]
      s1 <- Abort.run[StartError](escaped.start(0)((s, _: Int) => Next.Continue(s)))
      s2 <- Abort.run[StartError](escaped.respond[Int, Int]()(n => n))
      s3 <- Abort.run[StartError](escaped.create(0))
      s4 <- Abort.run[TopicError](
        escaped.subscribe(
          topic,
          Destination.from[Int](_ => SendOutcome.Admitted, _ => Admission.Accepted)
        )
      )
    yield
      assert(s1.failure.contains(StartError.ScopeClosed))
      assert(s2.failure.contains(StartError.ScopeClosed))
      assert(s3.failure.contains(StartError.ScopeClosed))
      assert(s4.failure.contains(TopicError.ScopeClosed))
  }

  "R608 Nested scope as failure boundary" in check {
    runtime.scope { outer =>
      for
        survivor <- outer.respond[Int, Int]()(n => n + 1)
        innerOutcome <- Abort.run[StartError | ActorError | Throwable] {
          runtime.scope { inner =>
            for
              broken <- inner.start(0)((_, _: Int) => Abort.fail(Boom("inner")))
              _ <- broken.ref.send(1)
              _ <- Async.never
            yield ()
          }
        }
        answer <- survivor.ask(41)
        st <- survivor.status
      yield
        assert(innerOutcome.failure.contains(Boom("inner")))
        assert(answer == 42)
        assert(st == ActorStatus.Running)
    }
  }

  "R608 Scope exit with actor asking blocked sibling returns normally" in check {
    for
      completed <- AtomicInt.init(0)
      _ <- Kyo.foreachDiscard(Vector(1, 2, 3, 4)) { _ =>
        for
          started <- gate
          block <- gate
          _ <- runtime.scope { scope =>
            for
              blocked <- scope.start(()) { (_, msg: DeskMsg) =>
                msg match
                  case DeskMsg.Slow(_) =>
                    started.completeUnitDiscard.andThen(block.get).andThen(Next.Continue(()))
                  case _ => Next.Continue(())
              }
              asker <- scope.start(()) { (_, _: Int) =>
                Abort.run[ActorError](blocked.ref.ask(DeskMsg.Slow.apply)).map {
                  case Result.Success(_) => Next.Continue(())
                  case Result.Failure(ActorError.Closed) => Next.Stop
                  case Result.Failure(other) => Abort.fail(new RuntimeException(other.toString))
                  case Result.Panic(err) => throw err
                }
              }
              _ <- asker.ref.send(1)
              _ <- started.get
            yield ()
          }
          _ <- completed.incrementAndGet
        yield ()
      }
      n <- completed.get
    yield assert(n == 4)
  }

  // --- R609: Initialization and cleanup bounds ---

  "R609 Initialization failure" in check {
    for
      released <- AtomicInt.init(0)
      outcomes <- runtime.scope { scope =>
        for
          sibling <- scope.respond[Int, Int]()(n => n * 3)
          failedInit <- Abort.run[StartError | Throwable] {
            scope.startWith[Int, Int](setup =>
              setup
                .onStop(released.incrementAndGet.unit)
                .andThen(Abort.fail(Boom("init")))
            )((_, s, m) => Next.Continue(s + m))
          }
          failedInitAndCleanup <- Abort.run[StartError | Throwable] {
            scope.startWith[Int, Int](setup =>
              setup
                .onStop(released.incrementAndGet.andThen(Abort.fail(Boom("init-cleanup"))))
                .andThen(Abort.fail(Boom("init2")))
            )((_, s, m) => Next.Continue(s + m))
          }
          sibVal <- sibling.ask(7)
          sibSt <- sibling.status
        yield (failedInit, failedInitAndCleanup, sibVal, sibSt)
      }
      count <- released.get
    yield
      val (f1, f2, sibVal, sibSt) = outcomes
      assert(f1.failure.contains(Boom("init")))
      assert(f2.failure.contains(CleanupFailed(Boom("init-cleanup"), Some(Boom("init2")))))
      assert(sibVal == 21)
      assert(sibSt == ActorStatus.Running)
      assert(count == 2)
  }

  "R609 Cleanup exceeds its budget" in ActorTestClock.run { time =>
    check {
      for
        cleanupEntered <- gate
        acquiredReleased <- AtomicInt.init(0)
        // Normal exit with stalled cleanup exceeds limit
        normalExit <- Fiber.init {
          Abort.run[StartError | Throwable] {
            runtime.scope { scope =>
              for _ <- scope.startWith[Int, Int](
                  setup =>
                    for
                      _ <- setup.acquireRelease(Sync.defer("conn"))(_ =>
                        acquiredReleased.incrementAndGet.unit
                      )
                      _ <- setup.onStop(cleanupEntered.completeUnitDiscard.andThen(Async.never))
                    yield 0,
                  cleanupLimit = limit50ms
                )((_, s, m) => Next.Continue(s + m))
              yield ()
            }
          }
        }
        _ <- cleanupEntered.get
        _ <- time.awaitPending()
        _ <- time.advance(limit50ms)
        normalRes <- normalExit.get
        relCount <- acquiredReleased.get
        // Primary error + stalled cleanup retains primary cause
        primaryCleanupEntered <- gate
        primaryExit <- Fiber.init {
          Abort.run[StartError | ActorError | Throwable] {
            runtime.scope { scope =>
              for
                a <- scope.start(
                  (),
                  cleanup = onStopWithin(
                    limit50ms,
                    primaryCleanupEntered.completeUnitDiscard.andThen(Async.never)
                  )
                )((_, _: Int) => Abort.fail(Boom("handler")))
                _ <- a.ref.send(1)
                _ <- Async.never
              yield ()
            }
          }
        }
        _ <- primaryCleanupEntered.get
        _ <- time.awaitPending()
        _ <- time.advance(limit50ms)
        primaryRes <- primaryExit.get
      yield
        assert(normalRes.failure.contains(CleanupTimedOut(limit50ms)))
        assert(relCount == 1)
        assert(primaryRes.failure.contains(CleanupTimedOut(limit50ms, Some(Boom("handler")))))
    }
  }

  "R609 Cleanup failure preserves primary cause" in check {
    for
      actorCell <- AtomicRef.init(Option.empty[Actor[Int]])
      outcome <- Abort.run[StartError | ActorError | Throwable] {
        runtime.scope { scope =>
          for
            a <- scope.start(
              (),
              cleanup = onStop(Abort.fail(Boom("cleanup")))
            )((_, _: Int) => Abort.fail(Boom("primary")))
            _ <- actorCell.set(Some(a))
            _ <- a.ref.send(1)
            _ <- Async.never
          yield ()
        }
      }
      a <- actorCell.get
      st <- a.get.status
    yield
      val expected = CleanupFailed(Boom("cleanup"), Some(Boom("primary")))
      assert(outcome.failure.contains(expected))
      assert(st == ActorStatus.Ended(ActorEnd.Failed(expected)))
  }

  // --- R610: Ask termination before cleanup and mailbox-closed status ---

  "R610 Ask blocked on full mailbox observes actor failure" in check {
    for
      started <- gate
      failGate <- gate
      cleanupGate <- gate
      ready <- Fiber.Promise.init[ActorRef[LoadMsg], Any]
      owner <- Fiber.init {
        Abort.run[StartError | Throwable] {
          runtime.scope { scope =>
            for
              worker <- scope.start(
                (),
                mailbox = cap1,
                cleanup = onStop(cleanupGate.get)
              ) { (_, msg: LoadMsg) =>
                msg match
                  case LoadMsg.Block =>
                    started.completeUnitDiscard
                      .andThen(failGate.get)
                      .andThen(Abort.fail(Boom("full")))
                  case LoadMsg.Filler => Next.Continue(())
                  case LoadMsg.Request(reply) => reply.send(1).andThen(Next.Continue(()))
              }
              _ <- ready.completeDiscard(Result.succeed(worker.ref))
              _ <- worker.join
            yield ()
          }
        }
      }
      ref <- ready.get
      _ <- ref.send(LoadMsg.Block)
      _ <- started.get
      _ <- ref.send(LoadMsg.Filler)
      blockedAsk <- Fiber.init(Abort.run[ActorError](ref.ask(LoadMsg.Request.apply)))
      _ <- awaitUntil(ref.waitingSenders.map(_ == 1))
      _ <- failGate.completeUnitDiscard
      // Blocked ask must wake with Failed(Boom) BEFORE cleanupGate is opened!
      askRes <- blockedAsk.get
      _ <- cleanupGate.completeUnitDiscard
      _ <- owner.get
    yield assert(askRes.failure.contains(ActorError.Failed(Boom("full"))))
  }

  "R610 Ask to already failed actor observes failure" in check {
    for
      refCell <- AtomicRef.init(Option.empty[ActorRef[DeskMsg]])
      _ <- Abort.run[StartError | ActorError | Throwable] {
        runtime.scope { scope =>
          for
            a <- scope.start(())((_, _: DeskMsg) => Abort.fail(Boom("dead")))
            _ <- refCell.set(Some(a.ref))
            _ <- a.ref.send(DeskMsg.Noted("trigger"))
            _ <- a.join
          yield ()
        }
      }
      ref <- refCell.get
      askRes <- Abort.run[ActorError](ref.get.ask(DeskMsg.Count.apply))
      sendTry <- ref.get.trySend(DeskMsg.Noted("late"))
    yield
      assert(askRes.failure.contains(ActorError.Failed(Boom("dead"))))
      assert(sendTry == Admission.Closed)
  }

  "R610 Receive mailbox-closed status" in check {
    runtime.scope { scope =>
      for
        bare <- scope.startReceive(Receive.next[Int])
        _ <- bare.close
        joined <- bare.join
        st <- bare.status
        handled <- scope.startReceive(Receive.next[Int].onClosed(Receive.done(-1)))
        _ <- handled.close
        handledJoined <- handled.join
        handledSt <- handled.status
      yield
        assert(joined == ReceiveEnd.MailboxClosed)
        assert(st == ActorStatus.Ended(ActorEnd.MailboxClosed))
        assert(handledJoined == ReceiveEnd.Finished(-1))
        assert(handledSt == ActorStatus.Ended(ActorEnd.Completed))
    }
  }

  // --- R611: Pinned core admission, self-messaging, and request parity ---

  "R611 Counter with default settings" in check {
    runtime.scope { scope =>
      for
        counter <- scope.start(0)(handleCounter)
        _ <- counter.ref.send(CounterMsg.Increment)
        total <- counter.ref.ask(CounterMsg.Read.apply)
      yield assert(total == 1)
    }
  }

  "R611 Concurrent producers" in check {
    runtime.scope { scope =>
      for
        log <- AtomicRef.init(Vector.empty[String])
        started1 <- gate
        release1 <- gate
        started2 <- gate
        release2 <- gate
        counter <- scope.start(0) { (state, msg: CounterMsg) =>
          msg match
            case CounterMsg.Increment =>
              val (stGate, relGate) =
                if state == 0 then (started1, release1) else (started2, release2)
              log
                .updateAndGet(_ :+ s"start $state")
                .andThen(stGate.completeUnitDiscard)
                .andThen(relGate.get)
                .andThen(log.updateAndGet(_ :+ s"end $state"))
                .andThen(Next.Continue(state + 1))
            case CounterMsg.Read(reply) => reply.send(state).andThen(Next.Continue(state))
            case _ => Next.Continue(state)
        }
        p1 <- Fiber.init(counter.ref.send(CounterMsg.Increment))
        p2 <- Fiber.init(counter.ref.send(CounterMsg.Increment))
        _ <- started1.get
        _ <- release1.completeUnitDiscard
        _ <- started2.get
        _ <- release2.completeUnitDiscard
        _ <- p1.get
        _ <- p2.get
        total <- counter.ref.ask(CounterMsg.Read.apply)
        entries <- log.get
      yield
        assert(total == 2)
        assert(entries == Vector("start 0", "end 0", "start 1", "end 1"))
    }
  }

  "R611 Independent actors" in check {
    runtime.scope { scope =>
      for
        block <- gate
        waiting <- scope.start(())((_, _: Int) => block.get.andThen(Next.Continue(())))
        counter <- scope.start(0)(handleCounter)
        _ <- waiting.ref.send(1)
        _ <- counter.ref.send(CounterMsg.Increment)
        total <- counter.ref.ask(CounterMsg.Read.apply)
        _ <- block.completeUnitDiscard
      yield assert(total == 1)
    }
  }

  "R611 Full mailbox" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        log <- AtomicRef.init(Vector.empty[Int])
        worker <- scope.start((), mailbox = cap1) { (_, work: WorkMsg) =>
          work match
            case WorkMsg.Block =>
              started.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
            case WorkMsg.Item(v) =>
              log.updateAndGet(_ :+ v).andThen(Next.Continue(()))
            case WorkMsg.End => Next.Stop
        }
        _ <- worker.ref.send(WorkMsg.Block)
        _ <- started.get
        _ <- worker.ref.send(WorkMsg.Item(1))
        fullTry <- worker.ref.trySend(WorkMsg.Item(99))
        blocked <- Fiber.init(worker.ref.send(WorkMsg.Item(2)))
        _ <- awaitUntil(worker.ref.waitingSenders.map(_ == 1))
        qBefore <- worker.ref.queuedCount
        _ <- release.completeUnitDiscard
        _ <- blocked.get
        _ <- worker.ref.send(WorkMsg.End)
        _ <- worker.join
        entries <- log.get
      yield
        assert(fullTry == Admission.Full)
        assert(qBefore == 1)
        assert(entries == Vector(1, 2))
    }
  }

  "R611 Non-matches still occupy capacity" in check {
    runtime.scope { scope =>
      for
        inspected <- gate
        actor <- scope.startReceive(
          Receive.select[Int, Int] { n =>
            if n > 10 then Present(n)
            else inspected.completeUnitDiscard.andThen(Absent)
          },
          mailbox = cap1
        )
        first <- actor.ref.trySend(1)
        _ <- inspected.get
        second <- actor.ref.trySend(2)
        q <- actor.ref.queuedCount
      yield
        assert(first == Admission.Accepted)
        assert(second == Admission.Full)
        assert(q == 1)
    }
  }

  "R611 Unbounded opt-in" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        count <- AtomicInt.init(0)
        worker <- scope.start((), mailbox = MailboxPolicy.Unbounded) { (_, work: WorkMsg) =>
          work match
            case WorkMsg.Block =>
              started.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
            case WorkMsg.Item(_) => count.incrementAndGet.andThen(Next.Continue(()))
            case WorkMsg.End => Next.Stop
        }
        _ <- worker.ref.send(WorkMsg.Block)
        _ <- started.get
        results <- Kyo.foreach((0 until 300).toVector)(v => worker.ref.trySend(WorkMsg.Item(v)))
        q <- worker.ref.queuedCount
        _ <- release.completeUnitDiscard
        _ <- worker.ref.send(WorkMsg.End)
        _ <- worker.join
        processed <- count.get
      yield
        assert(results.forall(_ == Admission.Accepted))
        assert(q == 300)
        assert(processed == 300)
    }
  }

  "R611 Cancel a blocked producer" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        log <- AtomicRef.init(Vector.empty[Int])
        worker <- scope.start((), mailbox = cap1) { (_, work: WorkMsg) =>
          work match
            case WorkMsg.Block =>
              started.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
            case WorkMsg.Item(v) => log.updateAndGet(_ :+ v).andThen(Next.Continue(()))
            case WorkMsg.End => Next.Stop
        }
        _ <- worker.ref.send(WorkMsg.Block)
        _ <- started.get
        _ <- worker.ref.send(WorkMsg.Item(1))
        producer <- Fiber.init(worker.ref.send(WorkMsg.Item(2)))
        _ <- awaitUntil(worker.ref.waitingSenders.map(_ == 1))
        _ <- producer.interruptAwait
        q <- worker.ref.queuedCount
        _ <- release.completeUnitDiscard
        _ <- worker.ref.send(WorkMsg.End)
        _ <- worker.join
        entries <- log.get
      yield
        assert(q == 1)
        assert(entries == Vector(1))
    }
  }

  "R611 Cancel after admission" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        admitted <- gate
        log <- AtomicRef.init(Vector.empty[Int])
        worker <- scope.start((), mailbox = cap4) { (_, work: WorkMsg) =>
          work match
            case WorkMsg.Block =>
              started.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
            case WorkMsg.Item(v) => log.updateAndGet(_ :+ v).andThen(Next.Continue(()))
            case WorkMsg.End => Next.Stop
        }
        _ <- worker.ref.send(WorkMsg.Block)
        _ <- started.get
        producer <- Fiber.init(
          worker.ref
            .send(WorkMsg.Item(7))
            .andThen(admitted.completeUnitDiscard)
            .andThen(Async.never)
        )
        _ <- admitted.get
        _ <- producer.interruptAwait
        _ <- release.completeUnitDiscard
        _ <- worker.ref.send(WorkMsg.End)
        _ <- worker.join
        entries <- log.get
      yield assert(entries == Vector(7))
    }
  }

  "R611 Non-waiting send on full and closed" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        worker <- scope.start((), mailbox = cap1) { (_, work: WorkMsg) =>
          work match
            case WorkMsg.Block =>
              started.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(()))
            case WorkMsg.Item(_) => Next.Continue(())
            case WorkMsg.End => Next.Stop
        }
        _ <- worker.ref.send(WorkMsg.Block)
        _ <- started.get
        accepted <- worker.ref.trySend(WorkMsg.End)
        full <- worker.ref.trySend(WorkMsg.Item(1))
        _ <- release.completeUnitDiscard
        _ <- worker.join
        closedTry <- worker.ref.trySend(WorkMsg.Item(2))
        closedSend <- Abort.run[ActorError](worker.ref.send(WorkMsg.Item(3)))
      yield
        assert(accepted == Admission.Accepted)
        assert(full == Admission.Full)
        assert(closedTry == Admission.Closed)
        assert(closedSend.failure.contains(ActorError.Closed))
    }
  }

  "R611 Busy actor yields between batches so another ready actor makes progress (admission_test.mbt:267)" in check {
    runtime.scope { scope =>
      for
        order <- AtomicRef.init(Vector.empty[String])
        bothDone <- gate
        busy <- scope.start(0, mailbox = MailboxPolicy.Unbounded) { (count, _: Int) =>
          Sync
            .defer {
              val deadline = java.lang.System.nanoTime() + 500_000L
              while java.lang.System.nanoTime() < deadline do ()
            }
            .andThen {
              if count == 199 then
                order
                  .updateAndGet(_ :+ "busy done")
                  .map(o => if o.size >= 2 then bothDone.completeUnitDiscard else ())
              else ()
            }
            .andThen(Next.Continue(count + 1))
        }
        other <- scope.start(()) { (_, _: Int) =>
          order
            .updateAndGet(_ :+ "other")
            .map(o => if o.size >= 2 then bothDone.completeUnitDiscard else ())
            .andThen(Next.Continue(()))
        }
        adms <- Kyo.foreach((0 until 200).toVector)(v => busy.ref.trySend(v))
        otherAdm <- other.ref.trySend(1)
        _ <- bothDone.get
        recorded <- order.get
      yield
        assert(adms.forall(_ == Admission.Accepted))
        assert(otherAdm == Admission.Accepted)
        assert(recorded == Vector("other", "busy done"))
    }
  }

  "R611 Chained one-message receive loop yields to another ready actor (admission_test.mbt:311)" in check {
    def cycle(ctx: ActorContext[Int]): Receive[Int, Unit] =
      Receive
        .receiveN[Int](MessageCount.one)(v => Sync.defer(ctx.reenqueue(v)).unit)
        .andThen(cycle(ctx))

    runtime.scope { scope =>
      for
        otherRan <- gate
        busy <- scope.startReceiveWith[Int, Unit]()(ctx => cycle(ctx))
        other <- scope.start(()) { (_, _: Int) =>
          otherRan.completeUnitDiscard.andThen(Next.Continue(()))
        }
        a1 <- busy.ref.trySend(0)
        a2 <- other.ref.trySend(1)
        _ <- otherRan.get
      yield
        assert(a1 == Admission.Accepted)
        assert(a2 == Admission.Accepted)
    }
  }

  "R611 Reenqueue keeps FIFO order" in check {
    runtime.scope { scope =>
      for
        ready <- gate
        actor <- scope.startReceiveWith[String, Vector[String]]() { ctx =>
          Receive.next[String].flatMap { first =>
            Receive.eval(ready.get.andThen(ctx.reenqueue("C"))).flatMap { adm =>
              Receive.next[String].zipWith(Receive.next[String]) { (second, third) =>
                assert(adm == Admission.Accepted)
                Vector(first, second, third)
              }
            }
          }
        }
        _ <- actor.ref.send("A")
        _ <- actor.ref.send("B")
        _ <- ready.completeUnitDiscard
        res <- actor.join
        selfActor <- scope.startReceiveWith[Int, Int]() { ctx =>
          Receive
            .eval(
              Abort
                .run[ActorError](ctx.self.send(5))
                .map(_.foldError(identity, e => Abort.fail(new IllegalStateException(e.toString))))
            )
            .andThen(Receive.next[Int])
        }
        selfRes <- selfActor.join
      yield
        assert(res == ReceiveEnd.Finished(Vector("A", "B", "C")))
        assert(selfRes == ReceiveEnd.Finished(5))
    }
  }

  "R611 Full self mailbox" in check {
    runtime.scope { scope =>
      for
        ready <- gate
        actor <- scope.startReceiveWith[String, (String, String, Admission, Int)](mailbox = cap1) {
          ctx =>
            Receive.next[String].flatMap { first =>
              Receive.eval(ready.get.andThen(ctx.reenqueue("again"))).flatMap { adm =>
                Receive.eval(ctx.self.queuedCount).flatMap { q =>
                  Receive.next[String].map(second => (first, second, adm, q))
                }
              }
            }
        }
        _ <- actor.ref.send("A")
        _ <- actor.ref.send("B")
        _ <- ready.completeUnitDiscard
        res <- actor.join
      yield assert(res == ReceiveEnd.Finished(("A", "B", Admission.Full, 1)))
    }
  }

  "R611 Concurrent requests" in check {
    runtime.scope { scope =>
      for
        started <- gate
        held <- AtomicRef.init(Option.empty[Reply[String]])
        desk <- scope.start(()) { (_, msg: DeskMsg) =>
          msg match
            case DeskMsg.Hold(reply) =>
              held.set(Some(reply)).andThen(started.completeUnitDiscard).andThen(Next.Continue(()))
            case DeskMsg.Release(reply) =>
              held.get
                .map(opt => opt.fold[Unit < Sync](())(_.send("first").unit))
                .andThen(reply.send("second"))
                .andThen(Next.Continue(()))
            case _ => Next.Continue(())
        }
        first <- Fiber.init(desk.ref.ask(DeskMsg.Hold.apply))
        _ <- started.get
        second <- desk.ref.ask(DeskMsg.Release.apply)
        firstVal <- first.get
      yield assert((firstVal, second) == ("first", "second"))
    }
  }

  "R611 Duplicate or late reply" in ActorTestClock.run { time =>
    check {
      runtime.scope { scope =>
        for
          started <- gate
          release <- gate
          log <- AtomicRef.init(Vector.empty[ReplyOutcome])
          desk <- scope.start(0) { (count, msg: DeskMsg) =>
            msg match
              case DeskMsg.Twice(reply) =>
                for
                  o1 <- reply.send(1)
                  o2 <- reply.send(2)
                  _ <- log.updateAndGet(_ ++ Vector(o1, o2))
                yield Next.Continue(count)
              case DeskMsg.Slow(reply) =>
                started.completeUnitDiscard
                  .andThen(release.get)
                  .andThen(reply.send(count + 1))
                  .map(o => log.updateAndGet(_ :+ o))
                  .andThen(Next.Continue(count + 1))
              case DeskMsg.Count(reply) => reply.send(count).andThen(Next.Continue(count))
              case _ => Next.Continue(count)
          }
          dup <- desk.ref.ask(DeskMsg.Twice.apply)
          timed <- Fiber.init(
            Abort.run[ActorError](
              desk.ref.ask(DeskMsg.Slow.apply, wait = WaitPolicy.Within(limit20ms))
            )
          )
          _ <- started.get
          _ <- time.awaitPending()
          _ <- time.advance(limit20ms)
          timedRes <- timed.get
          _ <- release.completeUnitDiscard
          after <- desk.ref.ask(DeskMsg.Count.apply)
          entries <- log.get
        yield
          assert(dup == 1)
          assert(timedRes.failure.contains(ActorError.TimedOut(limit20ms)))
          assert(after == 1)
          assert(
            entries == Vector(ReplyOutcome.Delivered, ReplyOutcome.Expired, ReplyOutcome.Expired)
          )
      }
    }
  }

  "R611 Different replies in one protocol" in check {
    runtime.scope { scope =>
      for
        counter <- scope.start(0)(handleCounter)
        _ <- counter.ref.send(CounterMsg.Increment)
        _ <- counter.ref.send(CounterMsg.Increment)
        count: Int <- counter.ref.ask(CounterMsg.Read.apply)
        text: String <- counter.ref.ask(CounterMsg.Describe.apply)
      yield
        assert(count == 2)
        assert(text == "count 2")
    }
  }

  "R611 Admission consumes the deadline" in ActorTestClock.run { time =>
    check {
      runtime.scope { scope =>
        for
          started1 <- gate
          release1 <- gate
          started2 <- gate
          release2 <- gate
          callIdx <- AtomicInt.init(0)
          desk <- scope.start(0, mailbox = cap1) { (count, msg: DeskMsg) =>
            msg match
              case DeskMsg.Slow(reply) =>
                callIdx.incrementAndGet.map {
                  case 1 =>
                    started1.completeUnitDiscard
                      .andThen(release1.get)
                      .andThen(reply.send(count + 1))
                      .andThen(Next.Continue(count + 1))
                  case 2 =>
                    started2.completeUnitDiscard
                      .andThen(release2.get)
                      .andThen(reply.send(count + 1))
                      .andThen(Next.Continue(count + 1))
                  case _ =>
                    reply.send(count + 1).andThen(Next.Continue(count + 1))
                }
              case _ => Next.Continue(count)
          }
          a1 <- Fiber.init(desk.ref.ask(DeskMsg.Slow.apply, wait = WaitPolicy.UntilStopped))
          _ <- started1.get
          a2 <- Fiber.init(desk.ref.ask(DeskMsg.Slow.apply, wait = WaitPolicy.UntilStopped))
          _ <- awaitUntil(desk.ref.queuedCount.map(_ == 1))
          a3 <- Fiber.init(
            Abort.run[ActorError](
              desk.ref.ask(DeskMsg.Slow.apply, wait = WaitPolicy.Within(limit250ms))
            )
          )
          _ <- time.awaitPending()
          _ <- time.advance(limit150ms)
          _ <- release1.completeUnitDiscard
          _ <- started2.get
          _ <- awaitUntil(desk.ref.queuedCount.map(_ == 1))
          _ <- time.advance(limit99ms)
          stillQueued <- desk.ref.queuedCount
          doneBefore <- a3.done
          _ <- time.advance(limit1ms)
          res3 <- a3.get
          _ <- release2.completeUnitDiscard
          _ <- a1.get
          _ <- a2.get
        yield
          assert(stillQueued == 1)
          assert(!doneBefore)
          assert(res3.failure.contains(ActorError.TimedOut(limit250ms)))
      }
    }
  }

  "R611 Actor fails before replying" in check {
    for
      started <- gate
      release <- gate
      ready <- Fiber.Promise.init[ActorRef[DeskMsg], Any]
      owner <- Fiber.init {
        Abort.run[StartError | Throwable] {
          runtime.scope { scope =>
            for
              desk <- scope.start(()) { (_, msg: DeskMsg) =>
                msg match
                  case DeskMsg.Fail(_) =>
                    started.completeUnitDiscard
                      .andThen(release.get)
                      .andThen(Abort.fail(Boom("jam")))
                  case _ => Next.Continue(())
              }
              _ <- ready.completeDiscard(Result.succeed(desk.ref))
              _ <- desk.join
            yield ()
          }
        }
      }
      ref <- ready.get
      f1 <- Fiber.init(Abort.run[ActorError](ref.ask(DeskMsg.Fail.apply)))
      _ <- started.get
      f2 <- Fiber.init(Abort.run[ActorError](ref.ask(DeskMsg.Count.apply)))
      _ <- awaitUntil(ref.queuedCount.map(_ == 1))
      _ <- release.completeUnitDiscard
      r1 <- f1.get
      r2 <- f2.get
      _ <- owner.get
    yield
      assert(r1.failure.contains(ActorError.Failed(Boom("jam"))))
      assert(r2.failure.contains(ActorError.Failed(Boom("jam"))))
  }

  "R611 Cancel a caller" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        lateOutcome <- AtomicRef.init(Option.empty[ReplyOutcome])
        desk <- scope.start(0) { (count, msg: DeskMsg) =>
          msg match
            case DeskMsg.Slow(reply) =>
              started.completeUnitDiscard
                .andThen(release.get)
                .andThen(reply.send(count + 1))
                .map(o => lateOutcome.set(Some(o)))
                .andThen(Next.Continue(count + 1))
            case DeskMsg.Count(reply) => reply.send(count).andThen(Next.Continue(count))
            case _ => Next.Continue(count)
        }
        caller <- Fiber.init(desk.ref.ask(DeskMsg.Slow.apply))
        _ <- started.get
        _ <- caller.interruptAwait
        _ <- release.completeUnitDiscard
        after <- desk.ref.ask(DeskMsg.Count.apply)
        st <- desk.status
        exp <- lateOutcome.get
      yield
        assert(after == 1)
        assert(st == ActorStatus.Running)
        assert(exp.contains(ReplyOutcome.Expired))
    }
  }

  "R611 Explicit indefinite wait" in check {
    runtime.scope { scope =>
      for
        desk <- scope.start(()) { (_, msg: DeskMsg) =>
          msg match
            case DeskMsg.Quit(_) => Next.Stop
            case _ => Next.Continue(())
        }
        outcome <- Abort.run[ActorError](
          desk.ref.ask(DeskMsg.Quit.apply, wait = WaitPolicy.UntilStopped)
        )
      yield assert(outcome.failure.contains(ActorError.Closed))
    }
  }

  // --- R612: Pinned shutdown, policy, and target matrix parity ---

  "R612 Close with work in flight" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        cleaned <- AtomicInt.init(0)
        desk <- scope.start(0, cleanup = onStop(cleaned.incrementAndGet.unit)) {
          (count, msg: DeskMsg) =>
            msg match
              case DeskMsg.Slow(reply) =>
                started.completeUnitDiscard
                  .andThen(release.get)
                  .andThen(reply.send(count + 1))
                  .andThen(Next.Continue(count + 1))
              case _ => Next.Continue(count)
        }
        inFlight <- Fiber.init(desk.ref.ask(DeskMsg.Slow.apply))
        _ <- started.get
        _ <- desk.ref.send(DeskMsg.Noted("B"))
        _ <- desk.ref.send(DeskMsg.Noted("C"))
        pending <- desk.close
        rejected <- desk.ref.trySend(DeskMsg.Noted("D"))
        _ <- release.completeUnitDiscard
        replyVal <- inFlight.get
        end <- desk.join
        c <- cleaned.get
      yield
        assert(pending == Present(Vector(DeskMsg.Noted("B"), DeskMsg.Noted("C"))))
        assert(rejected == Admission.Closed)
        assert(replyVal == 1)
        assert(end == ActorEnd.Completed)
        assert(c == 1)
    }
  }

  "R612 Repeated close" in check {
    runtime.scope { scope =>
      for
        cleaned <- AtomicInt.init(0)
        desk <- scope.start(0, cleanup = onStop(cleaned.incrementAndGet.unit))((s, _: Int) =>
          Next.Continue(s)
        )
        first <- desk.close
        second <- desk.close
        _ <- desk.join
        c <- cleaned.get
      yield
        assert(first.isDefined)
        assert(second == Absent)
        assert(c == 1)
    }
  }

  "R612 Drain processes admitted work" in check {
    runtime.scope { scope =>
      for
        started <- gate
        release <- gate
        cleaned <- AtomicInt.init(0)
        log <- AtomicRef.init(Vector.empty[Int])
        worker <- scope.start((), cleanup = onStop(cleaned.incrementAndGet.unit)) {
          (_, work: WorkMsg) =>
            work match
              case WorkMsg.Block =>
                started.completeUnitDiscard
                  .andThen(release.get)
                  .andThen(log.updateAndGet(_ :+ 1))
                  .andThen(Next.Continue(()))
              case WorkMsg.Item(v) => log.updateAndGet(_ :+ v).andThen(Next.Continue(()))
              case WorkMsg.End => Next.Stop
        }
        _ <- worker.ref.send(WorkMsg.Block)
        _ <- started.get
        _ <- worker.ref.send(WorkMsg.Item(2))
        draining <- Fiber.init(worker.drain)
        _ <- awaitUntil(worker.status.map(_ == ActorStatus.Closing))
        rejected <- worker.ref.trySend(WorkMsg.Item(3))
        _ <- release.completeUnitDiscard
        end <- draining.get
        entries <- log.get
        c <- cleaned.get
      yield
        assert(rejected == Admission.Closed)
        assert(end == ActorEnd.Completed)
        assert(entries == Vector(1, 2))
        assert(c == 1)
    }
  }

  "R612 Cancel during a wait" in check {
    runtime.scope { scope =>
      for
        started <- gate
        never <- gate
        ranQueued <- AtomicInt.init(0)
        desk <- scope.start(0) { (count, msg: DeskMsg) =>
          msg match
            case DeskMsg.Slow(_) =>
              started.completeUnitDiscard.andThen(never.get).andThen(Next.Continue(count))
            case DeskMsg.Count(reply) =>
              ranQueued.incrementAndGet.andThen(reply.send(count)).andThen(Next.Continue(count))
            case _ => Next.Continue(count)
        }
        _ <- Fiber.init(Abort.run[ActorError](desk.ref.ask(DeskMsg.Slow.apply)))
        _ <- started.get
        queued <- Fiber.init(Abort.run[ActorError](desk.ref.ask(DeskMsg.Count.apply)))
        _ <- awaitUntil(desk.ref.queuedCount.map(_ == 1))
        end <- desk.cancel
        queuedRes <- queued.get
        st <- desk.status
        ran <- ranQueued.get
      yield
        assert(end == ActorEnd.Cancelled)
        assert(queuedRes.failure.contains(ActorError.Closed), s"queuedRes=$queuedRes")
        assert(st == ActorStatus.Ended(ActorEnd.Cancelled))
        assert(ran == 0)
    }
  }

  "R612 Independent joiners" in check {
    runtime.scope { scope =>
      for
        actor <- scope.startReceive(Receive.next[String])
        cEntered <- gate
        kEntered <- gate
        cancelledJoiner <- Fiber.init(cEntered.completeUnitDiscard.andThen(actor.join))
        keptJoiner <- Fiber.init(kEntered.completeUnitDiscard.andThen(actor.join))
        _ <- cEntered.get
        _ <- kEntered.get
        cDoneBefore <- cancelledJoiner.done
        kDoneBefore <- keptJoiner.done
        _ <- cancelledJoiner.interruptAwait
        _ <- actor.ref.send("result")
        kept <- keptJoiner.get
        again <- actor.join
      yield
        assert(!cDoneBefore && !kDoneBefore)
        assert(kept == ReceiveEnd.Finished("result"))
        assert(again == ReceiveEnd.Finished("result"))
    }
  }

  "R612 Capacity and count boundaries" in check {
    assert(MailboxCapacity.of(0).isFailure)
    assert(MailboxCapacity.of(-1).isFailure)
    assert(MailboxCapacity.of(1).isSuccess)
    assert(MailboxCapacity.of(Int.MaxValue).isSuccess)
    assert(MessageCount.of(0).isFailure)
    assert(MessageCount.of(-1).isFailure)
    assert(MessageCount.of(1).isSuccess)
    assert(MessageCount.of(Int.MaxValue).isSuccess)
    assert(WaitPolicy.default == WaitPolicy.Within(must(TimeLimit.ofSeconds(30))))
    assert(ActorCleanup.defaultLimit == must(TimeLimit.ofSeconds(5)))
  }

  "R612 Runtime acceptance matrix executes published guide examples cleanly on every target" in check {
    for
      r1 <- ServiceAndTopicGuideExamples.runResponderAndService(runtime)
      r2 <- ServiceAndTopicGuideExamples.runDestinationsAndTopics(runtime)
      r3 <- ServiceAndTopicGuideExamples.runFailureBoundary(runtime)
    yield
      assert(
        r1 == ServiceAndTopicGuideExamples.ResponderServiceSummary(
          doubled = 42,
          rejected = Result.fail("negative"),
          balance = 15,
          summary = "balance=15"
        )
      )
      assert(
        r2.outerTotal == 15 && r2.innerTotal == 10 && r2.remainingSubscribers.value == 1
      )
      assert(
        r3 == ServiceAndTopicGuideExamples.BoundarySummary(innerFailed = true, outerAnswer = 42)
      )
  }
end ServiceAndTopicContract
