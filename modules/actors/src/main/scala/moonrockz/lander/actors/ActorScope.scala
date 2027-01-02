package moonrockz.lander.actors

import java.util.concurrent.atomic.AtomicReference
import kyo.*
import moonrockz.lander.core.TimeLimit

/** Initialization hook passed to `ActorScope.beginWith` and `ActorScope.startWith`. Registered
  * cleanup steps run once in reverse registration order on normal exit, failure, or cancellation.
  */
trait ActorSetup:
  /** Acquire a resource and register its LIFO cleanup atomically under cancellation protection. If
    * setup has already closed/frozen, `release` runs immediately and acquisition fails.
    */
  def acquireRelease[A](acquire: => A < (Async & Abort[Throwable]))(
      release: A => Unit < (Async & Abort[Throwable])
  ): A < (Async & Abort[Throwable])

  /** Register an independent LIFO cleanup callback. Returns `RegistrationOutcome.AlreadyClosed`
    * once initialization finishes, fails, or is cancelled.
    */
  def onStop(cleanup: => Unit < (Async & Abort[Throwable])): RegistrationOutcome < Sync

/** In-flight asynchronous initialization owned by an `ActorScope`. */
trait PendingStart[M]:
  /** Wait for initialization and handoff, returning the ready actor handle. */
  def await: Actor[M] < (Async & Abort[StartError | Throwable])

  /** Cancel initialization, run registered LIFO cleanup, commit terminal state, release the name
    * reservation, and return only after cleanup and release have completed.
    */
  def cancel: Unit < Async

/** Explicit owner scope for named and anonymous actors, responders, services, and scoped topic
  * subscriptions. Exiting `ScopeRuntime.scope` cancels all live or initializing actors, detaches
  * subscriptions, and awaits cleanup and terminal completion before returning.
  */
trait ActorScope:
  /** Start a stateful actor owned by this scope, optionally bound to a unique `ActorName`. */
  def start[S, M](
      initial: S,
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Abort[StartError])

  /** Begin asynchronous initialization of a contextual actor with LIFO `ActorSetup` cleanup and
    * return a cancellable `PendingStart` handle before handoff.
    */
  def beginWith[S, M](
      init: ActorSetup => S < (Async & Abort[Throwable]),
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanupLimit: TimeLimit = ActorCleanup.defaultLimit,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): PendingStart[M] < (Sync & Abort[StartError])

  /** Start a contextual actor with asynchronous `ActorSetup` initialization and await its handoff,
    * cancelling initialization if the caller is interrupted while waiting.
    */
  final def startWith[S, M](
      init: ActorSetup => S < (Async & Abort[Throwable]),
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanupLimit: TimeLimit = ActorCleanup.defaultLimit,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Async & Abort[StartError | Throwable]) =
    // `ensureMap`, not `map`: `map` can drop the handle on an interrupt before the guard exists.
    beginWith(init, name, mailbox, cleanupLimit, payload)(handle).ensureMap { pending =>
      Sync.ensure[Actor[M], StartError | Throwable, Async] {
        case Maybe.Present(_) =>
          pending match
            case local: LocalActorScope.LocalPendingStart[M] =>
              local.triggerCancelSync
            case other =>
              Fiber.initUnscoped(other.cancel).unit
        case Maybe.Absent =>
          ()
      }(pending.await)
    }

  /** Start a composable typed `Receive[M, A]` program owned by this scope. */
  def startReceive[M, A](
      program: Receive[M, A],
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  ): ReceiveActor[M, A] < (Sync & Abort[StartError])

  /** Start a receive actor with access to its own child `ActorContext[M]` (`scope`, `self`,
    * `runtime`, `reenqueue`). Exiting or failing the parent cancels and joins all children before
    * `join` completes.
    */
  def startReceiveWith[M, A](
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      build: ActorContext[M] => Receive[M, A]
  ): ReceiveActor[M, A] < (Sync & Abort[StartError])

  /** Start a typed request/reply responder owned by this scope without exposing envelope or reply
    * plumbing.
    */
  final def respond[Req, Res](
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[Req] = PayloadPolicy.default
  )(
      handler: Req => Res < (Async & Abort[Throwable])
  ): RequestActor[Req, Res] < (Sync & Abort[StartError]) =
    start[Unit, RequestEnvelope[Req, Res]](
      (),
      name = name,
      mailbox = mailbox,
      cleanup = cleanup,
      payload = payload.contramap(_.request)
    ) { (_, envelope) =>
      handler(envelope.request).map(envelope.reply.send).andThen(Next.Continue(()))
    }.map(RequestActor.fromActor)

  /** Start a serialized service actor wrapping `service` for heterogeneous typed `ask` and `tell`
    * operations without exposing private state or queued closures.
    */
  final def create[S](
      service: S,
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None
  ): ServiceRef[S] < (Sync & Abort[StartError]) =
    start[Unit, ServiceCall[S]](
      (),
      name = name,
      mailbox = mailbox,
      cleanup = cleanup,
      payload = PayloadPolicy.omit
    ) { (_, call) =>
      call.run(service).andThen(Next.Continue(()))
    }.map(ServiceRef.fromActor)

  /** Subscribe `destination` to `topic` bound to this scope's lifetime so scope exit detaches the
    * subscription automatically.
    */
  def subscribe[M](
      topic: Topic[M],
      destination: Destination[M]
  ): TopicSubscription < (Sync & Abort[TopicError])
end ActorScope

