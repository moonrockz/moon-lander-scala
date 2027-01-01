package moonrockz.lander.logging

/** The operation of a destination that failed. */
enum SinkOperation(val text: String):
  /** Create the log directory. */
  case CreateDirectory extends SinkOperation("create directory")

  /** Take the ownership of a file set. */
  case AcquireOwnership extends SinkOperation("acquire ownership")

  /** List the log directory. */
  case ListDirectory extends SinkOperation("list directory")

  /** Plan the next file of a file set. */
  case PlanFile extends SinkOperation("plan file")

  /** Open a log file. */
  case OpenFile extends SinkOperation("open file")

  /** Write a record. */
  case Write extends SinkOperation("write")

  /** Close a log file. */
  case CloseFile extends SinkOperation("close file")

  /** Release the ownership of a file set after a normal close. */
  case ReleaseOwnership extends SinkOperation("release ownership")

  /** Delete an old file of the file set. */
  case DeleteOldFile extends SinkOperation("delete old file")

  /** Make the text of a record. A renderer of a program can fail. */
  case Render extends SinkOperation("render")

  /** Wait for the accepted records in a final drain. */
  case Drain extends SinkOperation("drain")
end SinkOperation

/** The destination of a failure or a count. */
enum SinkTarget derives CanEqual:
  /** A stream of the console. */
  case Console(stream: Stream)

  /** A file set.
    *
    * @param sink
    *   the sink name of the settings, for example `file.audit`
    * @param marker
    *   the path of the ownership marker, for people
    */
  case Files(sink: SinkName, marker: String)

  /** A destination of the program. */
  case Custom(sink: SinkName)

  /** The sink name. */
  def name: SinkName = this match
    case Console(_) => SinkName.console
    case Files(sink, _) => sink
    case Custom(sink) => sink

  /** The target for people, for example `stderr`, `files /logs/acme.log.lock` or `custom audit`. */
  def text: String = this match
    case Console(Stream.Stdout) => "stdout"
    case Console(Stream.Stderr) => "stderr"
    case Files(_, marker) => s"files $marker"
    case Custom(sink) => s"custom ${sink.value}"
end SinkTarget

/** One fault of a step of a destination.
  *
  * @param operation
  *   the operation that failed
  * @param subject
  *   the path or the file name that the operation used, if any
  * @param detail
  *   the text of the error
  */
final case class SinkFault(operation: SinkOperation, subject: Option[String], detail: String)

object SinkFault:
  /** The fault of `operation` that raised `error`. */
  def raised(operation: SinkOperation, error: Throwable): SinkFault =
    val text = Option(error.getMessage).filterNot(_.isBlank).getOrElse(error.toString)
    SinkFault(operation, None, text)

/** One fault with the destination that has it. */
final case class SinkFailure(target: SinkTarget, fault: SinkFault):
  def operation: SinkOperation = fault.operation

  /** Text for people, for example
    * `logging: write failed for files /logs/acme.log.lock (acme-20261027.log): disk full`. The
    * error text is as the platform or the program gave it, so it can have any character.
    */
  def message: String =
    val named = fault.subject.fold("")(text => s" ($text)")
    s"logging: ${operation.text} failed for ${target.text}$named: ${fault.detail}"

/** The accepted records that the filter of one destination took.
  *
  * @param confirmed
  *   the records that the destination wrote
  * @param lost
  *   the records that it did not write because it failed
  * @param unsettled
  *   the records without a result. In a report of an open session they wait for the writer. In the
  *   report of a close that timed out nobody knows whether they were written.
  */
final case class SinkCounts(confirmed: Long, lost: Long, unsettled: Long):
  private[logging] def taken: SinkCounts = copy(unsettled = unsettled + 1)
  private[logging] def wrote: SinkCounts =
    copy(confirmed = confirmed + 1, unsettled = unsettled - 1)
  private[logging] def failed: SinkCounts = copy(lost = lost + 1, unsettled = unsettled - 1)

/** The counts and the latest faults of one destination.
  *
  * @param failure
  *   the fault that stopped the destination, if any. It writes no more records after it.
  * @param warning
  *   the latest fault that did not stop the destination, if any: a retention step, the release of
  *   the ownership, or a fault after the one that stopped it
  */
final case class DestinationReport private[logging] (
    target: SinkTarget,
    counts: SinkCounts = SinkCounts(0, 0, 0),
    failure: Option[SinkFault] = None,
    warning: Option[SinkFault] = None
):
  /** This report after `fault` stopped the destination. The first such fault stays. */
  private[logging] def stopped(fault: SinkFault): DestinationReport =
    if failure.isEmpty then copy(failure = Some(fault)) else copy(warning = Some(fault))

/** What a session did when a report was made. */
enum SessionPhase derives CanEqual:
  /** It takes events. */
  case Open

  /** As `Open` or `Closing`, in the result of a `drain` that reached its time limit first. */
  case Overdue

  /** It takes no event any more and writes the ones that are left. */
  case Closing

  /** The writer handled each accepted record, and each destination is closed. */
  case Closed

  /** The final drain ended at its time limit. */
  case TimedOut
end SessionPhase

/** An immutable report of a session.
  *
  * @param accepted
  *   the events that the session took
  * @param full
  *   the events that it dropped because a queue limit was reached
  * @param oversized
  *   the events that it dropped because they were larger than the record limit
  * @param rejected
  *   the events that came after the close began
  * @param reentrant
  *   the events that a renderer, an error text or the observer of the session logged
  * @param destinations
  *   one report for each destination, in the order of `Session.open`
  */
final case class Delivery private[logging] (
    phase: SessionPhase,
    destinations: Vector[DestinationReport],
    accepted: Long = 0,
    full: Long = 0,
    oversized: Long = 0,
    rejected: Long = 0,
    reentrant: Long = 0
):
  /** The records that the destinations wrote, together. */
  def written: Long = destinations.iterator.map(_.counts.confirmed).sum

  /** The records that the destinations lost, together. */
  def lost: Long = destinations.iterator.map(_.counts.lost).sum

  /** The counts by sink name. Destinations with the same name are added. */
  def counts: Map[SinkName, SinkCounts] =
    destinations.groupMapReduce(_.target.name)(_.counts)((a, b) =>
      SinkCounts(a.confirmed + b.confirmed, a.lost + b.lost, a.unsettled + b.unsettled)
    )

  /** The failure of each destination that stopped. */
  def failures: Vector[SinkFailure] =
    destinations.flatMap(d => d.failure.map(SinkFailure(d.target, _)))

  /** The latest fault of each destination that did not stop it. */
  def warnings: Vector[SinkFailure] =
    destinations.flatMap(d => d.warning.map(SinkFailure(d.target, _)))

  /** True when a drain ended at its time limit. */
  def timedOut: Boolean = phase == SessionPhase.TimedOut || phase == SessionPhase.Overdue
  def totalDropped: Long = full + oversized + rejected + reentrant

  /** True when no destination stopped, no drain timed out and no limit dropped an event. A warning
    * does not count.
    */
  def successful: Boolean = failures.isEmpty && !timedOut && full == 0 && oversized == 0

  /** Text for people: each failure, then each warning, then a drain that timed out. */
  def messages: Vector[String] =
    (failures ++ warnings).map(_.message) ++ Option.when(timedOut)(
      "logging: the drain ended at its time limit before all accepted records were written"
    )
end Delivery
