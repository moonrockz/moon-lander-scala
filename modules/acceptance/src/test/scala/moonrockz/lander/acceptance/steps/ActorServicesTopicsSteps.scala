package moonrockz.lander.acceptance.steps

import io.cucumber.scala.{EN, ScalaDsl}
import kyo.{Admission as _, *}
import moonrockz.lander.actors.*
import moonrockz.lander.testkit.must

class ActorServicesTopicsSteps extends ScalaDsl with EN:
  final private class Account(var balance: Int)
  final private case class Denied(reason: String) extends Exception(reason)
  final private case class Fault(label: String) extends Exception(label)

  private enum CounterMsg:
    case Block
    case Delta(n: Int)
    case Read(reply: Reply[Int])

  private enum ResponderResult derives CanEqual:
    case Unset
    case Observed(
        doubled: Int,
        rejected: Result[String, Int],
        accepted: Result[String, Int],
        status: ActorStatus
    )

  private enum ServiceResult derives CanEqual:
    case Unset
    case Observed(
        balance: Int,
        label: String,
        askError: Maybe[Throwable],
        afterErrorBalance: Int,
        queuedDoneBeforeClose: Boolean,
        queuedOutcome: Result[ActorError | Throwable, Int],
        runningResult: Int
    )

  private enum DestinationResult derives CanEqual:
    case Unset
    case Observed(
        firstAdmission: Admission,
        secondAdmission: Admission,
        customAnswer: Int,
        refusedError: Maybe[ActorError]
    )

  private enum TopicResult derives CanEqual:
    case Unset
    case Observed(
        outerTotal: Int,
        innerTotal: Int,
        countAfterInner: ActorCount,
        countAfterClose: ActorCount,
        publishAfterClose: Maybe[TopicError | Throwable]
    )

  private enum OwnershipResult derives CanEqual:
    case Unset
    case Observed(
        outerReply: Int,
        childCleanedBeforeJoin: Boolean,
        cleanupFailure: Maybe[StartError | ActorError | Throwable],
        boundedFull: Admission,
        closedPending: Maybe[Vector[CounterMsg]],
        drainOutcome: ActorEnd,
        cancelOutcome: ActorEnd,
        invalidZeroCapacity: Boolean,
        invalidZeroCount: Boolean,
        bareStatus: ActorStatus
    )

  private var responderResult: ResponderResult = ResponderResult.Unset
  private var serviceResult: ServiceResult = ServiceResult.Unset
  private var destinationResult: DestinationResult = DestinationResult.Unset
  private var topicResult: TopicResult = TopicResult.Unset
  private var ownershipResult: OwnershipResult = OwnershipResult.Unset

  private val cap1: MailboxPolicy = MailboxPolicy.Bounded(must(MailboxCapacity.of(1)))
  private val cap2: MailboxPolicy = MailboxPolicy.Bounded(must(MailboxCapacity.of(2)))

  private def onStop(cleanup: => Unit < (Async & Abort[Throwable])): ActorCleanup =
    ActorCleanup.Within(ActorCleanup.defaultLimit, () => cleanup)
  private def liftStart[A](effect: A < (Sync & Abort[StartError])): A < (Sync & Abort[Throwable]) =
    Abort
      .run[StartError](effect)
      .map(_.foldError(identity, err => Abort.fail(new IllegalStateException(err.toString))))

  private def runAsync[A](effect: A < (Async & Abort[Any])): A =
    import kyo.AllowUnsafe.embrace.danger
    KyoApp.Unsafe
      .runAndBlock(10.seconds) {
        Abort
          .run[Any](effect)
          .map(_.foldError(identity, e => throw new IllegalStateException(e.toString)))
      }
      .getOrThrow

  When("a doubling responder answers 21 and a validator responder handles -1 then 5") { () =>
    responderResult = runAsync {
      Actors.scope { scope =>
        for
          doubler <- scope.respond[Int, Int]()(n => n * 2)
          doubled <- doubler.ask(21)
          validator <- scope.respond[Int, Result[String, Int]]() { n =>
            if n < 0 then Result.fail("negative") else Result.succeed(n)
          }
          rejected <- validator.ask(-1)
          accepted <- validator.ask(5)
          status <- validator.status
        yield ResponderResult.Observed(doubled, rejected, accepted, status)
      }
    }
  }

  Then(
    "the doubling responder returns 42 and the validator returns a domain rejection then 5 while staying running"
  ) { () =>
    responderResult match
      case ResponderResult.Observed(doubled, rejected, accepted, status) =>
        assert(doubled == 42, s"Expected 42, got $doubled")
        assert(rejected == Result.fail("negative"), s"Expected negative rejection, got $rejected")
        assert(accepted == Result.succeed(5), s"Expected 5, got $accepted")
        assert(status == ActorStatus.Running, s"Expected Running, got $status")
      case ResponderResult.Unset =>
        throw new AssertionError("Responder scenario did not run")
  }

  When(
    "a serialized account service serves heterogeneous asks, an ask fails after mutating state, and close runs with one active and one queued call"
  ) { () =>
    serviceResult = runAsync {
      Actors.scope { scope =>
        for
          account <- scope.create(new Account(10))
          bal <- account.ask(_.balance)
          label <- account.ask(a => s"${a.balance} credits")
          askErr <- Abort.run[ActorError | Throwable](
            account.ask { a =>
              a.balance = 0
              Abort.fail(Denied("empty"))
            }
          )
          afterBal <- account.ask(_.balance)
          started <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          queuedEntered <- Fiber.Promise.init[Unit, Any]
          running <- Fiber.init(
            account.ask { a =>
              started.completeUnitDiscard.andThen(release.get).andThen {
                a.balance += 7
                a.balance
              }
            }
          )
          _ <- started.get
          queued <- Fiber.init(
            queuedEntered.completeUnitDiscard.andThen(
              Abort.run[ActorError | Throwable](account.ask(_.balance))
            )
          )
          _ <- queuedEntered.get
          doneBefore <- queued.done
          _ <- account.close
          queuedRes <- queued.get
          _ <- release.completeUnitDiscard
          runningRes <- running.get
        yield ServiceResult.Observed(
          balance = bal,
          label = label,
          askError = askErr.failure.collect { case t: Throwable => t },
          afterErrorBalance = afterBal,
          queuedDoneBeforeClose = doneBefore,
          queuedOutcome = queuedRes,
          runningResult = runningRes
        )
      }
    }
  }

  Then(
    "both heterogeneous results match, the mutated state remains after the ask error, and close wakes the queued call while finishing the running call"
  ) { () =>
    serviceResult match
      case ServiceResult.Observed(
            bal,
            label,
            askErr,
            afterBal,
            queuedDoneBefore,
            queuedOutcome,
            runningRes
          ) =>
        assert(bal == 10, s"Expected 10, got $bal")
        assert(label == "10 credits", s"Expected '10 credits', got $label")
        assert(askErr.contains(Denied("empty")), s"Expected Denied, got $askErr")
        assert(afterBal == 0, s"Expected 0 after error, got $afterBal")
        assert(!queuedDoneBefore, "Queued call completed before close")
        assert(
          queuedOutcome.failure.contains(ActorError.Closed),
          s"Expected queued Closed, got $queuedOutcome"
        )
        assert(runningRes == 7, s"Expected running call to return 7, got $runningRes")
      case ServiceResult.Unset =>
        throw new AssertionError("Service scenario did not run")
  }

  When(
    "an event destination adapts a bounded actor with contramap and a caller asks answering and refusing custom destinations"
  ) { () =>
    destinationResult = runAsync {
      Actors.scope { scope =>
        for
          started <- Fiber.Promise.init[Unit, Any]
          release <- Fiber.Promise.init[Unit, Any]
          actor <- scope.start(0, mailbox = cap1) { (count, msg: CounterMsg) =>
            msg match
              case CounterMsg.Block =>
                started.completeUnitDiscard.andThen(release.get).andThen(Next.Continue(count))
              case CounterMsg.Delta(n) => Next.Continue(count + n)
              case CounterMsg.Read(reply) => reply.send(count).andThen(Next.Continue(count))
          }
          mapped: Destination[Int] = actor.ref.toDestination.contramap(CounterMsg.Delta.apply)
          _ <- actor.ref.send(CounterMsg.Block)
          _ <- started.get
          adm1 <- mapped.trySend(1)
          adm2 <- mapped.trySend(2)
          _ <- release.completeUnitDiscard
          answering = Destination.from[Reply[Int]](
            send = r => r.send(99).andThen(SendOutcome.Admitted),
            trySend = _ => Admission.Accepted
          )
          refusing = Destination.from[Reply[Int]](
            send = _ => SendOutcome.Rejected,
            trySend = _ => Admission.Closed
          )
          ans <- answering.ask[Int](identity)
          ref <- Abort.run[ActorError](refusing.ask[Int](identity))
        yield DestinationResult.Observed(adm1, adm2, ans, ref.failure)
      }
    }
  }

  Then(
    "the mapped destination enforces the actor mailbox capacity directly, the answering destination replies, and the refusing destination fails with DestinationClosed"
  ) { () =>
    destinationResult match
      case DestinationResult.Observed(a1, a2, ans, refErr) =>
        assert(a1 == Admission.Accepted, s"Expected Accepted, got $a1")
        assert(a2 == Admission.Full, s"Expected Full, got $a2")
        assert(ans == 99, s"Expected 99, got $ans")
        assert(
          refErr.contains(ActorError.DestinationClosed),
          s"Expected DestinationClosed, got $refErr"
        )
      case DestinationResult.Unset =>
        throw new AssertionError("Destination scenario did not run")
  }

  When(
    "two actors subscribe in outer and inner scopes, a topic publishes before and after inner scope exit, and then the topic closes"
  ) { () =>
    topicResult = runAsync {
      Actors.scope { outer =>
        for
          topic <- Topic.create[Int]
          a1 <- outer.start(0) { (sum, msg: CounterMsg) =>
            msg match
              case CounterMsg.Block => Next.Continue(sum)
              case CounterMsg.Delta(n) => Next.Continue(sum + n)
              case CounterMsg.Read(reply) => reply.send(sum).andThen(Next.Continue(sum))
          }
          a2 <- outer.start(0) { (sum, msg: CounterMsg) =>
            msg match
              case CounterMsg.Block => Next.Continue(sum)
              case CounterMsg.Delta(n) => Next.Continue(sum + n)
              case CounterMsg.Read(reply) => reply.send(sum).andThen(Next.Continue(sum))
          }
          _ <- outer.subscribe(topic, a1.ref.toDestination.contramap(CounterMsg.Delta.apply))
          _ <- Actors.scope { inner =>
            for
              _ <- inner.subscribe(topic, a2.ref.toDestination.contramap(CounterMsg.Delta.apply))
              _ <- topic.publish(10)
            yield ()
          }
          countAfterInner <- topic.subscriberCount
          _ <- topic.publish(5)
          t1 <- a1.ref.ask(CounterMsg.Read.apply)
          t2 <- a2.ref.ask(CounterMsg.Read.apply)
          _ <- topic.close
          countAfterClose <- topic.subscriberCount
          pubClosed <- Abort.run[TopicError | Throwable](topic.publish(1))
        yield TopicResult.Observed(
          outerTotal = t1,
          innerTotal = t2,
          countAfterInner = countAfterInner,
          countAfterClose = countAfterClose,
          publishAfterClose = pubClosed.failure
        )
      }
    }
  }

  Then(
    "both actors receive the first event, only the outer actor receives the second event, and closing the topic drops subscribers and rejects later publishes"
  ) { () =>
    topicResult match
      case TopicResult.Observed(t1, t2, cInner, cClose, pubErr) =>
        assert(t1 == 15, s"Expected outer total 15, got $t1")
        assert(t2 == 10, s"Expected inner total 10, got $t2")
        assert(cInner.value == 1, s"Expected 1 subscriber after inner exit, got $cInner")
        assert(cClose == ActorCount.zero, s"Expected 0 subscribers after topic close, got $cClose")
        assert(pubErr.contains(TopicError.TopicClosed), s"Expected TopicClosed, got $pubErr")
      case TopicResult.Unset =>
        throw new AssertionError("Topic scenario did not run")
  }

  When(
    "an outer scope isolates a failing inner scope, a parent receive actor finishes with a child, a failing handler preserves cleanup failure, bounded admission and close-drain-cancel run, and a bare receive closes"
  ) { () =>
    ownershipResult = runAsync {
      Actors.scope { outer =>
        for
          survivor <- outer.respond[Int, Int]()(n => n + 1)
          _ <- Abort.run[StartError | ActorError | Throwable] {
            Actors.scope { inner =>
              for
                bad <- inner.start(0)((_, _: Int) => Abort.fail(Fault("inner")))
                _ <- bad.ref.send(1)
                _ <- Async.never
              yield ()
            }
          }
          outerReply <- survivor.ask(41)
          childLog <- AtomicRef.init(Vector.empty[String])
          parent <- outer.startReceiveWith[Int, Int]() { ctx =>
            Receive
              .eval {
                liftStart(
                  ctx.scope
                    .start((), cleanup = onStop(childLog.updateAndGet(_ :+ "child").unit))(
                      (_, _: Int) => Next.Continue(())
                    )
                ).unit
              }
              .andThen(Receive.done(7))
          }
          _ <- parent.join
          _ <- childLog.updateAndGet(_ :+ "joined")
          logSnap <- childLog.get
          cleanupRes <- Abort.run[StartError | ActorError | Throwable] {
            Actors.scope { inner =>
              for
                a <- inner.start((), cleanup = onStop(Abort.fail(Fault("cleanup"))))((_, _: Int) =>
                  Abort.fail(Fault("primary"))
                )
                _ <- a.ref.send(1)
                _ <- Async.never
              yield ()
            }
          }
          // R611 + R612: bounded admission, close snapshot, drain, cancel, and checked bounds
          bStarted <- Fiber.Promise.init[Unit, Any]
          bRelease <- Fiber.Promise.init[Unit, Any]
          bounded <- outer.start(0, mailbox = cap2) { (sum, msg: CounterMsg) =>
            msg match
              case CounterMsg.Block =>
                bStarted.completeUnitDiscard.andThen(bRelease.get).andThen(Next.Continue(sum))
              case CounterMsg.Delta(n) => Next.Continue(sum + n)
              case CounterMsg.Read(reply) => reply.send(sum).andThen(Next.Continue(sum))
          }
          _ <- bounded.ref.send(CounterMsg.Block)
          _ <- bStarted.get
          _ <- bounded.ref.send(CounterMsg.Delta(1))
          _ <- bounded.ref.send(CounterMsg.Delta(2))
          boundedFull <- bounded.ref.trySend(CounterMsg.Delta(3))
          closedPending <- bounded.close
          _ <- bRelease.completeUnitDiscard
          _ <- bounded.join
          drainer <- outer.start(0) { (sum, msg: CounterMsg) =>
            msg match
              case CounterMsg.Delta(n) => Next.Continue(sum + n)
              case _ => Next.Continue(sum)
          }
          _ <- drainer.ref.send(CounterMsg.Delta(4))
          drainOutcome <- drainer.drain
          canceller <- outer.start(0)((sum, _: CounterMsg) => Next.Continue(sum))
          cancelOutcome <- canceller.cancel
          bare <- outer.startReceive(Receive.next[Int])
          _ <- bare.close
          _ <- bare.join
          bareStatus <- bare.status
        yield OwnershipResult.Observed(
          outerReply = outerReply,
          childCleanedBeforeJoin = logSnap == Vector("child", "joined"),
          cleanupFailure = cleanupRes.failure,
          boundedFull = boundedFull,
          closedPending = closedPending,
          drainOutcome = drainOutcome,
          cancelOutcome = cancelOutcome,
          invalidZeroCapacity = MailboxCapacity.of(0).isFailure,
          invalidZeroCount = MessageCount.of(0).isFailure,
          bareStatus = bareStatus
        )
      }
    }
  }

  Then(
    "the outer sibling stays running, child cleanup completes before parent join, CleanupFailed retains the primary cause, admission and shutdown snapshots hold, and the bare receive ends with MailboxClosed"
  ) { () =>
    ownershipResult match
      case OwnershipResult.Observed(
            reply,
            cleanedBefore,
            cleanupErr,
            boundedFull,
            closedPending,
            drainOutcome,
            cancelOutcome,
            invalidCap,
            invalidCnt,
            bareSt
          ) =>
        assert(reply == 42, s"Expected 42, got $reply")
        assert(cleanedBefore, "Expected child cleanup to finish before parent.join returned")
        assert(
          cleanupErr.contains(CleanupFailed(Fault("cleanup"), Some(Fault("primary")))),
          s"Expected CleanupFailed(cleanup, Some(primary)), got $cleanupErr"
        )
        assert(boundedFull == Admission.Full, s"Expected Admission.Full, got $boundedFull")
        assert(
          closedPending == Present(Vector(CounterMsg.Delta(1), CounterMsg.Delta(2))),
          s"Expected pending snapshot [Delta(1), Delta(2)], got $closedPending"
        )
        assert(drainOutcome == ActorEnd.Completed, s"Expected Completed, got $drainOutcome")
        assert(cancelOutcome == ActorEnd.Cancelled, s"Expected Cancelled, got $cancelOutcome")
        assert(invalidCap && invalidCnt, "Expected zero capacity and count to be rejected")
        assert(
          bareSt == ActorStatus.Ended(ActorEnd.MailboxClosed),
          s"Expected MailboxClosed, got $bareSt"
        )
      case OwnershipResult.Unset =>
        throw new AssertionError("Ownership scenario did not run")
  }
end ActorServicesTopicsSteps
