package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit

/** Ordered actor deadlines on top of Kyo's virtual time. Use a fresh control per test. */
final class ActorTestClock private (
    control: Clock.TimeControl,
    turn: Meter,
    underlyingClock: Clock,
    monoOrigin: Duration
):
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
  private[actors] def registerDelay(delay: Duration)(using AllowUnsafe): Alarm =
    synchronized(install(delay))

  private def coherentRemaining(
      deadline: Clock.Deadline
  )(using AllowUnsafe): Duration =
    // Read `(controlElapsed, timeLeft)` from the same monotonic instant so concurrent
    // `advanceBy` between `calendar.step` and `control.set` cannot shift the target (`J215-C10`).
    var done = false
    var result = Duration.Zero
    while !done do
      val before = underlyingClock.unsafe.nowMonotonic()
      val left = deadline.unsafe.timeLeft()
      val after = underlyingClock.unsafe.nowMonotonic()
      if before == after then
        if left <= Duration.Zero then result = Duration.Zero
        else
          val controlElapsed = before.minusOrZero(monoOrigin)
          val absTarget = controlElapsed + left
          result = absTarget.minusOrZero(calendar.now)
        done = true
    result
  end coherentRemaining

  private[actors] def registerDeadline(
      deadline: Clock.Deadline
  )(using AllowUnsafe): Option[Alarm] =
    synchronized {
      val rem = coherentRemaining(deadline)
      if rem <= Duration.Zero then None
      else Some(install(rem))
    }

  /** Register one alarm for the earliest of two optional `Clock.Deadline`s using a single coherent
    * monotonic snapshot (`J215-6`, `J215-C10`).
    */
  private[actors] def registerDeadlines(
      first: Option[Clock.Deadline],
      second: Option[Clock.Deadline]
  )(using AllowUnsafe): Option[Alarm] =
    synchronized {
      val remOpt: Option[Duration] = (first, second) match
        case (Some(a), Some(b)) => Some(coherentRemaining(a).min(coherentRemaining(b)))
        case (Some(a), None) => Some(coherentRemaining(a))
        case (None, Some(b)) => Some(coherentRemaining(b))
        case (None, None) => None
      remOpt.flatMap { rem =>
        if rem <= Duration.Zero then None
        else Some(install(rem))
      }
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
        Clock.use { controlledClock =>
          Sync.Unsafe.defer(controlledClock.unsafe.nowMonotonic()).map { origin =>
            Meter.useMutex(false) { turn =>
              val clock = new ActorTestClock(control, turn, controlledClock, origin)
              current.let(Some(clock))(body(clock))
            }
          }
        }
      }
    }
