package moonrockz.lander.actors

import kyo.*
import moonrockz.lander.core.TimeLimit
import scala.annotation.tailrec

/** Checked failures when constructing an elastic policy, logical slot ID, or membership snapshot.
  * Constructors are private so invalid diagnostics cannot be fabricated.
  */
sealed trait ElasticPolicyError derives CanEqual

object ElasticPolicyError:
  final class InvertedBounds private (val minimum: PoolSize, val maximum: PoolSize)
      extends ElasticPolicyError:
    override def equals(other: Any): Boolean = other match
      case that: InvertedBounds => this.minimum == that.minimum && this.maximum == that.maximum
      case _ => false
    override def hashCode(): Int = 31 * minimum.hashCode + maximum.hashCode
    override def toString: String = s"InvertedBounds(${minimum.value}, ${maximum.value})"

  object InvertedBounds:
    def unapply(error: InvertedBounds): Some[(PoolSize, PoolSize)] =
      Some((error.minimum, error.maximum))
    private[actors] def reject(minimum: PoolSize, maximum: PoolSize): Option[InvertedBounds] =
      if minimum.value > maximum.value then Some(new InvertedBounds(minimum, maximum))
      else None

  final class InvalidSlot private (val input: Int) extends ElasticPolicyError:
    override def equals(other: Any): Boolean = other match
      case that: InvalidSlot => this.input == that.input
      case _ => false
    override def hashCode(): Int = input
    override def toString: String = s"InvalidSlot($input)"

  object InvalidSlot:
    def unapply(error: InvalidSlot): Some[Int] = Some(error.input)
    private[actors] def reject(input: Int): Option[InvalidSlot] =
      if input < 0 || input >= SlotId.MaxSlots then Some(new InvalidSlot(input))
      else None

  case object EmptyMembership extends ElasticPolicyError

  final class DuplicateSlot private (val slot: SlotId) extends ElasticPolicyError:
    override def equals(other: Any): Boolean = other match
      case that: DuplicateSlot => this.slot == that.slot
      case _ => false
    override def hashCode(): Int = slot.hashCode
    override def toString: String = s"DuplicateSlot(${slot.value})"

  object DuplicateSlot:
    def unapply(error: DuplicateSlot): Some[SlotId] = Some(error.slot)
    private[actors] def create(slot: SlotId): DuplicateSlot = new DuplicateSlot(slot)
end ElasticPolicyError

/** Checked failures when constructing worker supervision identifiers or restart budgets. */
sealed trait WorkerConfigError derives CanEqual

object WorkerConfigError:
  final class InvalidRestartCount private (val input: Int) extends WorkerConfigError:
    override def equals(other: Any): Boolean = other match
      case that: InvalidRestartCount => this.input == that.input
      case _ => false
    override def hashCode(): Int = input
    override def toString: String = s"InvalidRestartCount($input)"

  object InvalidRestartCount:
    def unapply(error: InvalidRestartCount): Some[Int] = Some(error.input)
    private[actors] def reject(input: Int): Option[InvalidRestartCount] =
      if input < 1 then Some(new InvalidRestartCount(input))
      else None

  final class InvalidCallId private (val input: Long) extends WorkerConfigError:
    override def equals(other: Any): Boolean = other match
      case that: InvalidCallId => this.input == that.input
      case _ => false
    override def hashCode(): Int = input.hashCode
    override def toString: String = s"InvalidCallId($input)"

  object InvalidCallId:
    def unapply(error: InvalidCallId): Some[Long] = Some(error.input)
    private[actors] def reject(input: Long): Option[InvalidCallId] =
      if input < 1L then Some(new InvalidCallId(input))
      else None

  case object EmptyBackoffSchedule extends WorkerConfigError
end WorkerConfigError

/** Zero-allocation stable logical slot identifier in `0..63`. */
opaque type SlotId = Int

