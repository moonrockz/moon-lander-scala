package moonrockz.lander.actors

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

  /** Register an independent LIFO cleanup callback. Returns `AlreadyClosed` after init ends. */
  def onStop(
      cleanup: => Unit < (Async & Abort[Throwable])
  ): RegistrationOutcome < Sync

/** In-flight asynchronous initialization owned by an `ActorScope`. */
trait PendingStart[M]:
  /** Wait for initialization and handoff, returning the ready actor handle. Interrupting one waiter
    * does not poison subsequent waiters.
    */
  def await: Actor[M] < (Async & Abort[StartError | Throwable])

  /** Cancel initialization, run registered cleanup, commit terminal state, release the name
    * reservation, and return only after cleanup and release have completed.
    */
  def cancel: Unit < Async

/** Explicit owner scope for named and anonymous actors. Exiting the enclosing Kyo `Scope` closes
  * this scope, cancels all live or initializing actors, and awaits their cleanup and terminal
  * completion before returning.
  */
trait ActorScope:
  def start[S, M](
      initial: S,
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Abort[StartError])

  def beginWith[S, M](
      init: ActorSetup => S < (Async & Abort[Throwable]),
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanupLimit: TimeLimit = ActorCleanup.defaultLimit,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): PendingStart[M] < (Sync & Abort[StartError])

  final def startWith[S, M](
      init: ActorSetup => S < (Async & Abort[Throwable]),
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanupLimit: TimeLimit = ActorCleanup.defaultLimit,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Async & Abort[StartError | Throwable]) =
    beginWith(init, name, mailbox, cleanupLimit, payload)(handle).map { pending =>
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

  def startReceive[M, A](
      program: Receive[M, A],
      name: Option[ActorName] = None,
      mailbox: MailboxPolicy = MailboxPolicy.default,
      cleanup: ActorCleanup = ActorCleanup.None,
      payload: PayloadPolicy[M] = PayloadPolicy.default
  ): ReceiveActor[M, A] < (Sync & Abort[StartError])
end ActorScope

/** Runtime capability for opening explicit owner scopes (`ActorScope`). */
trait ScopeRuntime:
  /** Open an actor scope bound to the enclosing Kyo `Scope`. */
  def openScope: ActorScope < (Scope & Sync)

  /** Run `body` with a fresh owner scope, cancelling and joining all owned actors on exit. */
  final def scope[A, S](body: ActorScope => A < (Async & S)): A < (Async & S) =
    Scope.run(openScope.map(body))

private[actors] object LocalActorScope:
  private type CleanupStep = () => Unit < (Async & Abort[Throwable])

  private case object SetupClosed extends Exception("ActorSetup is already closed")
  private case object InitCancelled extends Exception("Actor initialization was cancelled")

  /** Checked positive cooperative batch budget for state actor loops (plain-type gate). */
  private[actors] opaque type BatchBudget = Int
  private[actors] object BatchBudget:
    val full: BatchBudget = 64
    def decrement(budget: BatchBudget): Option[BatchBudget] =
      if budget > 1 then Some(budget - 1) else None

  /** Tracks whether worker launch and completion-hook installation succeeded after reservation. */
  private enum InstallState derives CanEqual:
    case Uninstalled, Installed

  private[actors] trait LocalPendingStart[M] extends PendingStart[M]:
    def triggerCancelSync: Unit < Sync

    /** How far the start came. A test reads here that an abort is in. */
    def announcement: Announcement < Sync

  final private[actors] class Hooks(
      val onReserved: ActorAddress => Unit < Sync = _ => (),
      val beforeLaunch: () => Unit < Sync = () => (),
      val beforeAnnounce: () => Unit < Async = () => (),
      val beforeRelease: () => Unit < Sync = () => (),
      val afterRelease: () => Unit < Sync = () => ()
  )

  private[actors] object Hooks:
    val none: Hooks = new Hooks()

  final private class ScopeEntry(
      val stop: AllowUnsafe ?=> Unit,
      val awaitSettled: Unit < Async
  )

  final private case class FrozenCleanup(
      steps: Vector[CleanupStep],
      inFlight: Set[Fiber.Promise[Unit, Any]]
  )

  final private class LocalActorSetup extends ActorSetup:
    private type InFlight = Fiber.Promise[Unit, Any]
    private var state: SetupState[CleanupStep, InFlight] = SetupState.empty[CleanupStep, InFlight]

    private def registerStep(step: CleanupStep): RegistrationOutcome = synchronized {
      val (next, outcome) = state.register(step)
      state = next
      outcome
    }

    def onStop(cleanup: => Unit < (Async & Abort[Throwable])): RegistrationOutcome < Sync =
      Sync.defer(registerStep(() => cleanup))

    def acquireRelease[A](acquire: => A < (Async & Abort[Throwable]))(
        release: A => Unit < (Async & Abort[Throwable])
    ): A < (Async & Abort[Throwable]) =
      Fiber.Promise.init[Unit, Any].map { done =>
        Sync
          .defer {
            synchronized {
              val (next, outcome) = state.beginAcquire(done)
              state = next
              outcome
            }
          }
          .map {
            case RegistrationOutcome.AlreadyClosed => Abort.fail(SetupClosed)
            case RegistrationOutcome.Registered =>
              def finishInFlight: Unit < Sync =
                Sync.Unsafe.defer {
                  synchronized {
                    state = state.endAcquire(done)
                  }
                  done.unsafe.completeUnitDiscard()
                }

              Fiber
                .initUnscoped {
                  Abort
                    .run[Throwable](Async.defer(acquire))
                    .map {
                      case Result.Success(value) =>
                        Sync.defer(registerStep(() => release(value))).map {
                          case RegistrationOutcome.Registered =>
                            finishInFlight.andThen(Result.succeed(value))
                          case RegistrationOutcome.AlreadyClosed =>
                            Abort
                              .run[Throwable](Async.defer(release(value)))
                              .andThen(finishInFlight)
                              .andThen(Result.fail(SetupClosed))
                        }
                      case other => finishInFlight.andThen(other)
                    }
                }
                .map(_.uninterruptible.map(_.get).map(Abort.get))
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

  /** Execute every registered cleanup step in LIFO order, bounding each step with `limit` so a
    * stalled or failing step never skips remaining acquired resource releases.
    */
  private def runFrozenCleanup(
      snapshot: FrozenCleanup,
      clock: ActorClock,
      limit: TimeLimit
  ): Result[Throwable, Unit] < Async =
    def awaitInFlight: Option[Throwable] < Async =
      if snapshot.inFlight.isEmpty then None
      else
        Abort
          .run[Throwable](
            clock.within[Throwable, Unit](limit, CleanupTimedOut(limit))(
              Kyo.foreachDiscard(snapshot.inFlight.toVector)(_.uninterruptible.map(_.get))
            )
          )
          .map {
            case Result.Success(_) => None
            case Result.Failure(err) => Some(err)
            case Result.Panic(err) => Some(err)
          }

    def runSteps(
        remaining: List[CleanupStep],
        firstError: Option[Throwable]
    ): Option[Throwable] < Async =
      remaining match
        case Nil => firstError
        case head :: tail =>
          Abort
            .run[Throwable](
              clock.within[Throwable, Unit](limit, CleanupTimedOut(limit))(Async.defer(head()))
            )
            .map {
              case Result.Success(_) => runSteps(tail, firstError)
              case Result.Failure(err) => runSteps(tail, firstError.orElse(Some(err)))
              case Result.Panic(err) => runSteps(tail, firstError.orElse(Some(err)))
            }

    awaitInFlight.map { inFlightErr =>
      runSteps(snapshot.steps.toList, inFlightErr).map {
        case None => Result.succeed(())
        case Some(err) => Result.fail(err)
      }
    }
  end runFrozenCleanup

  private[actors] def runStateLoop[S, M, E](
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
                case None =>
                  Fiber
                    .use[Nothing, Unit, Any, Any](Async.defer(()))(_.get)
                    .andThen(loop(next, BatchBudget.full))
          }
      }
    loop(initial, BatchBudget.full).andThen(ReceiveEnd.Finished(()))
  end runStateLoop

  private[actors] def open(
      runtime: LocalRuntime,
      hooks: Hooks = Hooks.none
  ): ActorScope < (Scope & Sync) =
    Scope.acquireRelease(Sync.defer(new Impl(runtime, hooks)))(_.close)

  final private[actors] class Impl(
      runtime: LocalRuntime,
      hooks: Hooks
  ) extends ActorScope:
    private var state: ScopeState[ScopeEntry] = ScopeState.open[ScopeEntry]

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

    def close: Unit < Async =
      Sync.Unsafe
        .defer {
          val snapshot = synchronized {
            val (next, entries) = state.close
            state = next
            entries
          }
          snapshot.foreach(_.stop)
          snapshot
        }
        .map(entries => Kyo.foreachDiscard(entries)(_.awaitSettled))

    private def spawnImmediate[M, A](
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanup: ActorCleanup,
        payload: PayloadPolicy[M]
    )(
        program: Mailbox[M, A] => ActorTask.Loop[Scope, A]
    ): ReceiveActor[M, A] < (Sync & Abort[StartError]) =
      ActorClock.current.map { clock =>
        for
          ended <- Fiber.Promise.init[ReceiveEnd[A], Any]
          settled <- Fiber.Promise.init[ReceiveEnd[A], Any]
          cancelSignal <- Fiber.Promise.init[Unit, Any]
          actor <-
            val address = ActorAddress.next(name)
            val inbox = new Mailbox[M, A](
              mailbox,
              ended,
              runtime.observation,
              payload,
              clock,
              address,
              onRelease = () =>
                hooks
                  .beforeRelease()
                  .andThen(Sync.defer(releaseMember(address)))
                  .andThen(hooks.afterRelease()),
              onSettled =
                end => Sync.Unsafe.defer(settled.unsafe.completeDiscard(Result.succeed(end))),
              initialAnnouncement = Announcement.Starting
            )
            val entry = new ScopeEntry(
              stop =
                val _ = inbox.abortStartup(AbortOrigin.ScopeClosed, CancelPolicy.Always)
                cancelSignal.unsafe.completeUnitDiscard()
              ,
              awaitSettled = settled.uninterruptible.map(_.get).unit
            )
            Sync.defer(reserveEntry(address, entry)).map {
              case Left(error) => Abort.fail(error)
              case Right(_) =>
                var installed = InstallState.Uninstalled
                def finish(result: Result[Throwable, ReceiveEnd[A] < Any]): Unit < Sync =
                  val outcome: ReceiveEnd[A] < Any = result.foldError(
                    identity,
                    error =>
                      error.failureOrPanic match
                        case _: Interrupted => ReceiveEnd.Cancelled
                        case cause => ReceiveEnd.Failed(cause)
                  )
                  outcome.map(inbox.finish(_, () => ()))

                Sync.ensure[ReceiveActor[M, A], StartError, Sync](_ =>
                  Sync.Unsafe.defer {
                    if installed == InstallState.Uninstalled then
                      inbox.abortUnlaunched(ReceiveEnd.Cancelled)
                    else ()
                  }
                ) {
                  val loop: ActorTask.Loop[Scope, A] =
                    Sync.ensure[ReceiveEnd[A], Throwable, Async & Scope](_ => inbox.finishReading)(
                      Async.defer(program(inbox))
                    )
                  hooks
                    .onReserved(address)
                    .andThen(hooks.beforeLaunch())
                    .andThen(Sync.Unsafe.defer(inbox.started()))
                    .andThen(
                      ActorTask.supervisedWithCancel(cancelSignal, loop, cleanup).ensureMap {
                        task =>
                          import kyo.AllowUnsafe.embrace.danger
                          installed = InstallState.Installed
                          task.worker.unsafe
                            .onComplete(result => Sync.Unsafe.evalOrThrow(finish(result)))
                          new ReceiveActor[M, A]:
                            def ref: ActorRef[M] = inbox
                            def status = inbox.status
                            def join = settled.uninterruptible.map(_.get)
                            def close = inbox.close
                            def drain = inbox.seal.andThen(join)
                            def cancel = inbox.cancel(task).andThen(join)
                      }
                    )
                }
            }
        yield actor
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
      ).map(_.plain)

    def startReceive[M, A](
        program: Receive[M, A],
        name: Option[ActorName],
        mailbox: MailboxPolicy,
        cleanup: ActorCleanup,
        payload: PayloadPolicy[M]
    ): ReceiveActor[M, A] < (Sync & Abort[StartError]) =
      spawnImmediate[M, A](name, mailbox, cleanup, payload)(inbox => Receive.live(program, inbox))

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
        for
          ended <- Fiber.Promise.init[ReceiveEnd[Unit], Any]
          settled <- Fiber.Promise.init[ReceiveEnd[Unit], Any]
          cancelSignal <- Fiber.Promise.init[Unit, Any]
          ready <- Fiber.Promise.init[Result[StartError | Throwable, Unit], Any]
          pending <-
            val address = ActorAddress.next(name)
            val setup = new LocalActorSetup
            lazy val inbox: Mailbox[M, Unit] = new Mailbox[M, Unit](
              mailbox,
              ended,
              runtime.observation,
              payload,
              clock,
              address,
              onRelease = () =>
                hooks
                  .beforeRelease()
                  .andThen(Sync.defer(releaseMember(address)))
                  .andThen(hooks.afterRelease()),
              onSettled = end =>
                Sync.Unsafe.defer {
                  settled.unsafe.completeDiscard(Result.succeed(end))
                  val startFailure: StartError | Throwable = end match
                    case ReceiveEnd.Failed(cause) => cause
                    case ReceiveEnd.Cancelled
                        if inbox.currentAnnouncement == Announcement.Aborted(
                          AbortOrigin.ScopeClosed
                        ) =>
                      StartError.ScopeClosed
                    case _ => InitCancelled
                  ready.unsafe.completeDiscard(Result.succeed(Result.fail(startFailure)))
                },
              initialAnnouncement = Announcement.Starting
            )

            def abortFrom(origin: AbortOrigin, policy: CancelPolicy)(using AllowUnsafe): Unit =
              val res = inbox.abortStartup(origin, policy)
              if res == AbortResult.AbortedBeforeStart ||
                (res == AbortResult.AlreadyAnnounced && policy == CancelPolicy.Always)
              then cancelSignal.unsafe.completeUnitDiscard()

            val entry = new ScopeEntry(
              stop = abortFrom(AbortOrigin.ScopeClosed, CancelPolicy.Always),
              awaitSettled = settled.uninterruptible.map(_.get).unit
            )

            Sync.defer(reserveEntry(address, entry)).map {
              case Left(error) => Abort.fail(error)
              case Right(_) =>
                var installed = InstallState.Uninstalled
                val context = new ActorContext[M]:
                  def runtime: ActorRuntime = Impl.this.runtime
                  def reenqueue(message: M) = inbox.trySend(message)

                val supervisorLoop: ActorTask.Loop[Any, Unit] =
                  for
                    initResult <- Abort.run[Throwable] {
                      Scope.run {
                        Fiber
                          .init(Async.defer(init(setup)))
                          .map { initFiber =>
                            Async.raceFirst(
                              initFiber.get,
                              cancelSignal.uninterruptible
                                .map(_.get)
                                .andThen(Abort.fail(InitCancelled))
                            )
                          }
                      }
                    }
                    // Freeze ActorSetup immediately when init exits so late registrations fail
                    // while the actor is live (J213-6 / C5).
                    capturedCleanup <- Sync.defer(setup.freezeOnce())
                    bodyEnd <- (initResult match
                      case Result.Success(initialState) =>
                        hooks
                          .beforeAnnounce()
                          .andThen(Sync.Unsafe.defer(inbox.commitHandoff(ready)))
                          .map {
                            case false =>
                              ReceiveEnd.Cancelled: ReceiveEnd[Unit] < (Async & Abort[Throwable])
                            case true =>
                              Abort
                                .run[Throwable] {
                                  Scope.run {
                                    val runLoop =
                                      Sync.ensure[ReceiveEnd[Unit], Throwable, Async & Scope](_ =>
                                        inbox.finishReading
                                      )(
                                        runStateLoop[S, M, Scope](
                                          inbox,
                                          initialState,
                                          (s, m) => handle(context, s, m)
                                        )
                                      )
                                    Fiber.init(runLoop).map { handler =>
                                      Async.raceFirst(
                                        handler.get,
                                        cancelSignal.uninterruptible
                                          .map(_.get)
                                          .andThen(ReceiveEnd.Cancelled)
                                      )
                                    }
                                  }
                                }
                                .map {
                                  case Result.Success(end) => end
                                  case Result.Failure(err) => ReceiveEnd.Failed(err)
                                  case Result.Panic(err) => ReceiveEnd.Failed(err)
                                }
                          }
                      case Result.Failure(InitCancelled) =>
                        ReceiveEnd.Cancelled
                      case Result.Failure(err) =>
                        ReceiveEnd.Failed(err)
                      case Result.Panic(err) =>
                        ReceiveEnd.Failed(err)
                    ): ReceiveEnd[Unit] < (Async & Abort[Throwable])
                    cleaned <- runFrozenCleanup(capturedCleanup, clock, cleanupLimit)
                  yield bodyEnd.afterCleanup(cleaned)

                def finish(result: Result[Throwable, ReceiveEnd[Unit] < Any]): Unit < Sync =
                  val outcome: ReceiveEnd[Unit] < Any = result.foldError(
                    identity,
                    error =>
                      error.failureOrPanic match
                        case _: Interrupted => ReceiveEnd.Cancelled
                        case cause => ReceiveEnd.Failed(cause)
                  )
                  outcome.map(inbox.finish(_, () => ()))

                Sync.ensure[PendingStart[M], StartError, Sync](_ =>
                  Sync.Unsafe.defer {
                    if installed == InstallState.Uninstalled then
                      inbox.abortUnlaunched(ReceiveEnd.Cancelled)
                    else ()
                  }
                ) {
                  hooks
                    .onReserved(address)
                    .andThen(hooks.beforeLaunch())
                    .andThen(
                      Fiber.initUnscoped(supervisorLoop).ensureMap { worker =>
                        import kyo.AllowUnsafe.embrace.danger
                        installed = InstallState.Installed
                        val task =
                          ActorTask
                            .fromWorker[Unit](worker, cancelSignal.unsafe.completeUnitDiscard())
                        worker.unsafe.onComplete(result => Sync.Unsafe.evalOrThrow(finish(result)))
                        val plainActor = new ReceiveActor[M, Unit]:
                          def ref: ActorRef[M] = inbox
                          def status = inbox.status
                          def join = settled.uninterruptible.map(_.get)
                          def close = inbox.close
                          def drain = inbox.seal.andThen(join)
                          def cancel = inbox.cancel(task).andThen(join)
                        .plain

                        new LocalPendingStart[M]:
                          def await: Actor[M] < (Async & Abort[StartError | Throwable]) =
                            ready.uninterruptible.map(_.get).map {
                              case Result.Success(_) => plainActor
                              case Result.Failure(err) => Abort.fail(err)
                              case Result.Panic(err) => throw err
                            }

                          def triggerCancelSync: Unit < Sync =
                            Sync.Unsafe.defer(
                              abortFrom(AbortOrigin.CallerCancelled, CancelPolicy.Always)
                            )

                          def announcement: Announcement < Sync =
                            Sync.Unsafe.defer(inbox.currentAnnouncement)

                          def cancel: Unit < Async =
                            triggerCancelSync.andThen(settled.uninterruptible.map(_.get).unit)
                        end new
                      }
                    )
                }
            }
        yield pending
      }
  end Impl
end LocalActorScope
