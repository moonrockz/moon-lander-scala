package moonrockz.lander.eventing

import kyo.*
import kyo.test.*
import moonrockz.eventing.Timestamp
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

class PolicyTest extends Test[Async]:
  private def ms(n: Int) = must(TimeLimit.ofMillis(n))
  private def delays(policy: BackoffPolicy, attempts: Int*) =
    attempts.map(n => policy.delay(must(AttemptCount.of(n))).millis).toVector

  "@j217.observe R653 Valid epoch-millisecond reading" in {
    for
      zero <- EventClocks.epochMillis(0L).now
      later <- EventClocks.epochMillis(1_767_225_600_000L).now
    yield assert(zero == Timestamp.zero && later.epochMillis == 1_767_225_600_000L)
  }

  "@j217.observe R653 Negative clock reading" in
    Kyo.foreach(Vector(-1L, Long.MinValue))(n => EventClocks.epochMillis(n).now).map { read =>
      assert(read == Vector(Timestamp.zero, Timestamp.zero))
    }

  "@j217.observe R654 Attempt count boundaries" in {
    assert(AttemptCount.of(0) == Result.fail(PolicyError.InvalidAttempt(0)))
    assert(AttemptCount.of(-1) == Result.fail(PolicyError.InvalidAttempt(-1)))
    assert(AttemptCount.of(1) == Result.succeed(AttemptCount.first))
    assert(AttemptCount.first.value == 1)
  }

  "@j217.observe R654 Invalid backoff bounds" in {
    val refused = BackoffPolicy.of(ms(50), ms(49), 2)
    assert(refused.failure == Present(PolicyError.InvertedBounds(ms(50), ms(49))))
    assert(BackoffPolicy.of(ms(50), ms(50), 2).isSuccess)
  }

  "@j217.observe R654 Non-positive backoff multiplier" in {
    val refused = Vector(0, -1).map(BackoffPolicy.of(ms(1), ms(2), _).failure)
    assert(refused == Vector(0, -1).map(n => Present(PolicyError.InvalidMultiplier(n))))
  }

  "@j217.observe R654 Exponential saturation and overflow safety" in {
    val policy = must(BackoffPolicy.of(ms(100), ms(350), 2))
    assert(delays(policy, 1, 2, 3, 100) == Vector(100, 200, 350, 350))
    // The default of the source: 100 ms, factor 2, at most 30 s.
    assert(
      delays(BackoffPolicy.default, 1, 2, 3, 9, 10, 100) ==
        Vector(100, 200, 400, 25_600, 30_000, 30_000)
    )
  }

  "@j217.observe R654 Fixed backoff policy" in
    assert(delays(BackoffPolicy.fixed(ms(7)), 1, 2, Int.MaxValue) == Vector(7, 7, 7))

  "@j217.observe R655 Failure limit boundaries" in {
    assert(FailureLimit.of(0) == Result.fail(PolicyError.InvalidLimit(0)))
    assert(FailureLimit.of(-1) == Result.fail(PolicyError.InvalidLimit(-1)))
    assert(must(FailureLimit.of(1)).value == 1)
  }

  "@j217.observe R655 Stop after reaching failure limit" in {
    val backoff = must(BackoffPolicy.of(ms(10), ms(100), 3))
    val policy = FailurePolicy.StopAfter(must(FailureLimit.of(2)), backoff)
    val made = Vector(1, 2, 3).map(n => policy.decide(must(AttemptCount.of(n))))
    assert(made == Vector(Recovery.Retry(ms(10)), Recovery.Stop, Recovery.Stop))
  }

  "@j217.observe R655 Retry forever with backoff" in {
    val policy = FailurePolicy.RetryForever(must(BackoffPolicy.of(ms(10), ms(100), 3)))
    val made = Vector(1, 2, 3, Int.MaxValue).map(n => policy.decide(must(AttemptCount.of(n))))
    assert(made == Vector(10, 30, 90, 100).map(n => Recovery.Retry(ms(n))))
  }
end PolicyTest