end ActorTestClock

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
  def sleepFor(delay: Duration): Unit < Async =
    if delay <= Duration.Zero then ()
    else
      control match
        case None => Clock.let(underlying)(Async.sleep(delay))
        case Some(clock) =>
          Sync.acquireReleaseWith(Sync.Unsafe.defer(clock.registerDelay(delay)))(alarm =>
            Sync.defer(alarm.release())
          )(_.await)

  /** Sleep until the earliest of the supplied `Clock.Deadline`s expires, registering atomically
    * under `ActorTestClock`'s monitor so concurrent advances cannot create a read-then-register gap
    * (`J215-6`).
    */
  def sleepUntilDeadlines(
      first: Option[Clock.Deadline],
      second: Option[Clock.Deadline]
  ): Unit < Async =
    def minRemaining(using AllowUnsafe): Duration = (first, second) match
      case (Some(a), Some(b)) => a.unsafe.timeLeft().min(b.unsafe.timeLeft())
      case (Some(a), None) => a.unsafe.timeLeft()
      case (None, Some(b)) => b.unsafe.timeLeft()
      case (None, None) => Duration.Zero

    control match
      case None =>
        Clock.let(underlying) {
          Sync.Unsafe.defer(minRemaining).map { rem =>
            if rem <= Duration.Zero then () else Async.sleep(rem)
          }
        }
      case Some(clock) =>
        Sync.acquireReleaseWith(Sync.Unsafe.defer(clock.registerDeadlines(first, second)))(opt =>
          Sync.defer(opt.foreach(_.release()))
        ) {
          case None => ()
          case Some(alarm) => alarm.await
        }
  end sleepUntilDeadlines

  /** Register a delayed callback. On `ActorTestClock`, the `Alarm` is registered synchronously
    * before this `Sync` effect returns so subsequent `advance` calls never miss it. Interrupting
    * the returned fiber cancels only the pending wait and never aborts an already-fired callback.
    */
  def schedule(delay: Duration)(onFire: => Unit < Async): Fiber[Unit, Any] < Sync =
    if delay <= Duration.Zero then Fiber.initUnscoped(onFire).andThen(Fiber.unit)
    else
      control match
        case None =>
          Fiber.initUnscoped(
            Clock.let(underlying)(Async.sleep(delay)).andThen(Fiber.initUnscoped(onFire).unit)
          )
        case Some(clock) =>
          Sync.Unsafe.defer(clock.registerDelay(delay)).map { alarm =>
            Fiber.initUnscoped(
              Sync
                .ensure(Sync.defer(alarm.release()))(alarm.await)
                .andThen(Fiber.initUnscoped(onFire).unit)
            )
          }

  /** Register a callback for the earliest of two optional `Clock.Deadline`s. On `ActorTestClock`,
    * registration happens synchronously under the clock monitor before returning (`J215-6`).
    * Interrupting the returned fiber cancels only the pending wait.
    */
  def scheduleDeadlines(
      first: Option[Clock.Deadline],
      second: Option[Clock.Deadline]
  )(onFire: => Unit < Async): Fiber[Unit, Any] < Sync =
    def minRemaining(using AllowUnsafe): Duration = (first, second) match
      case (Some(a), Some(b)) => a.unsafe.timeLeft().min(b.unsafe.timeLeft())
      case (Some(a), None) => a.unsafe.timeLeft()
      case (None, Some(b)) => b.unsafe.timeLeft()
      case (None, None) => Duration.Zero

    control match
      case None =>
        Fiber.initUnscoped(
          Clock.let(underlying) {
            Sync.Unsafe.defer(minRemaining).map { rem =>
              if rem <= Duration.Zero then Fiber.initUnscoped(onFire).unit
              else Async.sleep(rem).andThen(Fiber.initUnscoped(onFire).unit)
            }
          }
        )
      case Some(clock) =>
        Sync.Unsafe.defer(clock.registerDeadlines(first, second)).map {
          case None => Fiber.initUnscoped(onFire).andThen(Fiber.unit)
          case Some(alarm) =>
            Fiber.initUnscoped(
              Sync
                .ensure(Sync.defer(alarm.release()))(alarm.await)
                .andThen(Fiber.initUnscoped(onFire).unit)
            )
        }
    end match
  end scheduleDeadlines

  /** Register a callback for an absolute monotonic `WorkerTime`. Computing remaining time inside
    * `ActorTestClock`'s monitor guarantees that an intervening `advance` never shifts a timer into
    * the future. Interrupting the returned fiber cancels only the pending wait.
    */
  def scheduleAt(target: WorkerTime)(onFire: => Unit < Async): Fiber[Unit, Any] < Sync =
    control match
      case None =>
        Fiber.initUnscoped(
          Clock.let(underlying) {
            Sync.Unsafe.defer(nowWorkerTime.remainingUntil(target)).map { rem =>
              if rem <= Duration.Zero then Fiber.initUnscoped(onFire).unit
              else Async.sleep(rem).andThen(Fiber.initUnscoped(onFire).unit)
            }
          }
        )
      case Some(clock) =>
        Sync.Unsafe.defer(clock.registerAt(target.toMillis.millis)).map {
          case None => Fiber.initUnscoped(onFire).andThen(Fiber.unit)
          case Some(alarm) =>
            Fiber.initUnscoped(
              Sync
                .ensure(Sync.defer(alarm.release()))(alarm.await)
                .andThen(Fiber.initUnscoped(onFire).unit)
            )
        }

  def nowWorkerTime(using AllowUnsafe): WorkerTime =
    WorkerTime.ofMillis(readTime.toMillis)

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
