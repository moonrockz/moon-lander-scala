package moonrockz.lander.hosting

import kyo.*
import kyo.test.*
import moonrockz.lander.core.AppName
import moonrockz.lander.testkit.must
import scala.scalanative.meta.LinktimeInfo
import scala.scalanative.unsafe.{blocking, extern, name, CInt}

/** The functions of `moonrockz_lander_signals_test.c`. A kind has its number of the C source. */
@extern
object SignalTestGlue:
  @name("moonrockz_lander_signals_test_send")
  def send(kind: CInt): Unit = extern
  @name("moonrockz_lander_signals_test_default")
  def default(kind: CInt): CInt = extern
  @blocking
  @name("moonrockz_lander_signals_test_one")
  def one(kind: CInt): CInt = extern
  @blocking
  @name("moonrockz_lander_signals_test_two")
  def two(first: CInt, second: CInt): CInt = extern
  @name("moonrockz_lander_signals_test_late")
  def late(): CInt = extern
  @name("moonrockz_lander_signals_test_others")
  def others(): CInt = extern
end SignalTestGlue

class ProcessSignalsTest extends Test[Async]:
  // The signals of a process have one owner, so the leaves cannot run at the same time.
  override def config: RunConfig = super.config.sequential

  private val numbers = (1 to 3).toList.map(n => n -> ProcessSignals.kind(n))
  private def defaults = (1 to 3).forall(SignalTestGlue.default(_) == 1)

  "R364 a number of the C source becomes its kind, and any other is no signal" in {
    assert(numbers.flatMap(_._2) == SignalKind.values.toList)
    assert(List(0, 4, -1).forall(ProcessSignals.kind(_).isEmpty))
  }

  "R364 a signal of the process stops the run, and the actions from before come back" in {
    val app = must(AppName.parse("child"))
    Kyo.foreachDiscard(numbers) { (number, kind) =>
      for
        trace <- AtomicRef.init(Vector.empty[String])
        note = (s: String) => trace.updateAndGet(_ :+ s).unit
        service = (id: String) =>
          Service[Unit](
            must(ServiceName.parse(id)),
            Map(
              Phase.Stopping -> (ctx => ctx.reason.map(r => note(s"$id.stopping ${r.orNull}"))),
              Phase.Stop -> (_ => note(s"$id.stop"))
            )
          )
        plan = ServicePlan
          .empty[Unit]
          .add(service("a"))
          .flatMap(_.add(service("b")))
          .getOrElse(sys.error("services"))
        result <- plan
          .enclosing()
          .run(app, (), SignalSource.Installed(ProcessSignals.platform))(_ => ()) { _ =>
            Sync.defer(SignalTestGlue.send(number)).andThen(Fiber.never.map(_.get))
          }
        seen <- trace.get
      yield
        val reason = StopReason.Signal(kind.get)
        assert(result.outcome.reason == reason && result.selected.value == 0)
        assert(seen == Vector(s"b.stopping $reason", s"a.stopping $reason", "b.stop", "a.stop"))
        assert(defaults)
    }
  }

  "R364 a command that only polls sees the signal" in {
    val app = must(AppName.parse("child"))
    Kyo.foreachDiscard(numbers) { (number, kind) =>
      ServicePlan
        .empty[Unit]
        .enclosing()
        .run(app, (), SignalSource.Installed(ProcessSignals.platform))(_ => ()) { ctx =>
          Sync.defer {
            SignalTestGlue.send(number)
            while !ctx.stopRequestedNow() do ()
          }
        }
        .map { result =>
          assert(result.outcome.reason == StopReason.Signal(kind.get))
          assert(result.selected.value == 0)
        }
    }
  }

  "R364 the signals have one owner, and a later run can take them" in
    Scope
      .run {
        for
          first <- ProcessSignals.platform.install(_ => ())
          second <- Scope.run(ProcessSignals.platform.install(_ => ()))
          held <- Sync.defer(!defaults)
        yield (first, second, held)
      }
      .map(pair => assert(pair == (true, false, true) && defaults))
      .andThen(Scope.run(ProcessSignals.platform.install(_ => ())))
      .map(again => assert(again && defaults))

  "R364 a real signal of each kind reaches the lease of its process" in {
    for (number, _) <- numbers do assert(SignalTestGlue.one(number) == 10 + number)
  }

  "R364 Existing default signal policy: a second signal ends the process with its own code" in {
    // Windows gives a process no other event after the close of its console.
    val firsts =
      numbers.filterNot((_, kind) => LinktimeInfo.isWindows && kind.contains(SignalKind.Terminate))
    for
      (first, _) <- firsts
      (second, kind) <- numbers
    do assert(SignalTestGlue.two(first, second) == kind.get.haltStatus, s"$first then $second")
  }

  "R364 a hangup on POSIX, and a logoff or a shutdown on Windows, keeps its action" in
    assert(SignalTestGlue.others() == 1)

  "R364 a handler of an earlier run does nothing to the next one" in
    assert(SignalTestGlue.late() == 0)
end ProcessSignalsTest
