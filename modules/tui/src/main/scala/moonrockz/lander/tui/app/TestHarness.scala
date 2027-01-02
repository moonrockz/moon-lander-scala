package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** Non-negative simulated clock timestamp in milliseconds (`>= 0L`). */
opaque type VirtualMillis = Long

object VirtualMillis:
  val zero: VirtualMillis = 0L

  def parse(value: Long): Option[VirtualMillis] =
    Option.when(value >= 0L)(value)

  given Ordering[VirtualMillis] = Ordering.Long

  extension (ms: VirtualMillis)
    def value: Long = ms
    def plusSaturating(delta: DelayMillis): VirtualMillis =
      if Long.MaxValue - ms < delta.value then Long.MaxValue else ms + delta.value

/** Non-negative delay or advance delta in milliseconds (`>= 0L`). */
opaque type DelayMillis = Long

object DelayMillis:
  val zero: DelayMillis = 0L

  def parse(value: Long): Option[DelayMillis] =
    Option.when(value >= 0L)(value)

  given Ordering[DelayMillis] = Ordering.Long

  extension (ms: DelayMillis) def value: Long = ms

/** Strictly positive repeating timer interval in milliseconds (`>= 1L`). */
opaque type IntervalMillis = Long

object IntervalMillis:
  val one: IntervalMillis = 1L

  def parse(value: Long): Option[IntervalMillis] =
    Option.when(value >= 1L)(value)

  given Ordering[IntervalMillis] = Ordering.Long

  extension (ms: IntervalMillis)
    def value: Long = ms
    def toDelay: DelayMillis = DelayMillis.parse(ms).getOrElse(DelayMillis.zero)

/** Monotonic timer handle (`>= 1L`) used to cancel scheduled timers deterministically. */
opaque type TimerId = Long

object TimerId:
  def parse(value: Long): Option[TimerId] =
    Option.when(value >= 1L)(value)

  private[app] val first: TimerId = 1L

  given Ordering[TimerId] = Ordering.Long

  extension (id: TimerId)
    def value: Long = id
    private[app] def next: TimerId = if id < Long.MaxValue then id + 1L else id

/** Bounded firing budget (`1..100000`) preventing runaway repeating-timer loops during `advanceBy`.
  */
opaque type MaxFirings = Int

object MaxFirings:
  val min: Int = 1
  val max: Int = 100_000
  val default: MaxFirings = 10_000

  def parse(value: Int): Option[MaxFirings] =
    Option.when(value >= min && value <= max)(value)

  given Ordering[MaxFirings] = Ordering.Int

  extension (limit: MaxFirings) def value: Int = limit

/** Non-negative 0-based index of a `RecordedStep` inside `TestHarness.history`. */
opaque type StepIndex = Int

object StepIndex:
  val zero: StepIndex = 0

  def parse(value: Int): Option[StepIndex] =
    Option.when(value >= 0)(value)

  given Ordering[StepIndex] = Ordering.Int

  extension (idx: StepIndex) def value: Int = idx

/** Whether a scheduled virtual timer fires once or repeats every `interval`. */
enum TimerKind:
  case OneShot
  case Repeating(interval: IntervalMillis)

/** Whether `VirtualClock.advanceBy` fired every due timer or hit `MaxFirings`. */
enum AdvanceStatus:
  case Completed, Capped

/** Immutable entry queued inside a `VirtualClock`. */
final case class ScheduledTimer[+M](
    id: TimerId,
    dueAt: VirtualMillis,
    kind: TimerKind,
    message: M
)