object SlotId:
  val MaxSlots: Int = 64
  val first: SlotId = 0

  given CanEqual[SlotId, SlotId] = CanEqual.derived
  given Ordering[SlotId] = Ordering.Int

  def of(index: Int): Result[ElasticPolicyError, SlotId] =
    ElasticPolicyError.InvalidSlot.reject(index) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(index)

  private[actors] def fromPoolSlot(size: PoolSize, hash: KeyHash): SlotId =
    size.slot(KeyHash.bits(hash))

  private[actors] def range(size: PoolSize): Vector[SlotId] =
    Vector.tabulate(size.value)(identity)

  extension (id: SlotId) def value: Int = id
end SlotId

/** Zero-allocation positive worker call identifier (`>= 1`, wrapping `Long.MaxValue -> 1`). */
opaque type CallId = Long

object CallId:
  val first: CallId = 1L

  given CanEqual[CallId, CallId] = CanEqual.derived
  given Ordering[CallId] = Ordering.Long

  def of(value: Long): Result[WorkerConfigError, CallId] =
    WorkerConfigError.InvalidCallId.reject(value) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(value)

  extension (id: CallId)
    def value: Long = id
    def next: CallId = if id == Long.MaxValue then first else id + 1L

/** Zero-allocation positive restart count bound (`>= 1`). */
opaque type RestartCount = Int

object RestartCount:
  given CanEqual[RestartCount, RestartCount] = CanEqual.derived
  given Ordering[RestartCount] = Ordering.Int

  def of(value: Int): Result[WorkerConfigError, RestartCount] =
    WorkerConfigError.InvalidRestartCount.reject(value) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(value)

  private[actors] def positive(value: Int): RestartCount =
    if value < 1 then 1 else value

  extension (count: RestartCount) def value: Int = count

/** Zero-allocation 64-bit key hash supplied by callers for keyed dispatch and rendezvous placement.
  */
opaque type KeyHash = Long

object KeyHash:
  private val FnvOffsetBasis: Long = 0xcbf29ce484222325L
  private val FnvPrime: Long = 0x100000001b3L

  given CanEqual[KeyHash, KeyHash] = CanEqual.derived

  def of(bits: Long): KeyHash = bits

  /** Portable 64-bit FNV-1a hash of the UTF-8 encoding of `text`. */
  def fnv1a64(text: String): KeyHash =
    val bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8)
    var hash = FnvOffsetBasis
    var i = 0
    while i < bytes.length do
      hash ^= (bytes(i).toLong & 0xffL)
      hash *= FnvPrime
      i += 1
    hash

  extension (hash: KeyHash) def bits: Long = hash
end KeyHash

/** Zero-allocation unsigned 64-bit rendezvous score. */
opaque type RendezvousScore = Long

object RendezvousScore:
  given CanEqual[RendezvousScore, RendezvousScore] = CanEqual.derived
  given Ordering[RendezvousScore] = (a, b) => java.lang.Long.compareUnsigned(a, b)

  private[actors] def fromBits(bits: Long): RendezvousScore = bits

  extension (score: RendezvousScore)
    def bits: Long = score
    def outranks(other: RendezvousScore): Boolean =
      java.lang.Long.compareUnsigned(score, other) > 0

/** Zero-allocation non-negative membership revision (`>= 0`, saturating at `Long.MaxValue`). */
opaque type MembershipRevision = Long

object MembershipRevision:
  val initial: MembershipRevision = 0L

  given CanEqual[MembershipRevision, MembershipRevision] = CanEqual.derived
  given Ordering[MembershipRevision] = Ordering.Long

  private[actors] def fromNonNegative(value: Long): MembershipRevision =
    if value < 0L then 0L else value

  extension (rev: MembershipRevision)
    def value: Long = rev
    def next: MembershipRevision =
      if rev == Long.MaxValue then Long.MaxValue else rev + 1L

/** Zero-allocation monotonic session generation (`>= 0`, saturating at `Long.MaxValue`). */
opaque type SessionGeneration = Long

object SessionGeneration:
  val initial: SessionGeneration = 0L

  given CanEqual[SessionGeneration, SessionGeneration] = CanEqual.derived
  given Ordering[SessionGeneration] = Ordering.Long

  extension (gen: SessionGeneration)
    def value: Long = gen
    def next: SessionGeneration =
      if gen == Long.MaxValue then Long.MaxValue else gen + 1L

