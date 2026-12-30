package moonrockz.lander.actors.tck

import kyo.*
import kyo.test.*
import moonrockz.lander.actors.*
import moonrockz.lander.core.TimeLimit
import moonrockz.lander.testkit.must

/** Public conformance cases for implementations that support the J2.3 extensions. */
abstract class ActorPlatformContract
    extends Test[Async]
    with CoordinationCases
    with CoordinationParityCases
    with ObservationCases
    with RuntimeEventCases
    with UndeliveredCases
    with EventPayloadCases
    with SchedulingCases
    with ScheduleParityCases
    with ClockCases
    with SchedulingBoundaryCases
    with KeyedCases
    with WorkerCases
    with AvailableCases:
  def platform: ActorPlatform

  private[tck] def check(body: Unit < (Async & Scope & Abort[Any]))(using
      AssertScope
  ): Unit < Async =
    Scope.run(Abort.run[Any](body)).map(_.foldError(identity, e => fail(e.toString)))

  private[tck] def gate = Fiber.Promise.init[Unit, Any]
  private[tck] def capacity(n: Int) = must(MailboxCapacity.of(n))
  private[tck] def size(n: Int) = must(PoolSize.of(n))
  private[tck] def ms(n: Int) = must(TimeLimit.ofMillis(n))
  private[tck] def two = must(FanOutLimit.of(2))
  private[tck] def await(condition: => Boolean < Sync): Unit < Async =
    condition.map {
      case true => ()
      case false => Fiber.use(Async.defer(()))(_.get).andThen(await(condition))
    }
end ActorPlatformContract
