package moonrockz.lander.logging

import kyo.{Stream as _, *}
import moonrockz.lander.testkit.{must, Waits}

/** A destination of a test. It keeps each record that it writes, with the text of it.
  *
  * The text is the time, the message and a line feed, as in the pinned `Recorder` of
  * `session_cases_wbtest.mbt`.
  */
final class Recorder private (
    val target: SinkTarget,
    gate: Fiber.Promise[Unit, Any],
    healthyWrites: Int,
    attempts: AtomicInt,
    kept: AtomicRef[Vector[(LogRecord, String)]],
    closes: AtomicInt
):
  /** The destination, with `rules` in place of the rules of the session, if it has some.
    *
    * @param onRender
    *   runs each time the session asks for the text of a record
    */
  def destination(
      rules: Option[FilterRules] = None,
      onRender: () => Unit = () => ()
  ): Destination =
    Destination(
      target,
      record =>
        onRender()
        s"${record.utc} ${record.event.message}\n"
      ,
      (record, text) =>
        attempts.incrementAndGet.map { attempt =>
          gate.get.andThen(
            if attempt > healthyWrites then
              Abort.fail(SinkFault(SinkOperation.Write, None, "disk full"))
            else kept.updateAndGet(_ :+ (record, text)).unit
          )
        },
      () => closes.incrementAndGet.unit,
      rules
    )

  /** Let the writes go on. */
  def release: Unit < Sync = gate.completeUnitDiscard

  /** Wait until the writer of the session is in a write of this destination. */
  def busy: Unit < Async = Waits.eventually(attempts.get)(_ > 0).unit

  def records: Vector[LogRecord] < Sync = kept.get.map(_.map(_._1))
  def texts: Vector[String] < Sync = kept.get.map(_.map(_._2))

  /** How many times the session tried a write. */
  def tried: Int < Sync = attempts.get

  /** How many times the session closed this destination. */
  def closed: Int < Sync = closes.get
end Recorder

object Recorder:
  private def init(target: SinkTarget, open: Boolean, healthyWrites: Int): Recorder < Sync =
    for
      gate <- Fiber.Promise.init[Unit, Any]
      _ <- if open then gate.completeUnitDiscard else Kyo.unit
      attempts <- AtomicInt.init
      kept <- AtomicRef.init(Vector.empty[(LogRecord, String)])
      closes <- AtomicInt.init
    yield new Recorder(target, gate, healthyWrites, attempts, kept, closes)

  def healthy(target: SinkTarget): Recorder < Sync = init(target, open = true, Int.MaxValue)

  /** Each write waits until `release`. A test must not fail before it calls that: the close of its
    * session waits for the write, and the clock of the test stands still.
    */
  def stalled(target: SinkTarget): Recorder < Sync = init(target, open = false, Int.MaxValue)

  /** Each write after the first `writes` ones fails with `disk full`. */
  def failingAfter(writes: Int, target: SinkTarget): Recorder < Sync =
    init(target, open = true, writes)

  val console: SinkTarget = SinkTarget.Console(Stream.Stderr)

  def custom(name: String): SinkTarget = SinkTarget.Custom(must(SinkName.parse(name)))

  /** The file set `acme` in `/logs`, as `files_target()` of the pinned tests. */
  val files: SinkTarget = FileWriterParityTest.target("acme.log")
end Recorder
