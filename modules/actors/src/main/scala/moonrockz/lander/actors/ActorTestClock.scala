package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Ordered actor deadlines on top of Kyo's virtual time. Use a fresh control per test. */
final class ActorTestClock private (control: Clock.TimeControl, turn: Meter):
  private var calendar = new Timeline[Alarm]
  private type Observer = Fiber.Promise[Unit, Any]
  private var observers = Map.empty[Observer, MessageCount]

  /** Wait for registration, without advancing time or guessing how often to yield. */
  def awaitPending(minimum: MessageCount = MessageCount.one): Unit < Async =
    Sync.acquireReleaseWith(Sync.Unsafe.defer {
      synchronized {
        if calendar.pending.value >= minimum.value then None
        else
          val gate = Fiber.Promise.Unsafe.init[Unit, Any]().safe
          observers = observers.updated(gate, minimum)
          Some(gate)
      }
    })(gate => Sync.defer(synchronized(gate.foreach(g => observers -= g))))[Unit, Nothing, Async] {
      case Some(gate) => gate.get
      case None => ()
    }

  def now: Duration < Sync = Sync.defer(synchronized(calendar.now))
  def pending: ActorCount < Sync = Sync.defer(synchronized(calendar.pending))

  private[actors] def register(delay: TimeLimit)(using AllowUnsafe): Alarm = synchronized {
    val alarm = new Alarm(this)
    calendar = calendar.add(delay, alarm)
    val count = calendar.pending.value
    observers.foreach { (gate, minimum) =>
      if count >= minimum.value then gate.unsafe.completeUnitDiscard()
    }
    alarm
  }
  private[actors] def remove(alarm: Alarm): Unit = synchronized {
    calendar = calendar.remove(alarm)
  }

  def advance(by: TimeLimit): Unit < Async = advanceAndAwait(by)(())

  /** Await application effects after each wake, before the next deadline. The barrier must complete
    * without advancing this clock. Admission and repeat registration are automatic.
    */
  def advanceAndAwait(by: TimeLimit)(settle: => Unit < Async): Unit < Async =
    def loop(target: Duration): Unit < Async =
      Sync
        .defer {
          synchronized {
            val (next, due) = calendar.step(target)
            calendar = next
            (next.now, due)
          }
        }
        .map { (instant, due) =>
          control.set(Instant.Epoch + instant, Duration.Zero).andThen {
            due match
              case None => ()
              case Some(alarm) => alarm.fire.andThen(settle).andThen(loop(target))
          }
        }
    Abort.run[Closed](turn.run(now.map(start => loop(start + by.toKyoDuration)))).map(_.getOrThrow)
  end advanceAndAwait
end ActorTestClock

object ActorTestClock:
  private[actors] val current = Local.init[Option[ActorTestClock]](None)
  def run[A, S](body: ActorTestClock => A < S): A < (S & Sync) =
    Clock.let(Clock.live) {
      Clock.withTimeControl { control =>
        Meter.useMutex(false) { turn =>
          val clock = new ActorTestClock(control, turn)
          current.let(Some(clock))(body(clock))
        }
      }
    }

/** Only the clock wakes a registration. Its owner releases it on completion or cancellation. */
final private[actors] class Alarm(clock: ActorTestClock)(using AllowUnsafe):
  private val wake = Fiber.Promise.Unsafe.init[Unit, Any]().safe
  private val settled = Fiber.Promise.Unsafe.init[Unit, Any]().safe
  def fire: Unit < Async = wake.completeUnitDiscard.andThen(settled.uninterruptible.map(_.get))
  def await: Unit < Async = wake.get
  def release(): Unit =
    clock.remove(this)
    settled.unsafe.completeUnitDiscard()

final private[actors] class ActorClock(val underlying: Clock, val control: Option[ActorTestClock]):
  def within[E: ConcreteTag, A](limit: TimeLimit, error: E)(
      body: => A < (Async & Abort[E])
  ): A < (Async & Abort[E]) =
    control match
      case None =>
        Clock.let(underlying)(
          Async.timeoutWithError[E, A, Any](limit.toKyoDuration, Result.Failure(error))(body)
        )
      case Some(clock) =>
        Sync.acquireReleaseWith(Sync.Unsafe.defer(clock.register(limit)))(alarm =>
          Sync.defer(alarm.release())
        ) { alarm =>
          Async.raceFirst[E, A, Any](Async.defer(body), alarm.await.andThen(Abort.fail(error)))
        }
end ActorClock
object ActorClock:
  def current: ActorClock < Any =
    Clock.use(real => ActorTestClock.current.use(c => new ActorClock(real, c)))
