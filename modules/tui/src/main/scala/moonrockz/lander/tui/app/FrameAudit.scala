package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Severity level for automated `FrameAudit` findings. */
enum AuditSeverity:
  case Info, Warning, Error

  def rank: Int = ordinal
  def tag: String = this match
    case Info => "INFO"
    case Warning => "WARN"
    case Error => "ERR"

object AuditSeverity:
  given Ordering[AuditSeverity] = Ordering.by(_.rank)

/** Closed set of layout, routing, focus, and pointer audit rules. */
enum AuditRule:
  case DuplicateId, OverlappingControls, OutOfBounds, OccludedControl
  case FocusMissing, FocusTargetAbsent, HoverMismatch
  case TabTrapped, UnreachableByTab, UnclickableTarget
  case LayoutOverflow, ZeroSizedControl

  def defaultSeverity: AuditSeverity = this match
    case DuplicateId | OverlappingControls | OutOfBounds | OccludedControl | FocusMissing |
        FocusTargetAbsent | HoverMismatch =>
      AuditSeverity.Error
    case UnreachableByTab | UnclickableTarget | LayoutOverflow | ZeroSizedControl =>
      AuditSeverity.Warning
    case TabTrapped =>
      AuditSeverity.Info

  def tag: String = this match
    case DuplicateId => "dup-id"
    case OverlappingControls => "overlap"
    case OutOfBounds => "oob"
    case OccludedControl => "occluded"
    case FocusMissing => "focus-missing"
    case FocusTargetAbsent => "focus-absent"
    case HoverMismatch => "hover-mismatch"
    case TabTrapped => "tab-trapped"
    case UnreachableByTab => "tab-unreachable"
    case UnclickableTarget => "unclickable"
    case LayoutOverflow => "overflow"
    case ZeroSizedControl => "zero-size"
end AuditRule

/** Strictly positive count (`>= 1`). */
opaque type PositiveCount = Int

object PositiveCount:
  val one: PositiveCount = 1

  def parse(value: Int): Option[PositiveCount] =
    Option.when(value > 0)(value)

  given Ordering[PositiveCount] = Ordering.Int

  extension (count: PositiveCount) def value: Int = count

/** Strictly duplicate occurrence count (`>= 2`), making 1-occurrence duplicates unrepresentable. */
opaque type DuplicateCount = Int

object DuplicateCount:
  val two: DuplicateCount = 2

  def parse(value: Int): Option[DuplicateCount] =
    Option.when(value >= 2)(value)

  given Ordering[DuplicateCount] = Ordering.Int

  extension (count: DuplicateCount) def value: Int = count

/** Typed identity of the region(s) covering an occluded control (never a forged sentinel `Id`, and
  * empty or 1-control multi-occluders are unrepresentable at compile time).
  */
enum Occluder:
  case Control(id: Id)
  case Anonymous
  case MultipleControls(first: Id, second: Id, rest: Vector[Id])
  case MixedWithAnonymous(first: Id, rest: Vector[Id])

  def describe: String = this match
    case Control(id) => id.name
    case Anonymous => "<anonymous>"
    case MultipleControls(first, second, rest) =>
      (Vector(first, second) ++ rest).map(_.name).mkString(", ")
    case MixedWithAnonymous(first, rest) =>
      ((first +: rest).map(_.name) :+ "<anonymous>").mkString(", ")

