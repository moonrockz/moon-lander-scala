package moonrockz.lander.hosting.tck

import kyo.{ExitCode as _, *}
import moonrockz.lander.core.{AppName, TimeLimit}
import moonrockz.lander.hosting.*
import moonrockz.lander.testkit.must

/** Runs services whose steps write their names, such as `0.Start`, `command` and `event.Stopping`.
  * A test says what one step does more than that.
  */
private[tck] object Steps:
  type Trace = AtomicRef[Vector[String]]

  /** What the named steps do after they wrote their name. */
  type Replies = PartialFunction[String, Hook[Trace]]

  val app: AppName = must(AppName.parse("test"))
  def code(n: Int): ExitCode = must(ExitCode.from(n))
  def named(text: String): ServiceName = must(ServiceName.parse(text))
  def millis(count: Long): TimeLimit = must(TimeLimit.ofMillis(count))

  def failure(text: String): HostedCommandError =
    HostedCommandError.Failed(Some(PublicText(text)))
  def fails(text: String): Hook[Trace] = _ => Abort.fail(failure(text))
  def asks(code: Option[ExitCode]): Hook[Trace] = _.control.requestStop(code)

  def note(trace: Trace, step: String): Unit < Sync = trace.updateAndGet(_ :+ step).unit

  /** A service with a hook for each phase, or for each of `phases`. */
  def service(id: String, phases: Iterable[Phase] = Phase.values)(
      replies: Replies = PartialFunction.empty
  ): Service[Trace] =
    Service(
      named(id),
      phases.iterator.map { phase =>
        val step = s"$id.$phase"
        val hook: Hook[Trace] =
          ctx => note(ctx.state, step).andThen(replies.applyOrElse(step, _ => quiet)(ctx))
        phase -> hook
      }.toMap
    )

  val quiet: Hook[Trace] = _ => ()

  /** The signals of a run that a hook or the command raises. */
  final class Raised private (receiver: Fiber.Promise[SignalKind => Unit < Sync, Any])
      extends Signals:
    def install(receive: SignalKind => Unit < Sync): Boolean < (Sync & Scope) =
      receiver.completeDiscard(Result.succeed(receive)).andThen(true)
    def raise(kind: SignalKind): Unit < Async = receiver.get.map(_(kind))
  object Raised:
    def init: Raised < Sync =
      Fiber.Promise.init[SignalKind => Unit < Sync, Any].map(new Raised(_))

  def plan(services: Seq[Service[Trace]]): ServicePlan[Trace] =
    services.foldLeft(ServicePlan.empty[Trace])((all, one) => must(all.add(one)))

  /** The services `0`, `1` and so on have the names `s0`, `s1`. A bit of a mask is a hook, in the
    * order of the phases, as in the pinned tests.
    */
  def masked(masks: Seq[Int])(replies: Replies): Seq[Service[Trace]] =
    // It asks for the handlers of the events before the first step, and no step tells of it.
    val events = Service[Trace](
      named("events"),
      Map(
        Phase.Starting -> (ctx =>
          Kyo.foreachDiscard(Lifetime.values.toList.filter(e => replies.isDefinedAt(s"event.$e")))(
            event => ctx.on(event)(Scope.run(replies(s"event.$event")(ctx)))
          )
        )
      )
    )
    events +: masks.zipWithIndex.map { (mask, i) =>
      service(s"s$i", Phase.values.filter(p => (mask >> p.ordinal & 1) == 1))(replies)
    }
  end masked

  /** Run `services`. A command with no reply only writes its name. */
  def run(
      runner: HostedRunner[Trace],
      replies: Replies = PartialFunction.empty,
      timeout: TimeLimit = Shutdown.default,
      signals: Signals = Signals.none
  ): (Outcome, Vector[String]) < Async =
    for
      trace <- AtomicRef.init(Vector.empty[String])
      outcome <- runner.run(app, trace, timeout = timeout, signals = signals)(event =>
        note(trace, s"event.${event.productPrefix}")
      )(ctx => note(trace, "command").andThen(replies.applyOrElse("command", _ => quiet)(ctx)))
      steps <- trace.get
    yield (outcome, steps)
end Steps
