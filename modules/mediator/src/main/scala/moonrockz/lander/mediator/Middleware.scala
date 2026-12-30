package moonrockz.lander.mediator

import kyo.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.logging.Logger

/** A step around one send or entire publish. Invoke next at most once and evaluate its result once
  * inline. Do not fork, replay or retain either value. The original context is captured.
  */
trait Middleware[C, Q, R, E]:
  /** Short-circuit, transform the input or reply, or handle a downstream failure. */
  def apply(context: C, input: Q, next: Q => Dispatch[E, R]): Dispatch[E, R]

object Middleware:
  /** Run the hook first. A failure skips the remaining pipeline. */
  def before[C, Q, R, E](hook: (C, Q) => Dispatch[E, Unit]): Middleware[C, Q, R, E] =
    (ctx, input, next) => hook(ctx, input).andThen(next(input))

  /** Observe only a successful reply. */
  def after[C, Q, R, E](hook: (C, Q, R) => Dispatch[E, Unit]): Middleware[C, Q, R, E] =
    (ctx, input, next) => next(input).map(reply => hook(ctx, input, reply).andThen(reply))

  /** Run synchronous cleanup once on every exit, preserving the original outcome even on a defect.
    * The cleanup ends before the caller has the outcome.
    */
  def ensuring[C, Q, R, E](hook: (C, Q) => Unit < Sync)(using
      ConcreteTag[E | MediatorError]
  ): Middleware[C, Q, R, E] =
    (ctx, input, next) => finishing(safely(hook(ctx, input)))(next(input))

  // Name the failure type. Without it Kyo passes a typed failure straight to the fiber, which
  // answers its caller first and runs the hook after that.
  private def finishing[E, R](hook: Unit < Sync)(step: => Dispatch[E, R])(using
      ConcreteTag[E | MediatorError]
  ): Dispatch[E, R] =
    Sync.ensure[R, E | MediatorError, Async](_ => hook)(step)

  private def safely(hook: => Unit < Sync): Unit < Sync =
    Abort.run[Throwable](Sync.defer(hook)).unit

  /** Use the active Kyo clock. Only expiry of this deadline creates a new timeout. */
  def timeout[C, Q, R, E](limit: TimeLimit): Middleware[C, Q, R, E] =
    (_, input, next) =>
      Async.timeoutWithError[E | MediatorError, R, Any](
        limit.toKyoDuration,
        Result.Failure(MediatorError.TimedOut(limit))
      )(next(input))

  private enum Outcome:
    case Succeeded, Failed, Cancelled

  /** Write fixed messages. Logger defects cannot replace the dispatch result. */
  def logging[C, Q, R, E](
      logger: Logger
  )(using ConcreteTag[E | MediatorError]): Middleware[C, Q, R, E] =
    (_, input, next) =>
      // Kyo can discard a suspended continuation without passing Interrupted to the
      // release hook. Only a completed call can record a success or a handler failure.
      AtomicRef.init(Outcome.Cancelled).map { outcome =>
        finishing(safely {
          outcome.get.map {
            case Outcome.Succeeded => logger.info("Dispatch succeeded")
            case Outcome.Failed => logger.warn("Dispatch failed")
            case Outcome.Cancelled => logger.warn("Dispatch cancelled")
          }
        }) {
          safely(logger.info("Dispatch started")).andThen {
            Abort.run[E | MediatorError](next(input)).map { result =>
              val completed = if result.isSuccess then Outcome.Succeeded else Outcome.Failed
              outcome.set(completed).andThen(Abort.get(result))
            }
          }
        }
      }
end Middleware