/** Typed finding emitted by `FrameAudit`. Pattern-match structurally rather than parsing text. */
enum AuditFinding:
  case DuplicateId(id: Id, occurrences: DuplicateCount)
  case OverlappingControls(first: Id, second: Id, overlap: Rect, layer: LayerDepth)
  case OutOfBounds(subject: Option[Id], rect: Rect, viewport: Viewport)
  case OccludedControl(id: Id, coveredBy: Occluder, rect: Rect)
  case FocusMissing(targetCount: PositiveCount)
  case FocusTargetAbsent(focused: Id)
  case HoverMismatch(expected: Option[Id], actual: Option[Id], position: Point)
  case TabTrapped(id: Id)
  case UnreachableByTab(id: Id)
  case UnclickableTarget(id: Id)
  case LayoutOverflow(subject: Option[Id], kind: NodeKind, assigned: Rect, intrinsic: Viewport)
  case ZeroSizedControl(id: Id, kind: NodeKind)

  def rule: AuditRule = this match
    case DuplicateId(_, _) => AuditRule.DuplicateId
    case OverlappingControls(_, _, _, _) => AuditRule.OverlappingControls
    case OutOfBounds(_, _, _) => AuditRule.OutOfBounds
    case OccludedControl(_, _, _) => AuditRule.OccludedControl
    case FocusMissing(_) => AuditRule.FocusMissing
    case FocusTargetAbsent(_) => AuditRule.FocusTargetAbsent
    case HoverMismatch(_, _, _) => AuditRule.HoverMismatch
    case TabTrapped(_) => AuditRule.TabTrapped
    case UnreachableByTab(_) => AuditRule.UnreachableByTab
    case UnclickableTarget(_) => AuditRule.UnclickableTarget
    case LayoutOverflow(_, _, _, _) => AuditRule.LayoutOverflow
    case ZeroSizedControl(_, _) => AuditRule.ZeroSizedControl

  def severity: AuditSeverity = rule.defaultSeverity

  def region: Option[Rect] = this match
    case OverlappingControls(_, _, overlap, _) => Some(overlap)
    case OutOfBounds(_, rect, _) => Some(rect)
    case OccludedControl(_, _, rect) => Some(rect)
    case LayoutOverflow(_, _, assigned, _) => Some(assigned)
    case _ => None

  def summary: String = this match
    case DuplicateId(id, n) => s"duplicate ID '${id.name}' appears ${n.value} times"
    case OverlappingControls(a, b, r, l) =>
      s"focusable controls '${a.name}' and '${b.name}' overlap at (${r.x.count},${r.y.count} ${r.width.count}x${r.height.count}) on layer ${l.depth}"
    case OutOfBounds(sub, r, vp) =>
      val who = sub.fold("frame")(id => s"control '${id.name}'")
      s"$who rect (${r.x.count},${r.y.count} ${r.width.count}x${r.height.count}) exceeds viewport ${vp.columns.count}x${vp.rows.count}"
    case OccludedControl(id, by, r) =>
      s"control '${id.name}' (${r.x.count},${r.y.count} ${r.width.count}x${r.height.count}) is 100% occluded by ${by.describe}"
    case FocusMissing(n) => s"no active focus although ${n.value} focusable target(s) are mounted"
    case FocusTargetAbsent(id) => s"focus points to '${id.name}', which is not in active targets"
    case HoverMismatch(exp, act, pt) =>
      s"hover mismatch at (${pt.column.count},${pt.row.count}): expected ${exp.map(_.name).getOrElse("none")}, got ${act.map(_.name).getOrElse("none")}"
    case TabTrapped(id) => s"Tab traversal stops at '${id.name}' (local Tab handler)"
    case UnreachableByTab(id) => s"control '${id.name}' was not reached during Tab cycle"
    case UnclickableTarget(id) =>
      s"visible focusable control '${id.name}' has no clickable hit region"
    case LayoutOverflow(sub, kind, a, intr) =>
      val who = sub.fold(kind.tag)(id => s"${kind.tag}#${id.name}")
      s"$who overflows assigned ${a.width.count}x${a.height.count} (intrinsic ${intr.columns.count}x${intr.rows.count})"
    case ZeroSizedControl(id, kind) => s"${kind.tag}#${id.name} collapsed to zero area"
end AuditFinding

/** Controls whether `FrameAudit` runs a non-mutating `Tab`-cycle reachability sweep. */
enum TabAuditPolicy:
  case VerifyCycle, SkipCycle

