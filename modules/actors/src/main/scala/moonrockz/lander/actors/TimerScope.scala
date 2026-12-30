package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Contravariant, send-only destinations for supervised schedules. */
sealed trait TimerDestination[-M]:
  private[actors] def deliver(
      message: M,
      marker: Option[AdmissionMarker],
      alarm: Option[Alarm]
  ): Unit < (Async & Abort[ActorError])
  final def contramap[A](f: A => M): TimerDestination[A] = new TimerDestination[A]:
    def deliver(message: A, marker: Option[AdmissionMarker], alarm: Option[Alarm]) =
      TimerDestination.this.deliver(f(message), marker, alarm)

object TimerDestination:
  def actor[M](ref: ActorRef[M]): TimerDestination[M] = new TimerDestination[M]:
    def deliver(message: M, marker: Option[AdmissionMarker], alarm: Option[Alarm]) =
      ref.sendTick(message, new TimerAdmission(marker, alarm))

  def channel[M](queue: Channel[M]): TimerDestination[M] = new TimerDestination[M]:
    def deliver(message: M, marker: Option[AdmissionMarker], alarm: Option[Alarm]) =
      Abort
        .run[Closed] {
          queue
            .offer(message)
            .ensureMap { accepted =>
              if accepted then marker.foreach(_.record())
              accepted
            }
            .map {
              case true => ()
              case false =>
                Sync
                  .defer(alarm.foreach(_.release()))
                  .andThen(queue.put(message).ensureMap(_ => marker.foreach(_.record())))
            }

        }
        .map {
          case Result.Failure(_) => Abort.fail(ActorError.Closed)
          case Result.Panic(error) => throw error
          case Result.Success(_) => ()
        }

  /** A non-blocking application callback. A typed failure ends the owning timer scope. */
  def apply[M](send: M => Unit < (Sync & Abort[Throwable])): TimerDestination[M] =
    new TimerDestination[M]:
      def deliver(message: M, marker: Option[AdmissionMarker], alarm: Option[Alarm]) =
        Abort
          .run[Throwable](Sync.defer(send(message)).ensureMap(_ => marker.foreach(_.record())))
          .map {
            case Result.Success(_) => ()
            case Result.Failure(error) => Abort.fail(ActorError.Failed(error))
            case Result.Panic(error) => Abort.fail(ActorError.Failed(error))
          }
end TimerDestination

/** Own many timers with one Kyo finalizer. Completed tasks release their registrations. */
final class TimerScope private (clock: ActorClock, failure: Fiber.Promise[ActorError, Any]):
  private enum State:
    case Open(workers: Set[Scheduled.Worker])
    case Closed

  private var state = State.Open(Set.empty)

  def active: ActorCount < Sync = Sync.defer(synchronized {
    state match
      case State.Open(workers) => ActorCount.sizeOf(workers)
      case State.Closed => ActorCount.zero
  })

  def sendAfter[M](
      destination: TimerDestination[M],
      delay: TimeLimit,
      message: M
  ): ActorTimer < (Sync & Abort[ActorError]) =
    sendRepeated(destination, ActorSchedule.fixed(delay).upTo(MessageCount.one), message)

  def sendRepeated[M](
      destination: TimerDestination[M],
      schedule: ActorSchedule,
      message: M
  ): ActorTimer < (Sync & Abort[ActorError]) =
    Scheduled
      .prepare(clock, schedule, error => failure.completeDiscard(Result.succeed(error)))(
        (last, alarm) => destination.deliver(message, last, alarm)
      )
      .map { plan =>
        Sync.Unsafe.defer {
          Fiber
            .initUnscoped(plan.run)
            .ensureMap { task =>
              synchronized {
                state match
                  case State.Closed =>
                    val _ = task.unsafe.interrupt()
                    None
                  case State.Open(workers) =>
                    state = State.Open(workers + task)
                    task.unsafe.onComplete { _ =>
                      synchronized {
                        state match
                          case State.Open(live) => state = State.Open(live - task)
                          case State.Closed => ()
                      }
                    }
                    plan.activate(task)
                    Some(plan.handle(task))
              }
            }
            .map {
              case Some(timer) => timer
              case None => Abort.fail(ActorError.Closed)
            }
        }
      }

  private def close: Unit < Async =
    Sync
      .defer {
        synchronized {
          val old = state
          state = State.Closed
          old
        }
      }
      .map {
        case State.Open(workers) => Kyo.foreachDiscard(workers.toVector)(_.interruptAwait)
        case State.Closed => ()
      }
end TimerScope

object TimerScope:
  def run[A](body: TimerScope => A < (Async & Abort[ActorError])): A < (Async & Abort[ActorError]) =
    Fiber.Promise.init[ActorError, Any].map { failure =>
      Scope
        .run {
          Scope
            .acquireRelease(ActorClock.current.map(clock => new TimerScope(clock, failure)))(
              _.close
            )
            .map { owner =>
              Async.raceFirst[ActorError, A, Any](
                Async.defer(body(owner)),
                failure.uninterruptible.map(_.get).map(e => Abort.fail(e))
              )
            }
        }
        .map { value =>
          failure.poll.map {
            case Present(Result.Success(error)) => error.map(e => Abort.fail(e))
            case _ => value
          }
        }
    }
end TimerScope