/** Zero-allocation monotonic ready-credit sequence (`>= 0`, saturating at `Long.MaxValue`). */
opaque type CreditOrder = Long

object CreditOrder:
  val initial: CreditOrder = 0L

  given CanEqual[CreditOrder, CreditOrder] = CanEqual.derived
  given Ordering[CreditOrder] = Ordering.Long

  extension (order: CreditOrder)
    def value: Long = order
    def next: CreditOrder =
      if order == Long.MaxValue then Long.MaxValue else order + 1L

/** Zero-allocation monotonic wakeup timer generation (`>= 0`, saturating at `Long.MaxValue`). */
opaque type TimerGeneration = Long

object TimerGeneration:
  val initial: TimerGeneration = 0L

  given CanEqual[TimerGeneration, TimerGeneration] = CanEqual.derived
  given Ordering[TimerGeneration] = Ordering.Long

  extension (gen: TimerGeneration)
    def value: Long = gen
    def next: TimerGeneration =
      if gen == Long.MaxValue then Long.MaxValue else gen + 1L

/** Zero-allocation monotonic reservation identifier (`>= 1`, saturating at `Long.MaxValue`). */
opaque type ReservationId = Long

object ReservationId:
  val first: ReservationId = 1L

  given CanEqual[ReservationId, ReservationId] = CanEqual.derived
  given Ordering[ReservationId] = Ordering.Long

  extension (id: ReservationId)
    def value: Long = id
    def next: ReservationId =
      if id == Long.MaxValue then Long.MaxValue else id + 1L

/** Zero-allocation monotonic work item identifier (`>= 1`, saturating at `Long.MaxValue`). */
opaque type WorkId = Long

object WorkId:
  val first: WorkId = 1L

  given CanEqual[WorkId, WorkId] = CanEqual.derived
  given Ordering[WorkId] = Ordering.Long

  extension (id: WorkId)
    def value: Long = id
    def next: WorkId =
      if id == Long.MaxValue then Long.MaxValue else id + 1L

/** Zero-allocation monotonic caller recipient identifier (`>= 1`, saturating at `Long.MaxValue`).
  * Stable across waiting, FIFO promotion, coalescing attachment, dispatch, and settlement.
  */
private[actors] opaque type RecipientId = Long

private[actors] object RecipientId:
  val first: RecipientId = 1L

  given CanEqual[RecipientId, RecipientId] = CanEqual.derived
  given Ordering[RecipientId] = Ordering.Long

  extension (id: RecipientId)
    def value: Long = id
    def next: RecipientId =
      if id == Long.MaxValue then Long.MaxValue else id + 1L

/** Checked failures when constructing a `RetryCount` or `RetryBudget`. Constructors are private so
  * invalid diagnostics cannot be fabricated.
  */
sealed trait RetryError derives CanEqual

object RetryError:
  final class NonPositiveMaxRetries private (val input: Int) extends RetryError:
    override def equals(other: Any): Boolean = other match
      case that: NonPositiveMaxRetries => this.input == that.input
      case _ => false
    override def hashCode(): Int = input
    override def toString: String = s"NonPositiveMaxRetries($input)"

  object NonPositiveMaxRetries:
    def unapply(error: NonPositiveMaxRetries): Some[Int] = Some(error.input)
    private[actors] def reject(input: Int): Option[NonPositiveMaxRetries] =
      if input < 1 then Some(new NonPositiveMaxRetries(input))
      else None

  case object EmptyRetryBackoff extends RetryError
end RetryError

/** Zero-allocation positive retry count / 1-based retry attempt number (`>= 1`, saturating at
  * `Int.MaxValue`).
  */
opaque type RetryCount = Int

object RetryCount:
  val first: RetryCount = 1

  given CanEqual[RetryCount, RetryCount] = CanEqual.derived
  given Ordering[RetryCount] = Ordering.Int

  def of(value: Int): Result[RetryError, RetryCount] =
    RetryError.NonPositiveMaxRetries.reject(value) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(value)

  extension (count: RetryCount)
    def value: Int = count
    def next: RetryCount = if count == Int.MaxValue then Int.MaxValue else count + 1

/** Checked retry attempt bound and non-empty backoff schedule for opt-in idempotent calls (`R622`).
  */