/** Configuration for `FrameAudit.run`, `FrameAudit.auditModel`, and `TestApp.audit`. */
final case class AuditConfig(
    excludedRules: Set[AuditRule] = Set.empty,
    tabAudit: TabAuditPolicy = TabAuditPolicy.VerifyCycle
)

/** Visibility classification of a control binding inside containers like `Kit.scroll` or
  * `Kit.tabs`.
  */
private[app] enum BindingVisibility:
  case Visible, ScrolledOut, KeyboardOnly

/** Whether an audited hit region participates in keyboard focus routing. */
enum RegionFocusability:
  case Focusable, Passive

/** Whether an audited target is expected to have a clickable hit region in the current frame. */
enum TargetVisibility:
  case Visible, Deferred

/** Pure model snapshot of a mounted hit region used by `FrameAudit.auditModel`. */
final case class AuditRegion(
    id: Option[Id],
    focusability: RegionFocusability,
    rect: Rect,
    layer: LayerDepth
):
  def isFocusable: Boolean = focusability == RegionFocusability.Focusable

/** Pure target descriptor for `FrameAudit.auditModel`. */
final case class AuditTarget(
    id: Id,
    rect: Rect,
    visibility: TargetVisibility
):
  def isVisible: Boolean = visibility == TargetVisibility.Visible

/** Complete pure input for `FrameAudit.auditModel`. */
final case class AuditSubject(
    viewport: Viewport,
    frame: Block,
    tree: LayoutTree,
    allBindingIds: Vector[Id],
    activeTargets: Vector[AuditTarget],
    rawRegions: Vector[AuditRegion],
    focus: Option[Id],
    hovered: Option[Id],
    pointerPosition: Option[Point]
)

/** Aggregated findings from auditing a rendered frame at `viewport`. */
final case class AuditReport(viewport: Viewport, findings: Vector[AuditFinding]):
  def errors: Vector[AuditFinding] = findings.filter(_.severity == AuditSeverity.Error)
  def warnings: Vector[AuditFinding] = findings.filter(_.severity == AuditSeverity.Warning)
  def infos: Vector[AuditFinding] = findings.filter(_.severity == AuditSeverity.Info)
  def isClean: Boolean = errors.isEmpty
  def isStrictClean: Boolean = errors.isEmpty && warnings.isEmpty

  def withMinSeverity(min: AuditSeverity): AuditReport =
    AuditReport(viewport, findings.filter(_.severity.rank >= min.rank))

  def render: String =
    val header =
      s"Audit ${viewport.columns.count}x${viewport.rows.count}: ${errors.size} error(s), ${warnings.size} warning(s), ${infos.size} info(s)"
    if findings.isEmpty then header
    else
      val rows = findings.map(f => s"  [${f.severity.tag}] (${f.rule.tag}) ${f.summary}")
      (header +: rows).mkString("\n")
end AuditReport