/** Runtime capability for opening explicit owner scopes (`ActorScope`). */
trait ScopeRuntime:
  /** Open an actor scope bound to an enclosing Kyo `Scope`. On `Scope` exit, live actors are
    * cancelled/joined and topic subscriptions are detached; actor/cleanup failures remain
    * observable via `actor.join` and `actor.status`. Use `scope` for structured owner-scope failure
    * propagation.
    */
  def openScope: ActorScope < (Scope & Sync)

  /** Run `body` inside a structured `ActorScope`. Uncaught actor, responder, or service `tell`
    * failures and cleanup failures/timeouts cancel sibling actors, interrupt `body`, await all
    * cleanups, detach subscriptions, and fail `scope` via typed `Abort[E | Throwable]`.
    */
  def scope[E, A](
      body: ActorScope => A < (Async & Scope & Abort[E])
  ): A < (Async & Abort[E | Throwable])

  /** Variant of `scope` for bodies carrying isolatable extra effects `S` (such as `Env[R]`).
    * Non-isolatable stateful effects (`Var`, `Emit`) are excluded by `Isolate`.
    */
  def scopeWith[E, A, S](
      body: ActorScope => A < (Async & Scope & Abort[E] & S)
  )(using Frame, Isolate[S, Async, S]): A < (Async & Abort[E | Throwable] & S)
end ScopeRuntime