final class RetryBudget private (
    val maxRetries: RetryCount,
    val backoff: Vector[TimeLimit]
) derives CanEqual:
  /** Backoff delay for 1-based retry `attempt` (`>= 1`), clamped to the last schedule entry. */
  def delayFor(attempt: RetryCount): TimeLimit =
    val idx = math.min(attempt.value - 1, backoff.length - 1)
    backoff(idx)

  override def equals(other: Any): Boolean = other match
    case that: RetryBudget =>
      this.maxRetries == that.maxRetries && this.backoff == that.backoff
    case _ => false

  override def hashCode(): Int = 31 * maxRetries.hashCode + backoff.hashCode

  override def toString: String =
    s"RetryBudget(maxRetries=${maxRetries.value}, backoff=$backoff)"
end RetryBudget

object RetryBudget:
  def of(
      maxRetries: RetryCount,
      backoff: Seq[TimeLimit]
  ): Result[RetryError, RetryBudget] =
    val steps = backoff.toVector
    if steps.isEmpty then Result.fail(RetryError.EmptyRetryBackoff)
    else Result.succeed(new RetryBudget(maxRetries, steps))

/** Explicit retry policy for managed pool calls (`R622`). `NoRetry` is always the default so
  * non-idempotent work is never replayed automatically.
  */
enum WorkerRetryPolicy:
  case NoRetry
  case Idempotent(budget: RetryBudget, retryable: ManagedPoolError => Boolean)

/** Checked failures when constructing a `MissedProbeLimit`. Constructor is private so invalid
  * diagnostics cannot be fabricated.
  */
sealed trait HeartbeatConfigError derives CanEqual

object HeartbeatConfigError:
  final class NonPositiveMaxMissed private (val input: Int) extends HeartbeatConfigError:
    override def equals(other: Any): Boolean = other match
      case that: NonPositiveMaxMissed => this.input == that.input
      case _ => false
    override def hashCode(): Int = input
    override def toString: String = s"NonPositiveMaxMissed($input)"

  object NonPositiveMaxMissed:
    def unapply(error: NonPositiveMaxMissed): Some[Int] = Some(error.input)
    private[actors] def reject(input: Int): Option[NonPositiveMaxMissed] =
      if input < 1 then Some(new NonPositiveMaxMissed(input))
      else None

/** Zero-allocation positive consecutive missed-probe threshold (`>= 1`, saturating at
  * `Int.MaxValue`).
  */
opaque type MissedProbeLimit = Int

object MissedProbeLimit:
  val one: MissedProbeLimit = 1

  given CanEqual[MissedProbeLimit, MissedProbeLimit] = CanEqual.derived
  given Ordering[MissedProbeLimit] = Ordering.Int

  def of(value: Int): Result[HeartbeatConfigError, MissedProbeLimit] =
    HeartbeatConfigError.NonPositiveMaxMissed.reject(value) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(value)

  extension (limit: MissedProbeLimit)
    def value: Int = limit
    def next: MissedProbeLimit = if limit == Int.MaxValue then Int.MaxValue else limit + 1

/** Checked opt-in liveness probe schedule for idle remote or long-lived worker sessions (`R623`).
  * Disabled by default in `WorkerSpec.default`.
  */
final class HeartbeatSpec private (
    val interval: TimeLimit,
    val maxMissed: MissedProbeLimit
) derives CanEqual:
  override def equals(other: Any): Boolean = other match
    case that: HeartbeatSpec =>
      this.interval == that.interval && this.maxMissed == that.maxMissed
    case _ => false

  override def hashCode(): Int = 31 * interval.hashCode + maxMissed.hashCode

  override def toString: String =
    s"HeartbeatSpec(interval=$interval, maxMissed=${maxMissed.value})"

object HeartbeatSpec:
  def of(interval: TimeLimit, maxMissed: MissedProbeLimit): HeartbeatSpec =
    new HeartbeatSpec(interval, maxMissed)

/** Zero-allocation monotonic clock reading in milliseconds used by worker supervisors and elastic
  * scaling calculations. Addition saturates at `Long.MaxValue` and duration differences are
  * overflow-safe across the entire `Long` range.
  */
