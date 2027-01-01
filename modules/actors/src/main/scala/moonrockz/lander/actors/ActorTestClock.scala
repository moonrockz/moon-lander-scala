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

  private[actors] def awaitSleeper: Unit < Async = control.awaitPendingSleepers(1)

  private[actors] def instant: Duration = synchronized(calendar.now)
  def now: Duration < Sync = Sync.defer(instant)
  def pending: ActorCount < Sync = Sync.defer(synchronized(calendar.pending))

  private[actors] def register(delay: TimeLimit, work: Option[ScriptAlarms] = None)(using
      AllowUnsafe
  ): Alarm = synchronized {
    val alarm = install(delay.toKyoDuration)
    work.foreach(_.add(alarm, ScriptDeadline.after(this, delay)))
    alarm
  }
  private[actors] def registerAt(deadline: Duration)(using AllowUnsafe): Option[Alarm] =
    synchronized {
      val rem = deadline.minusOrZero(calendar.now)
      if rem <= Duration.Zero then None
      else Some(install(rem))
    }
  // A concurrent advance must see either no park or its entire alarm, never a stale start.
  private[actors] def registerRead(left: WaitRemaining)(using AllowUnsafe): ReadWindow =
    synchronized {
      ReadWindow(calendar.now, left, Some(install(left.duration)))
    }
  private def install(delay: Duration)(using AllowUnsafe): Alarm =
    val alarm = new Alarm(this)
    calendar = calendar.addAfter(delay, alarm)
    val count = calendar.pending.value
    observers.foreach { (gate, minimum) =>
      if count >= minimum.value then gate.unsafe.completeUnitDiscard()
    }
    alarm
  private[actors] def remove(alarm: Alarm): Unit = synchronized {
    calendar = calendar.remove(alarm)
  }

  def advance(by: TimeLimit): Unit < Async = advanceAndAwait(by)(())

  /** Await application effects after each wake, before the next deadline. The barrier must complete
    * without advancing this clock. Admission and repeat registration are automatic.
    */
  def advanceAndAwait(by: TimeLimit)(settle: => Unit < Async): Unit < Async =
    advanceBy(by.toKyoDuration)(settle)

  private[actors] def advanceBy(by: Duration)(settle: => Unit < Async): Unit < Async =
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
    Abort.run[Closed](turn.run(now.map(start => loop(start + by)))).map(_.getOrThrow)
  end advanceBy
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

private[actors] class ActorClock(val underlying: Clock, val control: Option[ActorTestClock]):
  def readTime(using AllowUnsafe): Duration =
    control.fold(underlying.unsafe.nowMonotonic())(_.instant)
  def beginRead(left: WaitRemaining)(using AllowUnsafe): ReadWindow = control match
    case Some(test) => test.registerRead(left)
    case None => ReadWindow(readTime, left, None)
  def awaitReadExpiry(deadline: ReadDeadline)(expire: => Unit < Sync): Unit < Async =
    Clock
      .let(underlying)(Clock.nowMonotonic.map(now => Async.sleep(deadline.remaining(now))))
      .andThen(expire)

  def within[E: ConcreteTag, A](limit: TimeLimit, error: E)(
      body: => A < (Async & Abort[E])
  ): A < (Async & Abort[E]) =
    control match
      case None =>
        Clock.let(underlying)(
          Async.timeoutWithError[E, A, Any](limit.toKyoDuration, Result.Failure(error))(body)
        )
      case Some(clock) =>
        ScriptAlarms.current.use { context =>
          val work = context.filter(_.clock eq clock)
          Sync.acquireReleaseWith(Sync.Unsafe.defer(clock.register(limit, work)))(alarm =>
            Sync.defer {
              work.fold(alarm.release())(_.release(alarm))
            }
          ) { alarm =>
            Async.raceFirst[E, A, Any](Async.defer(body), alarm.await.andThen(Abort.fail(error)))
          }
        }

  /** Run `body` against an exact absolute monotonic `deadline` without millisecond rounding or a
    * read-then-register gap on `ActorTestClock`.
    */
  def withinDeadline[E: ConcreteTag, A](deadline: Duration, error: E)(
      body: => A < (Async & Abort[E])
  ): A < (Async & Abort[E]) =
    control match
      case None =>
        Clock.let(underlying)(
          Clock.nowMonotonic.map { now =>
            val rem = deadline.minusOrZero(now)
            if rem <= Duration.Zero then Abort.fail(error)
            else Async.timeoutWithError[E, A, Any](rem, Result.Failure(error))(body)
          }
        )
      case Some(clock) =>
        Sync.acquireReleaseWith(Sync.Unsafe.defer(clock.registerAt(deadline)))(opt =>
          Sync.defer(opt.foreach(_.release()))
        ) {
          case None => Abort.fail(error)
          case Some(alarm) =>
            Async.raceFirst[E, A, Any](Async.defer(body), alarm.await.andThen(Abort.fail(error)))
        }
end ActorClock
object ActorClock:
  def current: ActorClock < Any =
    Clock.use(real => ActorTestClock.current.use(c => new ActorClock(real, c)))
