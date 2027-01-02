package moonrockz.lander.hosting.tck

import kyo.{ExitCode as _, *}
import kyo.test.*
import kyo.test.prop.*
import moonrockz.lander.hosting.*
import scala.util.Random

/** An independent model says what a run does for each choice of hooks, failures and requests. It is
  * the model of the pinned law "requests from any step preserve cleanup and single-use reply
  * effects".
  */
class ServiceParityLaws extends PropertyTest[Async]:
  import ServiceParityLaws.*
  import Steps.*

  "R649 R653 requests and failures at any step preserve the cleanup, the reason and the code" -
    forAll(Gen.int) { seed =>
      val input = Input.of(new Random(seed))
      val expected = model(input)
      for
        index <- AtomicInt.init
        reply = (step: String) =>
          (ctx: RunContext[Trace]) =>
            index.getAndIncrement.map { i =>
              val request: Work =
                if i >= input.target then ctx.control.requestStop(Some(code(input.code))) else ()
              request.andThen {
                if input.fails(i, step) then fails(i.toString)(ctx)
                else if input.leaves(i, step) then ctx.check
                else ()
              }
            }
        replies = { case step => reply(step) }: Replies
        result <- Steps.run(plan(masked(input.masks)(replies)), replies)
      yield
        val (outcome, steps) = result
        val failures = outcome.faults.map {
          case Fault.Hook(_, _, Some(text)) => text.value.toInt
          case Fault.Command(Some(text)) => text.value.toInt
          case other => throw new AssertionError(other.toString)
        }
        assert(steps == expected.steps, input.toString)
        assert(failures == expected.failures, input.toString)
        assert(outcome.reason.productPrefix == expected.reason, input.toString)
        val requested = Option.when(input.target < steps.size)(input.code)
        assert(outcome.application.map(_.value) == requested, input.toString)
        assert(
          outcome.status == (if failures.isEmpty then requested.getOrElse(0) else 1),
          input.toString
        )
      end for
    }
end ServiceParityLaws

object ServiceParityLaws:
  /** @param target
    *   the first step that asks for a stop. Each later step asks again.
    * @param failures
    *   the bit `i` says that the step `i` fails
    * @param checks
    *   a step that asks for a stop then ends with the check
    */
  final private case class Input(
      masks: Vector[Int],
      target: Int,
      code: Int,
      failures: Int,
      checks: Boolean
  ):
    private def requests(step: Int) = step >= target

    /** An event has no failure here. A command that asks for a stop is interrupted, so it fails
      * only if it did not ask.
      */
    def fails(step: Int, name: String): Boolean =
      (failures >> (step % 32) & 1) == 1 && !name.startsWith("event.") &&
        !(name == "command" && requests(step))
    def leaves(step: Int, name: String): Boolean =
      checks && requests(step) && !fails(step, name) && !name.startsWith("event.")
    def requestsAt(step: Int): Boolean = requests(step)
  end Input

  private object Input:
    def of(random: Random): Input =
      val masks = Vector.fill(random.nextInt(5))(random.nextInt(64))
      Input(
        masks,
        random.nextInt(masks.size * 6 + 4),
        random.nextInt(256),
        // Most steps have to succeed, or few runs come to the command.
        random.nextInt() & random.nextInt() & random.nextInt(),
        random.nextBoolean()
      )

  final private case class Expected(steps: Vector[String], failures: Vector[Int], reason: String)

  private def model(input: Input): Expected =
    var steps = Vector.empty[String]
    var failures = Vector.empty[Int]
    var reason = Option.empty[String]

    /** Add a step, and say if the next step of the start can follow, and if this one succeeded. */
    def emit(name: String, failed: String): (Boolean, Boolean) =
      val i = steps.size
      steps :+= name
      val request = input.requestsAt(i)
      val failure = input.fails(i, name)
      if failure then failures :+= i
      if reason.isEmpty then
        reason =
          if request then Some("Requested")
          else if failure then Some(failed)
          else if name == "command" then Some("Completed")
          else None
      (!request && !failure, !failure && !input.leaves(i, name))

    def has(mask: Int, phase: Phase) = (mask >> phase.ordinal & 1) == 1
    var started = Set.empty[Int]
    var going = true
    for phase <- List(Phase.Starting, Phase.Start, Phase.Started); i <- input.masks.indices
    do
      if going then
        val mask = input.masks(i)
        val (next, good) =
          if has(mask, phase) then emit(s"s$i.$phase", "StartFailed") else (true, true)
        val marks = phase == Phase.Start && has(mask, Phase.Start) ||
          phase == Phase.Starting && !has(mask, Phase.Start)
        if good && marks then started += i
        going = next
    if going then going = emit("event.Started", "none")._1
    if going then
      val _ = emit("command", "Failed")
    val _ = emit("event.Stopping", "none")
    for
      phase <- List(Phase.Stopping, Phase.Stop, Phase.Stopped)
      i <- input.masks.indices.reverse
      if started(i) && has(input.masks(i), phase)
    do
      val _ = emit(s"s$i.$phase", "none")
    val _ = emit("event.Stopped", "none")
    Expected(steps, failures, reason.getOrElse("none"))
  end model
end ServiceParityLaws