opaque type WorkerTime = Long

object WorkerTime:
  given CanEqual[WorkerTime, WorkerTime] = CanEqual.derived
  given Ordering[WorkerTime] = Ordering.Long

  def ofMillis(millis: Long): WorkerTime = millis

  extension (t: WorkerTime)
    def toMillis: Long = t
    def plus(limit: TimeLimit): WorkerTime =
      val delta = limit.millis.toLong
      if t > Long.MaxValue - delta then Long.MaxValue else t + delta
    def isAtOrAfter(other: WorkerTime): Boolean = t >= other
    def remainingUntil(target: WorkerTime): Duration =
      if target <= t then Duration.Zero
      else
        val diff = BigInt(target) - BigInt(t)
        val clamped = if diff > BigInt(Long.MaxValue) then Long.MaxValue else diff.toLong
        clamped.millis
end WorkerTime

/** Portable unsigned 64-bit SplitMix64 rendezvous scoring and ranking. Produces bit-for-bit
  * identical results across JVM, Scala.js, and Scala Native (and matches `moonrockz/moon-lander`).
  */
object Rendezvous:
  def score(hash: KeyHash, slot: SlotId): RendezvousScore =
    val mixed = hash.bits ^ ((slot.value.toLong + 1L) * 0x9e3779b97f4a7c15L)
    val x1 = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L
    val x2 = (x1 ^ (x1 >>> 27)) * 0x94d049bb133111ebL
    RendezvousScore.fromBits(x2 ^ (x2 >>> 31))

  def outranks(
      candidateScore: RendezvousScore,
      candidate: SlotId,
      bestScore: RendezvousScore,
      owner: SlotId
  ): Boolean =
    candidateScore.outranks(bestScore) ||
      (candidateScore == bestScore && candidate.value < owner.value)

  def candidateWins(hash: KeyHash, candidate: SlotId, owner: SlotId): Boolean =
    outranks(score(hash, candidate), candidate, score(hash, owner), owner)
end Rendezvous

/** Non-empty, duplicate-free snapshot of active logical slots. */
final class Membership private (val slots: Vector[SlotId]) derives CanEqual:
  /** Select the slot with the highest unsigned 64-bit rendezvous score (lowest `SlotId` on tie). */
  def select(hash: KeyHash): SlotId =
    @tailrec
    def loop(index: Int, bestSlot: SlotId, bestScore: RendezvousScore): SlotId =
      if index >= slots.length then bestSlot
      else
        val candidate = slots(index)
        val candidateScore = Rendezvous.score(hash, candidate)
        if Rendezvous.outranks(candidateScore, candidate, bestScore, bestSlot) then
          loop(index + 1, candidate, candidateScore)
        else loop(index + 1, bestSlot, bestScore)
    val first = slots(0)
    loop(1, first, Rendezvous.score(hash, first))

  override def equals(other: Any): Boolean = other match
    case that: Membership => this.slots == that.slots
    case _ => false

  override def hashCode(): Int = slots.hashCode

  override def toString: String = s"Membership(${slots.map(_.value).mkString(", ")})"
end Membership

object Membership:
  def of(slots: Seq[SlotId]): Result[ElasticPolicyError, Membership] =
    val vec = slots.toVector
    if vec.isEmpty then Result.fail(ElasticPolicyError.EmptyMembership)
    else
      @tailrec
      def check(index: Int, seen: Long): Option[SlotId] =
        if index >= vec.length then None
        else
          val slot = vec(index)
          val bit = 1L << slot.value
          if (seen & bit) != 0L then Some(slot)
          else check(index + 1, seen | bit)
      check(0, 0L) match
        case Some(dup) => Result.fail(ElasticPolicyError.DuplicateSlot.create(dup))
        case None => Result.succeed(new Membership(vec))
  end of

  /** Construct a single-slot `Membership` without allocation or failure. */
  def singleton(slot: SlotId): Membership = new Membership(Vector(slot))

  /** Construct a checked non-empty deduplicated `Membership` from a non-empty slot sequence. */
  private[actors] def fromNonEmpty(head: SlotId, tail: Vector[SlotId]): Membership =
    val builder = Vector.newBuilder[SlotId]
    var seen = 1L << head.value
    builder += head
    tail.foreach { slot =>
      val bit = 1L << slot.value
      if (seen & bit) == 0L then
        seen |= bit
        builder += slot
    }
    new Membership(builder.result())
