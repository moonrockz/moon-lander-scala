package moonrockz.lander.eventing

import kyo.Result
import moonrockz.lander.core.TimeLimit

enum PolicyError:
  case InvalidAttempt(value: Int)
  case InvalidLimit(value: Int)
  case InvalidMultiplier(value: Int)
  case InvertedBounds(initial: TimeLimit, maximum: TimeLimit)

opaque type AttemptCount = Int
object AttemptCount:
  val first: AttemptCount = 1
  def of(n: Int): Result[PolicyError, AttemptCount] =
    if n > 0 then Result.succeed(n) else Result.fail(PolicyError.InvalidAttempt(n))
  extension (n: AttemptCount)
    def value: Int = n
    def next: AttemptCount = if n == Int.MaxValue then n else n + 1

opaque type FailureLimit = Int
object FailureLimit:
  def of(n: Int): Result[PolicyError, FailureLimit] =
    if n > 0 then Result.succeed(n) else Result.fail(PolicyError.InvalidLimit(n))
  extension (n: FailureLimit) def value: Int = n

final class BackoffPolicy private (initial: TimeLimit, maximum: TimeLimit, multiplier: Int):
  def delay(attempt: AttemptCount): TimeLimit =
    // Both operands fit in positive Ints. For factors >= 2 the loop saturates in at most 31 steps.
    @scala.annotation.tailrec
    def grow(ms: Long, remaining: Int): TimeLimit =
      if ms >= maximum.millis then maximum
      else if remaining == 0 || multiplier == 1 then TimeLimit.ofMillis(ms).getOrElse(maximum)
      else grow(ms * multiplier, remaining - 1)
    grow(initial.millis, attempt.value - 1)
object BackoffPolicy:
  def fixed(delay: TimeLimit): BackoffPolicy = new BackoffPolicy(delay, delay, 1)

  /** 100 ms after the first failure, then twice as long each time, and at most 30 s. */
  val default: BackoffPolicy =
    def ms(n: Int) = TimeLimit.ofMillis(n).getOrElse(sys.error("invalid default delay"))
    new BackoffPolicy(ms(100), ms(30_000), 2)

  def of(
      initial: TimeLimit,
      maximum: TimeLimit,
      multiplier: Int
  ): Result[PolicyError, BackoffPolicy] =
    if maximum.millis < initial.millis then
      Result.fail(PolicyError.InvertedBounds(initial, maximum))
    else if multiplier < 1 then Result.fail(PolicyError.InvalidMultiplier(multiplier))
    else Result.succeed(new BackoffPolicy(initial, maximum, multiplier))
end BackoffPolicy

enum Recovery:
  case Retry(delay: TimeLimit)
  case Stop

enum FailurePolicy:
  case RetryForever(backoff: BackoffPolicy)
  case StopAfter(limit: FailureLimit, backoff: BackoffPolicy)
  def decide(attempt: AttemptCount): Recovery = this match
    case StopAfter(limit, _) if attempt.value >= limit.value => Recovery.Stop
    case StopAfter(_, backoff) => Recovery.Retry(backoff.delay(attempt))
    case RetryForever(backoff) => Recovery.Retry(backoff.delay(attempt))