private[actors] object LocalActorScope:
  private type CleanupStep = () => Unit < (Async & Abort[Throwable])

  private case object SetupClosed extends Exception("ActorSetup is already closed")
  private case object InitCancelled extends Exception("Actor initialization was cancelled")

  /** Distinguishes `acquireRelease` releases (must still execute after cumulative timeout so
    * acquired resources are never leaked) from independent `onStop` hooks.
    */
  private enum StepKind derives CanEqual:
    case AcquiredRelease, StopHook

  final private case class SetupStep(kind: StepKind, run: CleanupStep)

  private enum BudgetState derives CanEqual:
    case WithinBudget(firstError: Option[Throwable])
    case Exhausted

  /** Checked positive cooperative batch budget for state actor loops (plain-type gate). */
  private[actors] opaque type BatchBudget = Int
  private[actors] object BatchBudget:
    val full: BatchBudget = 64
    def decrement(budget: BatchBudget): Option[BatchBudget] =
      if budget > 1 then Some(budget - 1) else None

  /** Tracks reservation and worker-launch progress inside one protected `Sync.ensure`. */
  private enum LaunchPhase derives CanEqual:
    case Unreserved, Reserved, Installed

  /** Tracks `beginAcquire` and acquisition-worker launch inside one protected `Sync.ensure`. */
  private enum AcquirePhase derives CanEqual:
    case Unregistered, Registered, Launched

  private enum RaceOutcome[+E, +A]:
    case BodyFinished(result: Result[E, A])
    case ScopeFailed(cause: Throwable)

  private[actors] trait LocalPendingStart[M] extends PendingStart[M]:
    def triggerCancelSync: Unit < Sync

  final private[actors] class Hooks(
      val onReserved: ActorAddress => Unit < Sync = _ => (),
      val beforeLaunch: () => Unit < Sync = () => (),
      val afterLaunch: () => Unit < Sync = () => (),
      val beforeAnnounce: () => Unit < Async = () => (),
      val beforeRelease: () => Unit < Sync = () => (),
      val afterRelease: () => Unit < Sync = () => (),
      val afterStopRequested: () => Unit < Sync = () => (),
      val beforeTopicAttach: () => Unit < Sync = () => (),
      val afterTopicAttach: () => Unit < Sync = () => (),
      val beforeStructuredClose: () => Unit < Async = () => (),
      val afterAcquireBegin: () => Unit < Sync = () => ()
  )

  private[actors] object Hooks:
    val none: Hooks = new Hooks()

  final private class ScopeEntry(
      val stop: AllowUnsafe ?=> Unit,
      val awaitSettled: Unit < Async
  )

  private def stopAll(entries: Vector[ScopeEntry])(using AllowUnsafe): Unit =
    entries.foreach(_.stop)

  final private case class FrozenCleanup(
      steps: Vector[SetupStep],
      inFlight: Set[SharedSignal[Unit]]
  )

  final private class LocalActorSetup(hooks: Hooks = Hooks.none) extends ActorSetup:
    private type InFlight = SharedSignal[Unit]
    private var state: SetupState[SetupStep, InFlight] = SetupState.empty[SetupStep, InFlight]

    private def registerStep(step: SetupStep): RegistrationOutcome = synchronized {
      val (next, outcome) = state.register(step)
      state = next
      outcome
    }

    def onStop(cleanup: => Unit < (Async & Abort[Throwable])): RegistrationOutcome < Sync =
      Sync.defer(registerStep(SetupStep(StepKind.StopHook, () => cleanup)))

    def acquireRelease[A](acquire: => A < (Async & Abort[Throwable]))(
        release: A => Unit < (Async & Abort[Throwable])
    ): A < (Async & Abort[Throwable]) =
      Sync.defer {
        val done = new SharedSignal[Unit]
        var phase = AcquirePhase.Unregistered
        def finishInFlight(): Unit =
          import kyo.AllowUnsafe.embrace.danger
          synchronized {
            state = state.endAcquire(done)
          }
          val _ = done.complete(())

        Sync.ensure[A, Throwable, Async](_ =>
          Sync.defer {
            if phase == AcquirePhase.Registered then finishInFlight()
          }
        ) {
          Sync
            .defer {
              synchronized {
                val (next, outcome) = state.beginAcquire(done)
                state = next
                if outcome == RegistrationOutcome.Registered then phase = AcquirePhase.Registered
                outcome
              }
            }
            .map {
              case RegistrationOutcome.AlreadyClosed => Abort.fail(SetupClosed)
              case RegistrationOutcome.Registered =>
                hooks.afterAcquireBegin().andThen {
                  Fiber
                    .initUnscoped {
                      Abort
                        .run[Throwable](Async.defer(acquire))
                        .map {
                          case Result.Success(value) =>
                            Sync
                              .defer(
                                registerStep(
                                  SetupStep(StepKind.AcquiredRelease, () => release(value))
                                )
                              )
                              .map {
                                case RegistrationOutcome.Registered =>
                                  Sync.defer(finishInFlight()).andThen(Result.succeed(value))
                                case RegistrationOutcome.AlreadyClosed =>
                                  Abort
                                    .run[Throwable](
                                      Async.uninterruptible(Async.defer(release(value)))
                                    )
                                    .andThen(Sync.defer(finishInFlight()))
                                    .andThen(Result.fail(SetupClosed))
                              }
                          case other => Sync.defer(finishInFlight()).andThen(other)
                        }
                    }
                    .ensureMap { worker =>
                      phase = AcquirePhase.Launched
                      worker
                    }
                    .map(_.uninterruptible.map(_.get).map(Abort.get))
                }
            }
        }
      }

    /** Freeze once (immediately when init ends) and capture all steps in LIFO order. */
    def freezeOnce(): FrozenCleanup = synchronized {
      val (next, snapshot) = state.freeze
      state = next
      snapshot match
        case Some((steps, inFlight)) => FrozenCleanup(steps, inFlight)
        case None => FrozenCleanup(Vector.empty, Set.empty)
    }
  end LocalActorSetup

  /** Execute registered cleanup steps in LIFO order against ONE exact cumulative `deadline` on
    * `clock` (matching upstream `lifetime.mbt`). `AcquiredRelease` steps always execute
    * uninterruptibly to completion so an acquired resource is never leaked or interrupted
    * (J214-C3); crossing the deadline still marks `BudgetState.Exhausted` so remaining `StopHook`s
    * are skipped and `CleanupResult.TimedOut(limit)` is reported (J214-C10).
    */
  private def runFrozenCleanup(
      snapshot: FrozenCleanup,
      clock: ActorClock,
      limit: TimeLimit
  ): CleanupResult < Async =
    if snapshot.inFlight.isEmpty && snapshot.steps.isEmpty then CleanupResult.Succeeded
    else
      Sync.Unsafe.defer(clock.readTime + limit.toKyoDuration).map { deadline =>
        def awaitInFlight: BudgetState < Async =
          if snapshot.inFlight.isEmpty then BudgetState.WithinBudget(None)
          else
            Abort
              .run[Throwable](
                clock.withinDeadline[Throwable, Unit](deadline, CleanupBudgetExpired)(
                  Kyo.foreachDiscard(snapshot.inFlight.toVector)(_.await)
                )
              )
              .map {
                case Result.Success(_) => BudgetState.WithinBudget(None)
                case Result.Failure(CleanupBudgetExpired) => BudgetState.Exhausted
                case Result.Failure(err) => BudgetState.WithinBudget(Some(err))
                case Result.Panic(err) => BudgetState.WithinBudget(Some(err))
              }

        def runSteps(
            remaining: List[SetupStep],
            budget: BudgetState
        ): BudgetState < Async =
          remaining match
            case Nil => budget
            case head :: tail =>
              head.kind match
                case StepKind.AcquiredRelease =>
                  Abort
                    .run[Throwable](Async.uninterruptible(Async.defer(head.run())))
                    .map { outcome =>
                      Sync.Unsafe.defer(clock.readTime >= deadline).map { expired =>
                        val nextBudget = budget match
                          case BudgetState.Exhausted => BudgetState.Exhausted
                          case BudgetState.WithinBudget(_) if expired => BudgetState.Exhausted
                          case BudgetState.WithinBudget(firstErr) =>
                            outcome match
                              case Result.Success(_) => BudgetState.WithinBudget(firstErr)
                              case Result.Failure(err) =>
                                BudgetState.WithinBudget(firstErr.orElse(Some(err)))
                              case Result.Panic(err) =>
                                BudgetState.WithinBudget(firstErr.orElse(Some(err)))
                        runSteps(tail, nextBudget)
                      }
                    }
                case StepKind.StopHook =>
                  budget match
                    case BudgetState.Exhausted =>
                      runSteps(tail, BudgetState.Exhausted)
                    case BudgetState.WithinBudget(firstErr) =>
                      Abort
                        .run[Throwable](
                          clock.withinDeadline[Throwable, Unit](deadline, CleanupBudgetExpired)(
                            Async.defer(head.run())
                          )
                        )
                        .map {
                          case Result.Success(_) =>
                            runSteps(tail, BudgetState.WithinBudget(firstErr))
                          case Result.Failure(CleanupBudgetExpired) =>
                            runSteps(tail, BudgetState.Exhausted)
                          case Result.Failure(err) =>
                            runSteps(tail, BudgetState.WithinBudget(firstErr.orElse(Some(err))))
                          case Result.Panic(err) =>
                            runSteps(tail, BudgetState.WithinBudget(firstErr.orElse(Some(err))))
                        }

        awaitInFlight.map { afterInFlight =>
          runSteps(snapshot.steps.toList, afterInFlight).map {
            case BudgetState.Exhausted => CleanupResult.TimedOut(limit)
            case BudgetState.WithinBudget(Some(err)) => CleanupResult.Failed(err)
            case BudgetState.WithinBudget(None) => CleanupResult.Succeeded
          }
        }
      }
  end runFrozenCleanup

  private def runStateLoop[S, M, E](
      inbox: Mailbox[M, Unit],
      initial: S,
      handle: (S, M) => Next[S] < (Async & Abort[Throwable] & E)
  ): ReceiveEnd[Unit] < (Async & Abort[Throwable] & E) =
    def loop(state: S, budget: BatchBudget): Unit < (Async & Abort[Throwable] & E) =
      inbox.take.map {
        case Absent => ()
        case Present(message) =>
          handle(state, message).map {
            case Next.Stop => ()
            case Next.Continue(next) =>
              BatchBudget.decrement(budget) match
                case Some(rem) => loop(next, rem)
                case None => Fiber.use(Async.defer(()))(_.get).andThen(loop(next, BatchBudget.full))
          }
      }
    loop(initial, BatchBudget.full).andThen(ReceiveEnd.Finished(()))
  end runStateLoop

  private[actors] def open(
      runtime: LocalRuntime,
      hooks: Hooks = Hooks.none
  ): ActorScope < (Scope & Sync) =
    Scope.acquireRelease(
      Sync.defer(new Impl(runtime, hooks, new SharedSignal[Throwable]))
    )(_.close)

  private[actors] def runStructured[E, A](
      runtime: LocalRuntime
  )(body: ActorScope => A < (Async & Scope & Abort[E])): A < (Async & Abort[E | Throwable]) =
    runStructuredWithHooks[E, A](runtime, Hooks.none)(body)

  private[actors] def runStructuredWithHooks[E, A](
      runtime: LocalRuntime,
      hooks: Hooks
  )(body: ActorScope => A < (Async & Scope & Abort[E])): A < (Async & Abort[E | Throwable]) =
    Scope.run {
      // Idempotent Scope.acquireRelease backstop ensures interruption even between `raceFirst`
      // completion and `closeAndGetFailure` always settles all owned actors and hooks (J214-C2).
      Scope
        .acquireRelease(Sync.defer(new Impl(runtime, hooks, new SharedSignal[Throwable])))(_.close)
        .map { impl =>
          Async
            .raceFirst(
              // Safe by parametricity: `body(impl)` carries only `Async & Scope & Abort[E]`, so
              // any `Result.Failure` caught by `Abort.run[Any]` is statically guaranteed to be `E`.
              Abort
                .run[Any](body(impl))
                .map(r => RaceOutcome.BodyFinished(r.asInstanceOf[Result[E, A]])),
              impl.awaitFailure.map(RaceOutcome.ScopeFailed(_))
            )
            .map { raceOutcome =>
              hooks
                .beforeStructuredClose()
                .andThen(Async.uninterruptible(impl.closeAndGetFailure))
                .map(scopeFailure => reconcileScopeOutcome(raceOutcome, scopeFailure))
            }
        }
    }

  private[actors] def runStructuredWith[E, A, S](
      runtime: LocalRuntime
  )(body: ActorScope => A < (Async & Scope & Abort[E] & S))(using
      Frame,
      Isolate[S, Async, S]
  ): A < (Async & Abort[E | Throwable] & S) =
    Scope.run {
      Scope
        .acquireRelease(
          Sync.defer(new Impl(runtime, Hooks.none, new SharedSignal[Throwable]))
        )(_.close)
        .map { impl =>
          Async
            .raceFirst[Nothing, RaceOutcome[E, A], Scope & S](
              Abort
                .run[Any](body(impl))
                .map(r => RaceOutcome.BodyFinished(r.asInstanceOf[Result[E, A]])),
              impl.awaitFailure.map(RaceOutcome.ScopeFailed(_))
            )
            .map { raceOutcome =>
              Async.uninterruptible(impl.closeAndGetFailure).map { scopeFailure =>
                reconcileScopeOutcome(raceOutcome, scopeFailure)
              }
            }
        }
    }

  private def reconcileScopeOutcome[E, A](
      raceOutcome: RaceOutcome[E, A],
      scopeFailure: ScopeFailure
  ): A < Abort[E | Throwable] =
    raceOutcome match
      case RaceOutcome.ScopeFailed(cause) =>
        scopeFailure match
          case ScopeFailure.Failed(finalCause) => Abort.fail(finalCause)
          case ScopeFailure.None => Abort.fail(cause)
      case RaceOutcome.BodyFinished(result) =>
        result.fold(
          value =>
            scopeFailure match
              case ScopeFailure.Failed(cause) => Abort.fail(cause)
              case ScopeFailure.None => value
          ,
          err => Abort.fail(err),
          panic =>
            scopeFailure match
              case ScopeFailure.Failed(cause) => Abort.fail(cause)
              case ScopeFailure.None => throw panic
        )

  final private[actors] class Impl(
      runtime: LocalRuntime,
      hooks: Hooks,
      scopeFailed: SharedSignal[Throwable]
  ) extends ActorScope:
    def this(runtime: LocalRuntime, hooks: Hooks) =
      this(runtime, hooks, new SharedSignal[Throwable])

    private var state: ScopeState[ScopeEntry, () => Unit < Sync, SharedSignal[ScopeFailure]] =
      ScopeState.open

    private[actors] def exitHookCount: ActorCount = synchronized(state.exitCount)

    private def reserveEntry(address: ActorAddress, entry: ScopeEntry): Either[StartError, Unit] =
      synchronized {
        state.reserve(address, entry).map { next =>
          state = next
          ()
        }
      }

    private def releaseMember(address: ActorAddress): Unit = synchronized {
      state = state.release(address)
    }

    /** Record an uncaught actor or cleanup failure, immediately stopping siblings, detaching
      * subscriptions, and waking `awaitFailure` on the first failure.
      */
    private def recordActorFailure(cause: Throwable): Unit < Sync =
      Sync.Unsafe
        .defer {
          val (toStop, toDetach, transition) = synchronized {
            val (next, entries, exits, trans) = state.fail(cause)
            state = next
            (entries, exits, trans)
          }
          stopAll(toStop)
          if transition == FailureTransition.FirstFailure then
            val _ = scopeFailed.complete(cause)
          toDetach
        }
        .map(exits => Kyo.foreachDiscard(exits)(hook => hook()))

    private def upgradeCleanupFailure(cause: Throwable): Unit < Sync =
      Sync.defer(synchronized {
        state = state.upgradeCleanupFailure(cause)
      })

    /** Interruption-safe wait on the first uncaught scope failure (never poisons `scopeFailed`). */
    private[actors] def awaitFailure: Throwable < Async =
      scopeFailed.await

    private def startSettlement(
        entries: Vector[ScopeEntry],
        exits: Vector[() => Unit < Sync],
        settlement: SharedSignal[ScopeFailure]
    ): Unit < Sync =
      Fiber.initUnscoped {
        hooks
          .afterStopRequested()
          .andThen(Kyo.foreachDiscard(exits)(hook => hook()))
          .andThen(Kyo.foreachDiscard(entries)(_.awaitSettled))
          .andThen(Sync.Unsafe.defer {
            val failure = synchronized {
              state.finishClose match
                case Some((next, recorded)) =>
                  state = next
                  recorded
                case None =>
                  state.recordedFailure
            }
            val _ = settlement.complete(failure)
          })
      }.unit

    def close: Unit < Async = closeAndGetFailure.unit

    private[actors] def closeAndGetFailure: ScopeFailure < Async =
      // Transition to `Closing` and launch the protected settlement owner fiber uninterruptibly so
      // interrupting the first closer can never strand later closers (J214-C9).
      Async
        .uninterruptible {
          Sync.Unsafe
            .defer {
              val action = synchronized {
                val (next, act) = state.beginClose(new SharedSignal[ScopeFailure])
                state = next
                act
              }
              action match
                case ScopeCloseAction.StartClosing(entries, _, _) =>
                  stopAll(entries)
                case _ => ()
              action
            }
            .map {
              case ScopeCloseAction.StartClosing(entries, exits, settlement) =>
                startSettlement(entries, exits, settlement).andThen(Left(settlement))
              case ScopeCloseAction.JoinClosing(settlement) =>
                Left(settlement)
              case ScopeCloseAction.AlreadyClosed(failure) =>
                Right(failure)
            }
        }
        .map {
          case Left(settlement) => settlement.await
          case Right(failure) => failure
        }

    def subscribe[M](
        topic: Topic[M],
        destination: Destination[M]
    ): TopicSubscription < (Sync & Abort[TopicError]) =
      Sync.defer {
        val id = SubscriptionId.next()
        val link = new AtomicReference[SubLink](SubLink.Pending)
        val detachScopeHook: () => Unit = () =>
          synchronized {
            state = state.removeExit(id)
          }
        val onScopeExit: () => Unit < Sync = () =>
          Sync.defer(link.getAndSet(SubLink.Cancelled)).map {
            case SubLink.Attached => topic.removeDetached(id)
            case _ => ()
          }
        def rollback: Unit < Sync =
          Sync
            .defer {
              detachScopeHook()
              link.getAndSet(SubLink.Cancelled)
            }
            .map {
              case SubLink.Attached => topic.removeDetached(id)
              case _ => ()
            }

        Sync.ensure[TopicSubscription, TopicError, Sync] {
          case Maybe.Present(_) => rollback
          case Maybe.Absent => ()
        } {
          Sync
            .defer {
              synchronized {
                state.addExit(id, onScopeExit).map { next =>
                  state = next
                  ()
                }
              }
            }
            .map {
              case Left(err) => Abort.fail(err)
              case Right(()) =>
                hooks.beforeTopicAttach().andThen {
                  topic.attach(id, link, destination, detachScopeHook).map {
                    case Right(sub) => hooks.afterTopicAttach().andThen(sub)
                    case Left(err) => Abort.fail(err)
                  }
                }
            }
        }
      }

    private def spawnImmediate[M, A](
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanup: ActorCleanup,
        payload: PayloadPolicy[M],
        childScopeOpt: Option[Impl] = None
    )(
        program: Mailbox[M, A] => ActorTask.Loop[Scope, A]
    ): ReceiveActor[M, A] < (Sync & Abort[StartError]) =
      ActorClock.current.map { clock =>
        Sync.defer {
          val ended = new SharedSignal[ReceiveEnd[A]]
          val settled = new SharedSignal[ReceiveEnd[A]]
          val cancelSignal = new SharedSignal[Unit]
          val announced = new SharedSignal[Unit]
          val address = ActorAddress.next(name)
          val inbox = new Mailbox[M, A](
            mailbox,
            ended,
            runtime.observation,
            payload,
            clock,
            address,
            onFailure = outcome =>
              outcome match
                case ReceiveEnd.Failed(cause) =>
                  upgradeCleanupFailure(cause).andThen(recordActorFailure(cause))
                case _ => (),
            onRelease = () =>
              hooks
                .beforeRelease()
                .andThen(Sync.defer(releaseMember(address)))
                .andThen(hooks.afterRelease()),
            onSettled = outcome => Sync.Unsafe.defer { val _ = settled.complete(outcome) },
            initialAnnouncement = Announcement.Starting
          )

          def finish(result: Result[Throwable, ReceiveEnd[A] < Any]): Unit < Sync =
            val outcome: ReceiveEnd[A] < Any = result.foldError(
              identity,
              error =>
                error.failureOrPanic match
                  case _: Interrupted => ReceiveEnd.Cancelled
                  case cause => ReceiveEnd.Failed(cause)
            )
            outcome.map(inbox.finish(_, () => ()))

          val entry = new ScopeEntry(
            stop =
              val res = inbox.abortStartup(AbortOrigin.ScopeClosed, CancelPolicy.Always)
              if res == AbortResult.AbortedBeforeStart || res == AbortResult.AlreadyAnnounced then
                val _ = cancelSignal.complete(())
            ,
            awaitSettled = settled.await.unit
          )

          val beforeCleanup: ReceiveEnd[A] => ReceiveEnd[A] < Async = childScopeOpt match
            case None => processing => processing
            case Some(childScope) =>
              processing =>
                childScope.closeAndGetFailure.map {
                  case ScopeFailure.Failed(cause) =>
                    processing match
                      case ReceiveEnd.Failed(_) => processing
                      case _ => ReceiveEnd.Failed(cause)
                  case ScopeFailure.None => processing
                }

          def guardedProgram: ActorTask.Loop[Scope, A] =
            val base = Sync.ensure[ReceiveEnd[A], Throwable, Async & Scope] {
              case Maybe.Present(Result.Failure(cause: Throwable)) =>
                inbox.stopProcessing(ReceiveEnd.Failed(cause)).unit
              case Maybe.Present(Result.Panic(_: Interrupted)) =>
                inbox.stopProcessing(ReceiveEnd.Cancelled).unit
              case Maybe.Present(Result.Panic(cause)) =>
                inbox.stopProcessing(ReceiveEnd.Failed(cause)).unit
              case Maybe.Present(_) =>
                inbox.finishReading
              case Maybe.Absent =>
                inbox.finishReading
            }(announced.await.andThen(Async.defer(program(inbox))))
            childScopeOpt match
              case None => base
              case Some(childScope) =>
                Fiber.init(base).map { handler =>
                  Async
                    .raceFirst(
                      handler.get,
                      childScope.awaitFailure.map { cause =>
                        // Commit descendant failure before interrupting handler so handler finalizer
                        // cannot downgrade the failure to Cancelled (J214-C5).
                        inbox
                          .stopProcessing(ReceiveEnd.Failed(cause))
                          .andThen(ReceiveEnd.Failed(cause))
                      }
                    )
                    .map(end => handler.interrupt.andThen(end))
                }
            end match
          end guardedProgram

          var launchPhase = LaunchPhase.Unreserved
          Sync.ensure[ReceiveActor[M, A], StartError, Sync](_ =>
            Sync.Unsafe.defer {
              if launchPhase == LaunchPhase.Reserved then
                inbox.abortUnlaunched(ReceiveEnd.Cancelled)
              else ()
            }
          ) {
            Sync
              .defer {
                reserveEntry(address, entry).map { _ =>
                  launchPhase = LaunchPhase.Reserved
                }
              }
              .map {
                case Left(error) => Abort.fail(error)
                case Right(_) =>
                  hooks
                    .onReserved(address)
                    .andThen(hooks.beforeLaunch())
                    .andThen(
                      ActorTask
                        .supervisedWithCancel(
                          cancelSignal,
                          guardedProgram,
                          cleanup,
                          onProcessingEnd = processing =>
                            inbox.stopProcessing(processing).map { committed =>
                              committed match
                                case ReceiveEnd.Failed(cause) =>
                                  recordActorFailure(cause).andThen(committed)
                                case _ => committed
                            },
                          cleanupMode = CleanupMode.Structured,
                          beforeCleanup = beforeCleanup
                        )
                        .ensureMap { task =>
                          import kyo.AllowUnsafe.embrace.danger
                          launchPhase = LaunchPhase.Installed
                          inbox.started()
                          val _ = announced.complete(())
                          task.worker.unsafe
                            .onComplete(result => Sync.Unsafe.evalOrThrow(finish(result)))
                          new ReceiveActor[M, A] with HasJoinWaiters:
                            def ref: ActorRef[M] = inbox
                            def status = inbox.status
                            def join = settled.await
                            def close = inbox.close
                            def drain = inbox.seal.andThen(join)
                            def cancel = inbox.cancel(task).andThen(join)
                            def joinWaiterCount: ActorCount = settled.waiterCount
                        }
                    )
              }
          }
        }
      }

    def start[S, M](
        initial: S,
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanup: ActorCleanup,
        payload: PayloadPolicy[M]
    )(
        handle: (S, M) => Next[S] < (Async & Abort[Throwable])
    ): Actor[M] < (Sync & Abort[StartError]) =
      spawnImmediate[M, Unit](name, mailbox, cleanup, payload)(inbox =>
        runStateLoop[S, M, Scope](inbox, initial, handle)
      ).map { actor =>
        new Actor[M] with HasJoinWaiters:
          def ref = actor.ref
          def status = actor.status
          def join = actor.join.map(_.lifecycle)
          def close = actor.close
          def drain = actor.drain.map(_.lifecycle)
          def cancel = actor.cancel.map(_.lifecycle)
          def joinWaiterCount: ActorCount = actor match
            case hw: HasJoinWaiters => hw.joinWaiterCount
            case _ => ActorCount.zero
      }

    def startReceive[M, A](
        program: Receive[M, A],
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanup: ActorCleanup,
        payload: PayloadPolicy[M]
    ): ReceiveActor[M, A] < (Sync & Abort[StartError]) =
      spawnImmediate[M, A](name, mailbox, cleanup, payload)(inbox => Receive.live(program, inbox))

    def startReceiveWith[M, A](
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanup: ActorCleanup,
        payload: PayloadPolicy[M]
    )(
        build: ActorContext[M] => Receive[M, A]
    ): ReceiveActor[M, A] < (Sync & Abort[StartError]) =
      Sync.defer(new Impl(runtime, Hooks.none, new SharedSignal[Throwable])).map { childScope =>
        spawnImmediate[M, A](name, mailbox, cleanup, payload, Some(childScope)) { inbox =>
          val context = new ActorContext[M]:
            def runtime: ActorRuntime = Impl.this.runtime
            def scope: ActorScope = childScope
            def self: ActorRef[M] = inbox
            def reenqueue(message: M) = inbox.trySend(message)
          Receive.live(build(context), inbox)
        }
      }

    def beginWith[S, M](
        init: ActorSetup => S < (Async & Abort[Throwable]),
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanupLimit: TimeLimit,
        payload: PayloadPolicy[M]
    )(
        handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
    ): PendingStart[M] < (Sync & Abort[StartError]) =
      ActorClock.current.map { clock =>
        Sync.defer {
          val ended = new SharedSignal[ReceiveEnd[Unit]]
          val settled = new SharedSignal[ReceiveEnd[Unit]]
          val cancelSignal = new SharedSignal[Unit]
          val ready = new SharedSignal[Result[StartError | Throwable, Unit]]
          val address = ActorAddress.next(name)
          val setup = new LocalActorSetup(hooks)
          val childScope = new Impl(runtime, Hooks.none, new SharedSignal[Throwable])
          lazy val inbox: Mailbox[M, Unit] = new Mailbox[M, Unit](
            mailbox,
            ended,
            runtime.observation,
            payload,
            clock,
            address,
            onFailure = outcome =>
              Sync.Unsafe
                .defer(inbox.currentAnnouncement == Announcement.Announced)
                .map { announced =>
                  // Initializer failures go to the creator only; only announced actors fail the
                  // structured owner scope (R609).
                  if announced then
                    outcome match
                      case ReceiveEnd.Failed(cause) =>
                        upgradeCleanupFailure(cause).andThen(recordActorFailure(cause))
                      case _ => ()
                  else ()
                },
            onRelease = () =>
              hooks
                .beforeRelease()
                .andThen(Sync.defer(releaseMember(address)))
                .andThen(hooks.afterRelease()),
            onSettled = outcome =>
              Sync.Unsafe.defer {
                val _ = settled.complete(outcome)
                val startFailure: StartError | Throwable = outcome match
                  case ReceiveEnd.Failed(cause) => cause
                  case ReceiveEnd.Cancelled
                      if inbox.currentAnnouncement == Announcement.Aborted(
                        AbortOrigin.ScopeClosed
                      ) =>
                    StartError.ScopeClosed
                  case _ => InitCancelled
                val _ = ready.complete(Result.fail(startFailure))
              },
            initialAnnouncement = Announcement.Starting
          )

          def abortFrom(origin: AbortOrigin, policy: CancelPolicy)(using AllowUnsafe): Unit =
            val res = inbox.abortStartup(origin, policy)
            if res == AbortResult.AbortedBeforeStart ||
              (res == AbortResult.AlreadyAnnounced && policy == CancelPolicy.Always)
            then
              val _ = cancelSignal.complete(())

          val entry = new ScopeEntry(
            stop = abortFrom(AbortOrigin.ScopeClosed, CancelPolicy.Always),
            awaitSettled = settled.await.unit
          )

          val context = new ActorContext[M]:
            def runtime: ActorRuntime = Impl.this.runtime
            def scope: ActorScope = childScope
            def self: ActorRef[M] = inbox
            def reenqueue(message: M) = inbox.trySend(message)

          val supervisorLoop: ActorTask.Loop[Any, Unit] =
            for
              initResult <- Scope.run {
                Abort.run[Throwable] {
                  Fiber
                    .init(Async.defer(init(setup)))
                    .map { initFiber =>
                      Async
                        .raceFirst(
                          initFiber.get.map(Some(_)),
                          cancelSignal.await.andThen(None)
                        )
                        .map {
                          case Some(state) => state
                          case None =>
                            initFiber.interrupt.andThen(Abort.fail(InitCancelled))
                        }
                    }
                }
              }
              // Freeze ActorSetup immediately when init exits so late registrations fail
              // while the actor is live (J213-6 / C5).
              capturedCleanup <- Sync.defer(setup.freezeOnce())
              finalOutcome <- (initResult match
                case Result.Success(initialState) =>
                  hooks
                    .beforeAnnounce()
                    .andThen(Sync.Unsafe.defer(inbox.commitHandoff(ready)))
                    .map {
                      case false =>
                        runFrozenCleanup(capturedCleanup, clock, cleanupLimit).map { res =>
                          CleanupOutcome.resolve(ReceiveEnd.Cancelled, res)
                        }: ReceiveEnd[Unit] < (Async & Abort[Throwable])
                      case true =>
                        // Handler + childScope teardown run inside Scope.run so ambient
                        // `context.runtime` children also stop BEFORE `runFrozenCleanup` (J214-C4).
                        Scope
                          .run {
                            Abort
                              .run[Throwable] {
                                val runLoop =
                                  Sync.ensure[ReceiveEnd[Unit], Throwable, Async & Scope] {
                                    case Maybe.Present(Result.Failure(cause: Throwable)) =>
                                      inbox.stopProcessing(ReceiveEnd.Failed(cause)).unit
                                    case Maybe.Present(Result.Panic(_: Interrupted)) =>
                                      inbox.stopProcessing(ReceiveEnd.Cancelled).unit
                                    case Maybe.Present(Result.Panic(cause)) =>
                                      inbox.stopProcessing(ReceiveEnd.Failed(cause)).unit
                                    case Maybe.Present(_) =>
                                      inbox.finishReading
                                    case Maybe.Absent =>
                                      inbox.finishReading
                                  }(
                                    runStateLoop[S, M, Scope](
                                      inbox,
                                      initialState,
                                      (s, m) => handle(context, s, m)
                                    )
                                  )
                                Fiber.init(runLoop).map { handler =>
                                  Async
                                    .raceFirst(
                                      handler.get,
                                      cancelSignal.await.andThen(ReceiveEnd.Cancelled),
                                      childScope.awaitFailure.map { cause =>
                                        inbox
                                          .stopProcessing(ReceiveEnd.Failed(cause))
                                          .andThen(ReceiveEnd.Failed(cause))
                                      }
                                    )
                                    .map(end => handler.interrupt.andThen(end))
                                }
                              }
                              .map { bodyRes =>
                                val processingEnd: ReceiveEnd[Unit] = bodyRes match
                                  case Result.Success(end) => end
                                  case Result.Failure(err) => ReceiveEnd.Failed(err)
                                  case Result.Panic(_: Interrupted) => ReceiveEnd.Cancelled
                                  case Result.Panic(err) => ReceiveEnd.Failed(err)
                                inbox
                                  .stopProcessing(processingEnd)
                                  .map { committed =>
                                    val notify: Unit < Sync = committed match
                                      case ReceiveEnd.Failed(cause) => recordActorFailure(cause)
                                      case _ => ()
                                    notify.andThen {
                                      childScope.closeAndGetFailure.map { childFail =>
                                        childFail match
                                          case ScopeFailure.Failed(cause) =>
                                            committed match
                                              case ReceiveEnd.Failed(_) => committed
                                              case _ => ReceiveEnd.Failed(cause)
                                          case ScopeFailure.None => committed
                                      }
                                    }
                                  }
                              }
                          }
                          .map { afterChildren =>
                            runFrozenCleanup(capturedCleanup, clock, cleanupLimit).map { cleaned =>
                              CleanupOutcome.resolve(afterChildren, cleaned)
                            }
                          }
                    }
                case Result.Failure(InitCancelled) =>
                  runFrozenCleanup(capturedCleanup, clock, cleanupLimit).map { cleaned =>
                    CleanupOutcome.resolve(ReceiveEnd.Cancelled, cleaned)
                  }
                case Result.Failure(err) =>
                  runFrozenCleanup(capturedCleanup, clock, cleanupLimit).map { cleaned =>
                    ReceiveEnd.Failed(CleanupOutcome.resolveInit(err, cleaned))
                  }
                case Result.Panic(err) =>
                  runFrozenCleanup(capturedCleanup, clock, cleanupLimit).map { cleaned =>
                    ReceiveEnd.Failed(CleanupOutcome.resolveInit(err, cleaned))
                  }
              ): ReceiveEnd[Unit] < (Async & Abort[Throwable])
            yield finalOutcome

          def finish(result: Result[Throwable, ReceiveEnd[Unit] < Any]): Unit < Sync =
            val outcome: ReceiveEnd[Unit] < Any = result.foldError(
              identity,
              error =>
                error.failureOrPanic match
                  case _: Interrupted => ReceiveEnd.Cancelled
                  case cause => ReceiveEnd.Failed(cause)
            )
            outcome.map(inbox.finish(_, () => ()))

          var launchPhase = LaunchPhase.Unreserved
          // An interrupt can arrive after the worker launches and before the caller owns the handle.
          // Nobody else can cancel that startup, so this finalizer does.
          Sync.ensure[PendingStart[M], StartError, Sync](failure =>
            Sync.Unsafe.defer {
              launchPhase match
                case LaunchPhase.Reserved => inbox.abortUnlaunched(ReceiveEnd.Cancelled)
                case LaunchPhase.Installed if failure.isDefined =>
                  abortFrom(AbortOrigin.CallerCancelled, CancelPolicy.Always)
                case _ => ()
            }
          ) {
            Sync
              .defer {
                reserveEntry(address, entry).map { _ =>
                  launchPhase = LaunchPhase.Reserved
                }
              }
              .map {
                case Left(error) => Abort.fail(error)
                case Right(_) =>
                  hooks
                    .onReserved(address)
                    .andThen(hooks.beforeLaunch())
                    .andThen(
                      Fiber.initUnscoped(supervisorLoop).ensureMap { worker =>
                        import kyo.AllowUnsafe.embrace.danger
                        launchPhase = LaunchPhase.Installed
                        val task =
                          ActorTask.fromWorker[Unit](worker, cancelSignal.completeDiscard(()))
                        worker.unsafe.onComplete(result => Sync.Unsafe.evalOrThrow(finish(result)))
                        val plainActor: Actor[M] = new Actor[M] with HasJoinWaiters:
                          def ref: ActorRef[M] = inbox
                          def status = inbox.status
                          def join = settled.await.map(_.lifecycle)
                          def close = inbox.close
                          def drain = inbox.seal.andThen(join)
                          def cancel = inbox.cancel(task).andThen(join)
                          def joinWaiterCount: ActorCount = settled.waiterCount

                        Sync.Unsafe.evalOrThrow(hooks.afterLaunch())
                        new LocalPendingStart[M]:
                          def await: Actor[M] < (Async & Abort[StartError | Throwable]) =
                            ready.await.map {
                              case Result.Success(_) => plainActor
                              case Result.Failure(err) => Abort.fail(err)
                              case Result.Panic(err) => throw err
                            }

                          def triggerCancelSync: Unit < Sync =
                            Sync.Unsafe
                              .defer(abortFrom(AbortOrigin.CallerCancelled, CancelPolicy.Always))
                              .andThen(hooks.afterStopRequested())

                          def cancel: Unit < Async =
                            triggerCancelSync.andThen(settled.await.unit)
                        end new
                      }
                    )
              }
          }
        }
      }
  end Impl
end LocalActorScope