end Membership

/** Direction of an elastic membership change (`J215-C11`). */
private[actors] enum ResizeDirection derives CanEqual:
  case Grow, Retire

/** Checked elastic bounds and timing thresholds controlling membership changes. */
final class ElasticPolicy private (
    val minimum: PoolSize,
    val maximum: PoolSize,
    val threshold: TimeLimit,
    val cooldown: TimeLimit,
    val idle: TimeLimit
) derives CanEqual:
  private[actors] def nextChange(
      since: WorkerTime,
      resizedAt: Option[WorkerTime],
      direction: ResizeDirection
  ): WorkerTime =
    val delay = direction match
      case ResizeDirection.Grow => threshold
      case ResizeDirection.Retire => idle
    val due = since.plus(delay)
    resizedAt match
      case None => due
      case Some(last) =>
        val cooled = last.plus(cooldown)
        if cooled.isAtOrAfter(due) then cooled else due

  private[actors] def canGrow(
      activeMembers: PoolSize,
      now: WorkerTime,
      waitingSince: WorkerTime,
      resizedAt: Option[WorkerTime]
  ): Boolean =
    activeMembers.value < maximum.value &&
      now.isAtOrAfter(nextChange(waitingSince, resizedAt, ResizeDirection.Grow))

  private[actors] def canRetire(
      activeMembers: PoolSize,
      now: WorkerTime,
      idleSince: WorkerTime,
      resizedAt: Option[WorkerTime]
  ): Boolean =
    activeMembers.value > minimum.value &&
      now.isAtOrAfter(nextChange(idleSince, resizedAt, ResizeDirection.Retire))

  /** Growth can separate two keys on `owner` only when `candidate` wins strictly one of them. */
  private[actors] def separates(
      candidate: SlotId,
      owner: SlotId,
      waitingHash: KeyHash,
      otherHash: KeyHash
  ): Boolean =
    minimum != maximum &&
      Rendezvous.candidateWins(waitingHash, candidate, owner) !=
      Rendezvous.candidateWins(otherHash, candidate, owner)

  override def equals(other: Any): Boolean = other match
    case that: ElasticPolicy =>
      this.minimum == that.minimum &&
      this.maximum == that.maximum &&
      this.threshold == that.threshold &&
      this.cooldown == that.cooldown &&
      this.idle == that.idle
    case _ => false

  override def hashCode(): Int =
    ((((minimum.hashCode * 31 + maximum.hashCode) * 31 + threshold.hashCode) * 31 + cooldown.hashCode) * 31) +
      idle.hashCode

  override def toString: String =
    s"ElasticPolicy(min=${minimum.value}, max=${maximum.value}, threshold=$threshold, cooldown=$cooldown, idle=$idle)"
end ElasticPolicy

object ElasticPolicy:
  def of(
      minimum: PoolSize,
      maximum: PoolSize,
      threshold: TimeLimit,
      cooldown: TimeLimit,
      idle: TimeLimit
  ): Result[ElasticPolicyError, ElasticPolicy] =
    ElasticPolicyError.InvertedBounds.reject(minimum, maximum) match
      case Some(err) => Result.fail(err)
      case None => Result.succeed(new ElasticPolicy(minimum, maximum, threshold, cooldown, idle))

/** Fixed capacity or membership that changes within checked elastic bounds. */
enum PoolSizing derives CanEqual:
  case Fixed(size: PoolSize)
  case Elastic(policy: ElasticPolicy)

  def minimum: PoolSize = this match
    case Fixed(size) => size
    case Elastic(policy) => policy.minimum

  def maximum: PoolSize = this match
    case Fixed(size) => size
    case Elastic(policy) => policy.maximum

/** Dispatch strategy for a managed pool. For `Keyed`, equal keys (`sameKey(a, b)`) must yield
  * identical `KeyHash` values; distinct keys may collide on `KeyHash` and are disambiguated by
  * `sameKey`.
  */
