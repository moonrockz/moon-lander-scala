package moonrockz.lander.actors

import kyo.*

private[actors] trait LocalRuntime extends ActorRuntime with ReceiveRuntime with ScopeRuntime:
  private[actors] def observation: Option[EventHub]

  def openScope: ActorScope < (Scope & Sync) = LocalActorScope.open(this)

  def scope[E, A](
      body: ActorScope => A < (Async & Scope & Abort[E])
  ): A < (Async & Abort[E | Throwable]) =
    LocalActorScope.runStructured[E, A](this)(body)

  def scopeWith[E, A, S](
      body: ActorScope => A < (Async & Scope & Abort[E] & S)
  )(using Frame, Isolate[S, Async, S]): A < (Async & Abort[E | Throwable] & S) =
    LocalActorScope.runStructuredWith[E, A, S](this)(body)

  def startTimed[S, M, K](initial: S, mailbox: MailboxPolicy)(
      handle: (ActorTimers[K, M], S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Sync & Scope) =
    Actors.spawn[S, M, Any](
      initial,
      mailbox,
      () => (),
      observation,
      PayloadPolicy.omit,
      (loop, _) => ActorTask.single(loop)
    ) { inbox =>
      val timers = inbox.timers[K]
      (s, m) => handle(timers, s, m)
    }

  def startReceive[M, A](program: Receive[M, A], mailbox: MailboxPolicy, cleanup: ActorCleanup) =
    Actors.launchProgram[M, Scope, A](
      mailbox,
      () => (),
      observation,
      PayloadPolicy.omit,
      (loop, onProcessingEnd) => ActorTask.supervised(loop, cleanup, onProcessingEnd)
    )(inbox => Receive.live(program, inbox))

  def receive[M, K](mailbox: MailboxPolicy, cleanup: ActorCleanup)(
      program: ActorInbox[M, K] => Unit < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync) =
    Actors
      .launchProgram[M, Scope, Unit](
        mailbox,
        () => (),
        observation,
        PayloadPolicy.omit,
        (loop, onProcessingEnd) => ActorTask.supervised(loop, cleanup, onProcessingEnd)
      ) { inbox =>
        program(inbox.reader[K]).andThen(ReceiveEnd.Finished(()))
      }
      .map(_.plain)

  def start[S, M](
      initial: S,
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      payload: PayloadPolicy[M]
  )(
      handle: (S, M) => Next[S] < (Async & Abort[Throwable])
  ): Actor[M] < (Scope & Sync) =
    Actors.spawn[S, M, Any](
      initial,
      mailbox,
      onStop,
      observation,
      payload,
      (loop, _) => ActorTask.single(loop)
    )(_ => handle)

  def startWith[S, M](
      initial: => S < (Async & Abort[Throwable]),
      mailbox: MailboxPolicy,
      onStop: () => Unit < Sync,
      payload: PayloadPolicy[M]
  )(
      handle: (ActorContext[M], S, M) => Next[S] < (Scope & Async & Abort[Throwable])
  ): Actor[M] < (Scope & Async & Abort[Throwable]) =
    Async.defer(initial).map { state =>
      // Actor-owned child scope closed before parent cleanup and terminal join even when the
      // caller's enclosing Kyo Scope remains open (J214-C1).
      val childScope =
        new LocalActorScope.Impl(this, LocalActorScope.Hooks.none, new SharedSignal[Throwable])
      Actors.spawn[S, M, Scope](
        state,
        mailbox,
        onStop,
        observation,
        payload,
        (loop, onProcessingEnd) =>
          ActorTask.family(
            loop,
            onProcessingEnd,
            beforeCleanup = processing => childScope.close.andThen(processing)
          )
      ) { inbox =>
        val context = new ActorContext[M]:
          def runtime = LocalRuntime.this
          def scope = childScope
          def self = inbox
          def reenqueue(message: M) = inbox.trySend(message)
        (s, m) => handle(context, s, m)
      }
    }
end LocalRuntime

/** Whether async cleanup follows ambient `R80`/`R589` primary-over-cleanup precedence or structured
  * `R609` `CleanupFailed`/`CleanupTimedOut` wrapping.
  */
private[actors] enum CleanupMode derives CanEqual:
  case Ambient, Structured

/** A contextual actor signals cancellation to a supervisor. Only the handler is interrupted, so the
  * supervisor cannot return before the scope has finished releasing its children.
  */
final private[actors] class ActorTask[A] private (
    val worker: Fiber[ReceiveEnd[A], Abort[Throwable]],
    val stop: AllowUnsafe ?=> Unit
)
private[actors] object ActorTask:
  type Loop[E, A] = ReceiveEnd[A] < (Async & Abort[Throwable] & E)

  def fromWorker[A](
      worker: Fiber[ReceiveEnd[A], Abort[Throwable]],
      stop: AllowUnsafe ?=> Unit
  ): ActorTask[A] = new ActorTask(worker, stop)

  def single(loop: Loop[Any, Unit]): ActorTask[Unit] < Sync =
    Fiber.initUnscoped(loop).ensureMap { worker =>
      new ActorTask(worker, { val _ = worker.unsafe.interrupt() })
    }

  def family(
      loop: Loop[Scope, Unit],
      onProcessingEnd: ReceiveEnd[Unit] => ReceiveEnd[Unit] < Sync = (end: ReceiveEnd[Unit]) => end,
      beforeCleanup: ReceiveEnd[Unit] => ReceiveEnd[Unit] < Async = (end: ReceiveEnd[Unit]) => end
  ): ActorTask[Unit] < Sync =
    supervised(loop, ActorCleanup.None, onProcessingEnd, CleanupMode.Ambient, beforeCleanup)

  def supervised[A](
      loop: Loop[Scope, A],
      cleanup: ActorCleanup,
      onProcessingEnd: ReceiveEnd[A] => ReceiveEnd[A] < Sync = (end: ReceiveEnd[A]) => end,
      cleanupMode: CleanupMode = CleanupMode.Ambient,
      beforeCleanup: ReceiveEnd[A] => ReceiveEnd[A] < Async = (end: ReceiveEnd[A]) => end
  ): ActorTask[A] < Sync =
    Sync
      .defer(new SharedSignal[Unit])
      .map(cancel =>
        supervisedWithCancel(cancel, loop, cleanup, onProcessingEnd, cleanupMode, beforeCleanup)
      )

  def supervisedWithCancel[A](
      cancel: SharedSignal[Unit],
      loop: Loop[Scope, A],
      cleanup: ActorCleanup,
      onProcessingEnd: ReceiveEnd[A] => ReceiveEnd[A] < Sync = (end: ReceiveEnd[A]) => end,
      cleanupMode: CleanupMode = CleanupMode.Ambient,
      beforeCleanup: ReceiveEnd[A] => ReceiveEnd[A] < Async = (end: ReceiveEnd[A]) => end
  ): ActorTask[A] < Sync =
    Fiber
      .initUnscoped {
        // Handler + childScope teardown run inside Scope.run; closing Scope.run awaits any ambient
        // `context.runtime` children strictly BEFORE actor `cleanup` runs outside (J214-C4).
        Scope
          .run {
            def body: ReceiveEnd[A] < (Scope & Async & Abort[Throwable]) =
              Fiber.init(loop).map { handler =>
                Async
                  .raceFirst(
                    handler.get,
                    cancel.await.andThen(ReceiveEnd.Cancelled)
                  )
                  .map(end => handler.interrupt.andThen(end))
              }
            Abort.run[Throwable](body).map { result =>
              val processingEnd: ReceiveEnd[A] = result match
                case Result.Success(end) => end
                case Result.Failure(cause) => ReceiveEnd.Failed(cause)
                case Result.Panic(_: Interrupted) => ReceiveEnd.Cancelled
                case Result.Panic(cause) => ReceiveEnd.Failed(cause)

              onProcessingEnd(processingEnd).map(beforeCleanup)
            }
          }
          .map { afterChildren =>
            cleanup match
              case ActorCleanup.None => afterChildren
              case ActorCleanup.Within(limit, run) =>
                ActorClock.current.map { clock =>
                  Abort
                    .run[Throwable](
                      clock.within[Throwable, Unit](limit, CleanupBudgetExpired)(run())
                    )
                    .map { cleaned =>
                      cleanupMode match
                        case CleanupMode.Ambient =>
                          val ambientCleaned = cleaned match
                            case Result.Failure(CleanupBudgetExpired) =>
                              Result.fail(CleanupTimedOut(limit))
                            case other => other
                          afterChildren.afterCleanup(ambientCleaned)
                        case CleanupMode.Structured =>
                          val cleanupRes = cleaned match
                            case Result.Success(()) => CleanupResult.Succeeded
                            case Result.Failure(CleanupBudgetExpired) =>
                              CleanupResult.TimedOut(limit)
                            case Result.Failure(err) => CleanupResult.Failed(err)
                            case Result.Panic(err) => CleanupResult.Failed(err)
                          CleanupOutcome.resolve(afterChildren, cleanupRes)
                    }
                }
          }
      }
      .ensureMap { supervisor =>
        new ActorTask(supervisor, { val _ = cancel.complete(()) })
      }
end ActorTask