/** Pure, immutable, deterministic virtual-time scheduler requiring zero wall-clock sleeps. */
final class VirtualClock[M] private (
    val now: VirtualMillis,
    val pending: Vector[ScheduledTimer[M]],
    private val nextId: TimerId
):
  private def insertSorted(
      queue: Vector[ScheduledTimer[M]],
      entry: ScheduledTimer[M]
  ): Vector[ScheduledTimer[M]] =
    var idx = 0
    while idx < queue.size &&
      (queue(idx).dueAt.value < entry.dueAt.value ||
        (queue(idx).dueAt.value == entry.dueAt.value && queue(idx).id.value < entry.id.value))
    do idx += 1
    (queue.take(idx) :+ entry) ++ queue.drop(idx)

  def nextDue: Option[VirtualMillis] = pending.headOption.map(_.dueAt)

  def scheduleOnce(delay: DelayMillis, message: M): (VirtualClock[M], TimerId) =
    val id = nextId
    val due = now.plusSaturating(delay)
    val entry = ScheduledTimer(id, due, TimerKind.OneShot, message)
    val next = new VirtualClock(now, insertSorted(pending, entry), id.next)
    (next, id)

  def scheduleEvery(interval: IntervalMillis, message: M): (VirtualClock[M], TimerId) =
    val id = nextId
    val due = now.plusSaturating(interval.toDelay)
    val entry = ScheduledTimer(id, due, TimerKind.Repeating(interval), message)
    val next = new VirtualClock(now, insertSorted(pending, entry), id.next)
    (next, id)

  def cancel(id: TimerId): VirtualClock[M] =
    val filtered = pending.filterNot(_.id == id)
    if filtered.size == pending.size then this
    else new VirtualClock(now, filtered, nextId)

  /** Advance virtual time by `delta` (saturating at `Long.MaxValue`), firing due timers in
    * `(dueAt, TimerId)` order up to `maxFirings`. Repeating timers stop re-enqueuing once
    * `Long.MaxValue - dueAt < interval` so no 0ms burst loop can occur at `Long.MaxValue`.
    */
  def advanceBy(
      delta: DelayMillis,
      maxFirings: MaxFirings = MaxFirings.default
  ): (VirtualClock[M], Vector[M], AdvanceStatus) =
    val target = now.plusSaturating(delta)
    var queue = pending
    var curNow = now
    val firedMsgs = Vector.newBuilder[M]
    var fired = 0
    while fired < maxFirings.value && queue.nonEmpty && queue.head.dueAt.value <= target.value do
      val head = queue.head
      queue = queue.tail
      curNow = head.dueAt
      firedMsgs += head.message
      fired += 1
      head.kind match
        case TimerKind.OneShot => ()
        case TimerKind.Repeating(interval) =>
          if Long.MaxValue - head.dueAt.value >= interval.value then
            val nextDue = head.dueAt.plusSaturating(interval.toDelay)
            queue = insertSorted(queue, head.copy(dueAt = nextDue))
    val capped = queue.nonEmpty && queue.head.dueAt.value <= target.value
    val status = if capped then AdvanceStatus.Capped else AdvanceStatus.Completed
    val endNow = if capped then curNow else target
    (new VirtualClock(endNow, queue, nextId), firedMsgs.result(), status)
  end advanceBy

  /** Jump straight to the earliest due timestamp and fire ALL timers sharing that exact timestamp
    * in ascending `TimerId` order.
    */
  def advanceToNext: (VirtualClock[M], Vector[M]) =
    pending.headOption match
      case None => (this, Vector.empty)
      case Some(first) =>
        val targetDue = first.dueAt
        var queue = pending
        val firedMsgs = Vector.newBuilder[M]
        val toRequeue = Vector.newBuilder[ScheduledTimer[M]]
        while queue.nonEmpty && queue.head.dueAt == targetDue do
          val head = queue.head
          queue = queue.tail
          firedMsgs += head.message
          head.kind match
            case TimerKind.OneShot => ()
            case TimerKind.Repeating(interval) =>
              if Long.MaxValue - head.dueAt.value >= interval.value then
                val nextDue = head.dueAt.plusSaturating(interval.toDelay)
                toRequeue += head.copy(dueAt = nextDue)
        toRequeue.result().foreach(entry => queue = insertSorted(queue, entry))
        (new VirtualClock(targetDue, queue, nextId), firedMsgs.result())
  end advanceToNext

  override def equals(other: Any): Boolean = other match
    case that: VirtualClock[?] =>
      now == that.now && pending == that.pending && nextId == that.nextId
    case _ => false

  override def hashCode(): Int = (now, pending, nextId).hashCode()

  override def toString: String =
    s"VirtualClock(now=${now.value}ms, pending=${pending.size})"
end VirtualClock

object VirtualClock:
  def zero[M]: VirtualClock[M] = new VirtualClock(VirtualMillis.zero, Vector.empty, TimerId.first)

/** Typed scripted input, resize, message, and virtual-time step executed by `TestHarness`. */
enum ScriptStep[+M]:
  case Press(key: Key)
  case Paste(raw: String)
  case Click(point: Point, button: MouseButton = MouseButton.Left)
  case MoveTo(point: Point)
  case Wheel(direction: WheelDirection, point: Point)
  case Drag(from: Point, to: Point, button: MouseButton = MouseButton.Left)
  case Resize(size: Viewport)
  case Send(message: M)
  case ScheduleOnce(delay: DelayMillis, message: M)
  case ScheduleEvery(interval: IntervalMillis, message: M)
  case CancelTimer(id: TimerId)
  case Advance(delta: DelayMillis, maxFirings: MaxFirings = MaxFirings.default)
  case TickNext

/** Per-step forensic record capturing rendered snapshot, incremental `CellDamage`, and audit. */
final case class RecordedStep[+M](
    index: StepIndex,
    step: ScriptStep[M],
    snapshot: Snapshot,
    damage: CellDamage,
    audit: AuditReport,
    advanceStatus: Option[AdvanceStatus] = None
)