enum DispatchPolicy[-Q]:
  case FirstAvailable
  case Keyed(hash: Q => KeyHash, sameKey: (Q, Q) => Boolean)

/** OTP-style restart policy for one supervised worker slot. */
enum RestartPolicy derives CanEqual:
  case Permanent
  case Transient
  case Temporary

/** Sliding-window restart budget with a checked non-empty backoff schedule. */
final class RestartBudget private (
    val maxRestarts: RestartCount,
    val window: TimeLimit,
    val backoff: Vector[TimeLimit]
) derives CanEqual:
  /** Backoff duration for failure number `failureCount` (`>= 1`), clamped to the last step. */
  def backoffFor(failureCount: RestartCount): TimeLimit =
    val idx = math.min(failureCount.value - 1, backoff.length - 1)
    backoff(idx)

  override def equals(other: Any): Boolean = other match
    case that: RestartBudget =>
      this.maxRestarts == that.maxRestarts &&
      this.window == that.window &&
      this.backoff == that.backoff
    case _ => false

  override def hashCode(): Int =
    (maxRestarts.hashCode * 31 + window.hashCode) * 31 + backoff.hashCode

  override def toString: String =
    s"RestartBudget(maxRestarts=${maxRestarts.value}, window=$window, backoff=$backoff)"
end RestartBudget

object RestartBudget:
  private def mustLimit(ms: Int): TimeLimit =
    TimeLimit.ofMillis(ms).getOrElse(sys.error(s"invalid default limit $ms"))

  val default: RestartBudget = new RestartBudget(
    maxRestarts = RestartCount.positive(5),
    window = mustLimit(60_000),
    backoff = Vector(mustLimit(100), mustLimit(500), mustLimit(2_000))
  )

  def of(
      maxRestarts: RestartCount,
      window: TimeLimit,
      backoff: Seq[TimeLimit]
  ): Result[WorkerConfigError, RestartBudget] =
    val steps = backoff.toVector
    if steps.isEmpty then Result.fail(WorkerConfigError.EmptyBackoffSchedule)
    else Result.succeed(new RestartBudget(maxRestarts, window, steps))
end RestartBudget

/** Immutable supervision specification for one managed worker slot. Constructed via `WorkerSpec.of`
  * and modified via `with*` builders so extensions remain source-compatible.
  */
final class WorkerSpec private (
    val restartPolicy: RestartPolicy,
    val restartBudget: RestartBudget,
    val callTimeout: TimeLimit,
    val idleTimeout: TimeLimit,
    val stopGrace: TimeLimit,
    val heartbeat: Option[HeartbeatSpec]
) derives CanEqual:
  def withRestartPolicy(policy: RestartPolicy): WorkerSpec =
    new WorkerSpec(policy, restartBudget, callTimeout, idleTimeout, stopGrace, heartbeat)

  def withRestartBudget(budget: RestartBudget): WorkerSpec =
    new WorkerSpec(restartPolicy, budget, callTimeout, idleTimeout, stopGrace, heartbeat)

  def withCallTimeout(limit: TimeLimit): WorkerSpec =
    new WorkerSpec(restartPolicy, restartBudget, limit, idleTimeout, stopGrace, heartbeat)

  def withIdleTimeout(limit: TimeLimit): WorkerSpec =
    new WorkerSpec(restartPolicy, restartBudget, callTimeout, limit, stopGrace, heartbeat)

  def withStopGrace(limit: TimeLimit): WorkerSpec =
    new WorkerSpec(restartPolicy, restartBudget, callTimeout, idleTimeout, limit, heartbeat)

  def withHeartbeat(spec: HeartbeatSpec): WorkerSpec =
    new WorkerSpec(restartPolicy, restartBudget, callTimeout, idleTimeout, stopGrace, Some(spec))

  def withoutHeartbeat: WorkerSpec =
    new WorkerSpec(restartPolicy, restartBudget, callTimeout, idleTimeout, stopGrace, None)

  override def equals(other: Any): Boolean = other match
    case that: WorkerSpec =>
      this.restartPolicy == that.restartPolicy &&
      this.restartBudget == that.restartBudget &&
      this.callTimeout == that.callTimeout &&
      this.idleTimeout == that.idleTimeout &&
      this.stopGrace == that.stopGrace &&
      this.heartbeat == that.heartbeat
    case _ => false

  override def hashCode(): Int =
    (((((restartPolicy.hashCode * 31 + restartBudget.hashCode) * 31 + callTimeout.hashCode) * 31 + idleTimeout.hashCode) * 31) +
      stopGrace.hashCode) * 31 + heartbeat.hashCode

  override def toString: String =
    s"WorkerSpec(policy=$restartPolicy, budget=$restartBudget, callTimeout=$callTimeout, idleTimeout=$idleTimeout, stopGrace=$stopGrace, heartbeat=$heartbeat)"