/** Automated frame, layout, overlap, occlusion, focus, and hover audit engine. */
object FrameAudit:
  private val maxCellMaskArea: Long = 262144L

  private def outOfViewport(rect: Rect, viewport: Viewport): Boolean =
    !rect.isEmpty && (
      rect.x.count.toLong + rect.width.count.toLong > viewport.columns.count.toLong ||
        rect.y.count.toLong + rect.height.count.toLong > viewport.rows.count.toLong
    )

  /** Check whether `later` regions cover 100% of `targetRect` (exact cell-masking bounded to
    * `viewport`, with a direct single-rect enclosure fast path).
    */
  private def findOccluder(
      targetRect: Rect,
      later: Vector[AuditRegion],
      viewport: Viewport
  ): Option[Occluder] =
    val clippedTarget = targetRect.intersect(Rect.atOrigin(viewport))
    if clippedTarget.isEmpty || later.isEmpty then None
    else
      // Fast path: a single later region encloses the entire target
      val intersecting = later.filter(r => !r.rect.intersect(clippedTarget).isEmpty)
      if intersecting.isEmpty then None
      else
        intersecting.find { r =>
          val hit = r.rect.intersect(clippedTarget)
          hit == clippedTarget
        } match
          case Some(single) =>
            Some(single.id.fold(Occluder.Anonymous)(Occluder.Control.apply))
          case None =>
            val w = clippedTarget.width.count
            val h = clippedTarget.height.count
            val area = w.toLong * h.toLong
            if area <= 0L || area > maxCellMaskArea then None
            else
              val x0 = clippedTarget.x.count
              val y0 = clippedTarget.y.count
              val covered = new Array[Boolean](area.toInt)
              var remaining = area.toInt
              val contributors = Vector.newBuilder[AuditRegion]
              var ri = 0
              while ri < intersecting.size && remaining > 0 do
                val reg = intersecting(ri)
                val inter = reg.rect.intersect(clippedTarget)
                var contributed = false
                var py = inter.y.count
                val pyEnd = py + inter.height.count
                while py < pyEnd do
                  var px = inter.x.count
                  val pxEnd = px + inter.width.count
                  val rowBase = (py - y0) * w
                  while px < pxEnd do
                    val idx = rowBase + (px - x0)
                    if !covered(idx) then
                      covered(idx) = true
                      remaining -= 1
                      contributed = true
                    px += 1
                  py += 1
                if contributed then contributors += reg
                ri += 1
              end while
              if remaining > 0 then None
              else
                val used = contributors.result()
                val namedIds = used.flatMap(_.id).distinct
                val hasAnon = used.exists(_.id.isEmpty)
                if namedIds.isEmpty then Some(Occluder.Anonymous)
                else if namedIds.size == 1 && !hasAnon then Some(Occluder.Control(namedIds.head))
                else if hasAnon then Some(Occluder.MixedWithAnonymous(namedIds.head, namedIds.tail))
                else Some(Occluder.MultipleControls(namedIds(0), namedIds(1), namedIds.drop(2)))
            end if
      end if
    end if
  end findOccluder

  /** Audit a pure `AuditSubject` directly (used by `TestApp.audit` and unit tests). */
  def auditModel(
      subject: AuditSubject,
      config: AuditConfig = AuditConfig()
  ): AuditReport =
    val out = Vector.newBuilder[AuditFinding]
    def emit(finding: AuditFinding): Unit =
      if !config.excludedRules.contains(finding.rule) then out += finding

    val vp = subject.viewport

    // 1. Frame bounds (lines and display columns)
    if subject.frame.lines.size > vp.rows.count then
      emit(
        AuditFinding.OutOfBounds(
          None,
          Rect(Point.zero, Viewport(vp.columns, Rows(subject.frame.lines.size))),
          vp
        )
      )
    subject.frame.lines.zipWithIndex.foreach { (line, r) =>
      if line.width.count > vp.columns.count then
        emit(
          AuditFinding.OutOfBounds(
            None,
            Rect(Point(Columns(0), Rows(r)), Viewport(line.width, Rows(1))),
            vp
          )
        )
    }

    // 2. Duplicate IDs across bindings AND raw hit regions
    val bindingCounts = subject.allBindingIds.groupBy(identity).view.mapValues(_.size).toMap
    val regionCounts =
      subject.rawRegions.flatMap(_.id).groupBy(identity).view.mapValues(_.size).toMap
    val allIds = (bindingCounts.keySet ++ regionCounts.keySet).toVector.sortBy(_.name)
    val dupIds = Set.newBuilder[Id]
    allIds.foreach { id =>
      val maxCount = bindingCounts.getOrElse(id, 0).max(regionCounts.getOrElse(id, 0))
      DuplicateCount.parse(maxCount).foreach { dc =>
        dupIds += id
        emit(AuditFinding.DuplicateId(id, dc))
      }
    }
    val conflicted = dupIds.result()

    val validRegions = subject.rawRegions.filterNot(r => r.id.exists(conflicted))
    val validTargets = subject.activeTargets.filterNot(t => conflicted.contains(t.id))

    // 3. Out-of-bounds target/region rects
    validRegions.foreach { reg =>
      if outOfViewport(reg.rect, vp) then emit(AuditFinding.OutOfBounds(reg.id, reg.rect, vp))
    }

    // 4. Same-layer overlapping focusable controls
    val focusableRegions =
      validRegions.filter(r => r.isFocusable && r.id.isDefined && !r.rect.isEmpty)
    var i = 0
    while i < focusableRegions.size do
      val a = focusableRegions(i)
      var j = i + 1
      while j < focusableRegions.size do
        val b = focusableRegions(j)
        if a.layer == b.layer && a.id != b.id then
          val inter = a.rect.intersect(b.rect)
          if !inter.isEmpty then
            for
              aid <- a.id
              bid <- b.id
            do emit(AuditFinding.OverlappingControls(aid, bid, inter, a.layer))
        j += 1
      i += 1

    // 5. Exact 100% occlusion of focusable controls by later same-layer regions
    var ri = 0
    while ri < validRegions.size do
      val cur = validRegions(ri)
      if cur.isFocusable && cur.id.isDefined && !cur.rect.isEmpty then
        val laterSameLayer =
          validRegions.drop(ri + 1).filter(other => other.layer == cur.layer && other.id != cur.id)
        findOccluder(cur.rect, laterSameLayer, vp).foreach { occ =>
          cur.id.foreach(id => emit(AuditFinding.OccludedControl(id, occ, cur.rect)))
        }
      ri += 1

    // 6. Focus consistency
    val targetIdSet = validTargets.map(_.id).toSet
    subject.focus match
      case None =>
        PositiveCount.parse(validTargets.size).foreach(n => emit(AuditFinding.FocusMissing(n)))
      case Some(focusedId) =>
        if !targetIdSet.contains(focusedId) then emit(AuditFinding.FocusTargetAbsent(focusedId))

    // 7. Hover consistency
    subject.pointerPosition match
      case Some(pos) =>
        val expectedHover =
          validRegions.reverseIterator.find(_.rect.contains(pos)).flatMap(_.id)
        if subject.hovered != expectedHover then
          emit(AuditFinding.HoverMismatch(expectedHover, subject.hovered, pos))
      case None =>
        subject.hovered.foreach { stale =>
          emit(AuditFinding.HoverMismatch(None, Some(stale), Point.zero))
        }

    // 8. Unclickable visible targets
    val visibleRegionIds = validRegions.filterNot(_.rect.isEmpty).flatMap(_.id).toSet
    validTargets.foreach { target =>
      if target.isVisible && !visibleRegionIds.contains(target.id) then
        emit(AuditFinding.UnclickableTarget(target.id))
    }

    // 9. Layout overflow & zero-sized controls from LayoutTree (excluding scrolled-off subtrees)
    subject.tree.overflowNodes.foreach { node =>
      emit(AuditFinding.LayoutOverflow(node.id, node.kind, node.assigned, node.intrinsic))
    }
    def checkZeroSized(node: LayoutNode, insideScroll: Boolean): Unit =
      if !insideScroll && node.isFocusable && node.assigned.isEmpty then
        node.id.foreach(id => emit(AuditFinding.ZeroSizedControl(id, node.kind)))
      val nextInside = insideScroll || node.kind == NodeKind.Scroll
      node.children.foreach(checkZeroSized(_, nextInside))
    checkZeroSized(subject.tree.root, false)

    AuditReport(vp, out.result())
  end auditModel

  /** Run a complete frame, layout, focus, hover, and `Tab`-cycle audit against `app`. */
  def run[S, M](
      app: TestApp[S, M],
      config: AuditConfig = AuditConfig()
  ): AuditReport =
    app.auditWith(config)
end FrameAudit