/** Pure cross-compiled scripted session harness combining `TestApp`, `VirtualClock`, `FrameAudit`,
  * and resize-safe `CellDiff.Grid` equivalence verification.
  */
final class TestHarness[S, M] private (
    val app: TestApp[S, M],
    val clock: VirtualClock[M],
    val initialSnapshot: Snapshot,
    val history: Vector[RecordedStep[M]],
    val auditConfig: AuditConfig,
    val lastTimerId: Option[TimerId]
):
  def step(action: ScriptStep[M]): TestHarness[S, M] =
    val prevSnap = app.snapshot
    val (nextApp, nextClock, nextLastId, statusOpt) = action match
      case ScriptStep.Press(key) => (app.press(key), clock, lastTimerId, None)
      case ScriptStep.Paste(raw) => (app.paste(raw), clock, lastTimerId, None)
      case ScriptStep.Click(pt, btn) => (app.click(pt, btn), clock, lastTimerId, None)
      case ScriptStep.MoveTo(pt) => (app.moveTo(pt), clock, lastTimerId, None)
      case ScriptStep.Wheel(dir, pt) => (app.wheel(dir, pt), clock, lastTimerId, None)
      case ScriptStep.Drag(from, to, btn) => (app.drag(from, to, btn), clock, lastTimerId, None)
      case ScriptStep.Resize(size) => (app.resize(size), clock, lastTimerId, None)
      case ScriptStep.Send(msg) => (app.send(msg), clock, lastTimerId, None)
      case ScriptStep.ScheduleOnce(delay, msg) =>
        val (nc, tid) = clock.scheduleOnce(delay, msg)
        (app, nc, Some(tid), None)
      case ScriptStep.ScheduleEvery(interval, msg) =>
        val (nc, tid) = clock.scheduleEvery(interval, msg)
        (app, nc, Some(tid), None)
      case ScriptStep.CancelTimer(id) =>
        (app, clock.cancel(id), lastTimerId, None)
      case ScriptStep.Advance(delta, maxFirings) =>
        val (nc, msgs, status) = clock.advanceBy(delta, maxFirings)
        (app.sendBatch(msgs), nc, lastTimerId, Some(status))
      case ScriptStep.TickNext =>
        val (nc, msgs) = clock.advanceToNext
        (app.sendBatch(msgs), nc, lastTimerId, Some(AdvanceStatus.Completed))
    val nextSnap = nextApp.snapshot
    val damage = nextSnap.diffCells(Some(prevSnap))
    val report = nextApp.audit(auditConfig)
    val idx = StepIndex.parse(history.size).getOrElse(StepIndex.zero)
    val rec = RecordedStep(idx, action, nextSnap, damage, report, statusOpt)
    new TestHarness(nextApp, nextClock, initialSnapshot, history :+ rec, auditConfig, nextLastId)
  end step

  def run(steps: Vector[ScriptStep[M]]): TestHarness[S, M] =
    steps.foldLeft(this)(_.step(_))

  def allAuditsClean: Boolean = history.forall(_.audit.isClean)

  def allAuditsStrictClean: Boolean = history.forall(_.audit.isStrictClean)

  /** Prove that folding `CellDiff.Grid.applyDamage(rec.damage, rec.snapshot.size)` from
    * `initialSnapshot` across every recorded step (including grow/shrink/`1x1` resizes) matches
    * full repaint at every step.
    */
  def verifyCellDiffEquivalence: Boolean =
    var grid = CellDiff.Grid.fromSnapshot(initialSnapshot)
    var ok = true
    var i = 0
    while i < history.size && ok do
      val rec = history(i)
      grid = grid.applyDamage(rec.damage, rec.snapshot.size)
      ok = grid.equivalentTo(CellDiff.Grid.fromSnapshot(rec.snapshot))
      i += 1
    ok

  def captureGolden(
      mode: GoldenMode = GoldenMode.PlainText,
      themeTag: Option[ThemeTag] = None
  ): GoldenFrame =
    GoldenFrame.capture(app.snapshot, mode, themeTag)
end TestHarness

object TestHarness:
  def start[S, M](
      app: App[S, M],
      size: Viewport,
      auditConfig: AuditConfig = AuditConfig()
  ): TestHarness[S, M] =
    val running = TestApp(app, size)
    new TestHarness(
      running,
      VirtualClock.zero[M],
      running.snapshot,
      Vector.empty,
      auditConfig,
      None
    )

  def fromTestApp[S, M](
      app: TestApp[S, M],
      auditConfig: AuditConfig = AuditConfig()
  ): TestHarness[S, M] =
    new TestHarness(
      app,
      VirtualClock.zero[M],
      app.snapshot,
      Vector.empty,
      auditConfig,
      None
    )
end TestHarness