end WorkerSpec

object WorkerSpec:
  private def mustSeconds(s: Int): TimeLimit =
    TimeLimit.ofSeconds(s).getOrElse(sys.error(s"invalid default seconds $s"))

  val default: WorkerSpec = new WorkerSpec(
    restartPolicy = RestartPolicy.Transient,
    restartBudget = RestartBudget.default,
    callTimeout = mustSeconds(60),
    idleTimeout = mustSeconds(300),
    stopGrace = mustSeconds(2),
    heartbeat = None
  )

  def of(
      restartPolicy: RestartPolicy = default.restartPolicy,
      restartBudget: RestartBudget = default.restartBudget,
      callTimeout: TimeLimit = default.callTimeout,
      idleTimeout: TimeLimit = default.idleTimeout,
      stopGrace: TimeLimit = default.stopGrace
  ): WorkerSpec =
    new WorkerSpec(restartPolicy, restartBudget, callTimeout, idleTimeout, stopGrace, None)
end WorkerSpec

/** Phase in which an absolute caller deadline expired. */
enum ExpiryPhase derives CanEqual:
  case Admission, Queued, Execution

/** Typed failures raised by `ManagedPool.call`. */
enum ManagedPoolError derives CanEqual:
  case RestartBudgetExhausted
  case Stopping
  case Overloaded
  case Expired(phase: ExpiryPhase)
  case TimedOut(limit: TimeLimit)
  case Cancelled
  case Failed(cause: Throwable)

/** Optional slot-level diagnostic events emitted by a managed pool. */
enum WorkerEvent derives CanEqual:
  case Dispatched(slot: SlotId, queueWait: Duration)
  case UnexpectedExit(slot: SlotId, reason: String)

/** Reason for a `PoolMetrics` observation. */
enum PoolEvent derives CanEqual:
  case Snapshot
  case Submitted
  case Dispatched(slot: SlotId)
  case Completed(slot: SlotId, elapsed: Duration)
  case DeadlineExpired(phase: ExpiryPhase)
  case Rejected
  case Grew(slot: SlotId)
  case Removed(slot: SlotId)
  case StartupFailed(slot: SlotId)
  case Handoff
  case Stop

/** Point-in-time pool metrics snapshot. No request key or payload leaves the pool. */
final class PoolMetrics private[actors] (
    val slots: ActorCount,
    val live: ActorCount,
    val ready: ActorCount,
    val pending: ActorCount,
    val waiting: ActorCount,
    val revision: MembershipRevision,
    val reason: PoolEvent
) derives CanEqual:
  override def equals(other: Any): Boolean = other match
    case that: PoolMetrics =>
      this.slots == that.slots &&
      this.live == that.live &&
      this.ready == that.ready &&
      this.pending == that.pending &&
      this.waiting == that.waiting &&
      this.revision == that.revision &&
      this.reason == that.reason
    case _ => false

  override def hashCode(): Int =
    ((((((slots.hashCode * 31 + live.hashCode) * 31 + ready.hashCode) * 31 + pending.hashCode) * 31 + waiting.hashCode) * 31 + revision.hashCode) * 31) +
      reason.hashCode

  override def toString: String =
    s"PoolMetrics(slots=${slots.value}, live=${live.value}, ready=${ready.value}, pending=${pending.value}, waiting=${waiting.value}, rev=${revision.value}, reason=$reason)"
end PoolMetrics
