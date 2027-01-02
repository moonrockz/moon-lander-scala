package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Logical input independent of host escape sequences. */
enum Key:
  case Up, Down, Left, Right, Tab, BackTab, Enter, Escape, Backspace, Interrupt, Eof
  case Text(value: Char)
  case Cluster(value: KeyCluster)
  case Home, End, PageUp, PageDown, Insert, Delete
  case Ctrl(letter: Control)
  case F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12
  case Chord(value: KeyChord)

object Key:
  private def controlFor(letter: Letter): Option[Control] =
    Control.values.find(_.toString == letter.toString)

  /** Canonical chord constructor normalizing redundant combinations into dedicated `Key` cases. */
  def chord(key: ChordKey, modifiers: ChordModifiers): Key = (key, modifiers) match
    case (ChordKey.Tab, ChordModifiers.Shift) => Key.BackTab
    case (ChordKey.Alpha(Letter.C), ChordModifiers.Ctrl) => Key.Interrupt
    case (ChordKey.Alpha(Letter.D), ChordModifiers.Ctrl) => Key.Eof
    case (ChordKey.Alpha(Letter.H), ChordModifiers.Ctrl) => Key.Backspace
    case (ChordKey.Alpha(Letter.I), ChordModifiers.Ctrl) => Key.Tab
    case (ChordKey.Alpha(Letter.J | Letter.M), ChordModifiers.Ctrl) => Key.Enter
    case (ChordKey.Alpha(l), ChordModifiers.Ctrl) =>
      controlFor(l).map(Key.Ctrl.apply).getOrElse(Key.Chord(new KeyChord(key, modifiers)))
    case (ChordKey.Alpha(l), ChordModifiers.Shift) => Key.Text(l.upper)
    case _ => Key.Chord(new KeyChord(key, modifiers))

  /** Construct a canonical `Alt+<key>` chord. */
  def alt(key: ChordKey): Key = chord(key, ChordModifiers.Alt)

  /** Construct a canonical `Ctrl+<key>` chord (normalizing dedicated control keys). */
  def ctrl(key: ChordKey): Key = chord(key, ChordModifiers.Ctrl)

  /** Construct a canonical `Shift+<key>` chord (normalizing letters and `Shift+Tab`). */
  def shift(key: ChordKey): Key = chord(key, ChordModifiers.Shift)

  /** Parse a single standalone printable BMP char (`Key.Text`) or non-BMP/multi-codepoint cluster.
    */
  def text(raw: String): Option[Key] =
    if raw == null || raw.isEmpty then None
    else if raw.length == 1 && Unicode.isKeyChar(raw.head) then Some(Key.Text(raw.head))
    else KeyCluster.parse(raw).map(Key.Cluster.apply)
end Key

/** Ctrl-C/D, Backspace, Tab and Enter have dedicated logical keys. */
enum Control:
  case A, B, E, F, G, K, L, N, O, P, Q, R, S, T, U, V, W, X, Y, Z

/** Events from the driver or a deterministic test. */
enum Event[+M]:
  case Press(key: Key)
  case Paste(text: PasteText)
  case Mouse(event: MouseEvent)
  case Resize(size: Viewport)
  case Message(value: M)

/** Exit carries the final state and stops further dispatch. */
enum Action[+S]:
  case Continue(state: S)
  case Exit(state: S)
  case Focus(state: S, target: Id)
  case Copy(state: S, text: ClipboardText, target: ClipboardTarget = ClipboardTarget.System)

/** Pure program. Completion stops background polling but leaves interactive inspection available.
  */
final case class App[S, M](
    initial: S,
    update: (S, M) => Action[S],
    view: S => View[M],
    finished: S => Boolean,
    summary: S => Block,
    shortcut: (S, Key) => Option[M] = (_: S, _: Key) => None,
    theme: Theme = Theme.dark
)

/** An application-chosen hierarchical name, stable across frames. Duplicate IDs are disabled. */
final class Id private (val segments: Vector[String]):
  /** Human-readable display path joining segments with `/`. */
  def name: String = segments.mkString("/")

  /** Append all segments of `child` under this ID without string-delimiter collisions. */
  def /(child: Id): Id = new Id(segments ++ child.segments)

  /** Append a single child segment under this ID. */
  def child(segment: String): Id = new Id(segments :+ segment)

  /** Remove a strict segment prefix from this ID, returning `None` when not a descendant. */
  def stripPrefix(prefix: Id): Option[Id] =
    if segments.size > prefix.segments.size && segments.startsWith(prefix.segments) then
      Some(new Id(segments.drop(prefix.segments.size)))
    else None

  override def equals(other: Any): Boolean = other match
    case that: Id => segments == that.segments
    case _ => false

  override def hashCode(): Int = segments.hashCode()
  override def toString: String = s"Id($name)"
end Id

object Id:
  def apply(name: String): Id = new Id(Vector(name))
  def path(first: String, more: String*): Id = new Id(first +: more.toVector)
  def unapply(id: Id): Some[String] = Some(id.name)

/** Visible rows and the viewport for which they were laid out. */
final case class Snapshot(size: Viewport, frame: Block):
  def diff(previous: Option[Snapshot]): Damage = previous match
    case Some(old) if old.size == size =>
      val edits = Vector.range(0, math.max(old.frame.lines.size, frame.lines.size)).collect {
        case i if old.frame.lines.lift(i) != frame.lines.lift(i) =>
          Edit(Rows(i), frame.lines.lift(i))
      }
      Damage.Changed(edits)
    case _ => Damage.Repaint(frame)

  /** Compute minimal cell-granularity patches preserving 2-column wide Unicode glyph boundaries. */
  def diffCells(previous: Option[Snapshot]): CellDamage =
    CellDiff.diff(previous, this)

/** Replace the entire row at a zero-based offset. None clears a removed row. */
final case class Edit(offset: Rows, line: Option[Line])
enum Damage:
  case Repaint(frame: Block)
  case Changed(edits: Vector[Edit])

/** The last entry is the desired target of the top layer. Keep it even when resize hides every
  * control.
  */
final private case class FocusPath(layers: Vector[Option[Id]]):
  def active[M](layout: Layout[M]): Option[Binding[M]] =
    layers.lastOption.flatten.flatMap(id => layout.targets.find(_.id == id))

  def resolve[M](layout: Layout[M], request: Option[Id]): FocusPath =
    val below = layers.take(layout.routing.depth).padTo(layout.routing.depth, None)
    val desired = request.orElse(layers.lift(layout.routing.depth).flatten)
    val chosen = desired
      .flatMap(req =>
        layout.targets
          .find(_.id == req)
          .orElse(layout.targets.find(_.id.stripPrefix(req).isDefined))
      )
      .orElse(layout.targets.headOption)
    FocusPath(below :+ chosen.map(_.id).orElse(desired))
end FocusPath

private enum OnFocusMode:
  case FireOnce, Skip

private enum Phase[S, M]:
  case Running(value: S, layout: Layout[M], path: FocusPath, pointer: PointerState)
  case Stopped(value: S)

/** Immutable headless driver. The JVM host uses this same interpreter for each input turn. */
final class TestApp[S, M] private (
    app: App[S, M],
    phase: Phase[S, M],
    val snapshot: Snapshot,
    private val ledger: ClipboardLedger
):
  def state: S = phase match
    case Phase.Running(value, _, _, _) => value
    case Phase.Stopped(value) => value

  def stopped: Boolean = phase match
    case Phase.Stopped(_) => true
    case _ => false

  /** Latest clipboard payload emitted by `Action.Copy`, preserved across quit/exit. */
  def clipboard: Option[ClipboardWrite] = ledger.last

  /** Un-flushed clipboard writes accumulated since the last `drainCopies` (capped at 64). */
  def pendingCopies: Vector[ClipboardWrite] = ledger.pending

  /** Deliver the latest copied clipboard text back into the focused control as `Event.Paste`. */
  def pasteClipboard: TestApp[S, M] =
    ledger.last.fold(this)(w => step(Event.Paste(w.text.toPaste)))

  private[tui] def drainCopies: (TestApp[S, M], Vector[ClipboardWrite]) =
    val (nextLedger, writes) = ledger.drain
    if writes.isEmpty then (this, Vector.empty)
    else (new TestApp(app, phase, snapshot, nextLedger), writes)

  def focus: Option[Id] = phase match
    case Phase.Running(_, layout, path, _) => path.active(layout).map(_.id)
    case _ => None

  /** The ID of the topmost valid hit region currently under the pointer, if any. */
  def hovered: Option[Id] = phase match
    case Phase.Running(_, layout, path, pointer) =>
      TestApp.hoveredId(layout, path, pointer)
    case _ => None

  /** Visible clipped bounding rectangle for the valid hit region with `id`, if laid out. */
  def regionOf(id: Id): Option[Rect] = phase match
    case Phase.Running(_, layout, path, _) =>
      val drawing = TestApp.baseDrawing(layout, path)
      layout.validRegions(drawing).reverseIterator.find(_.id.contains(id)).map(_.rect)
    case _ => None

  def conflicts: Set[Id] = phase match
    case Phase.Running(_, layout, _, _) => layout.conflicts
    case _ => Set.empty

  /** Lazily capture the full hierarchical `LayoutTree` for the current mounted frame. */
  def inspect: LayoutTree = phase match
    case Phase.Stopped(_) => LayoutTree.empty(snapshot.size)
    case Phase.Running(_, layout, path, pointer) =>
      val baseDraw = TestApp.baseDrawing(layout, path)
      val hover = TestApp.hoveredId(layout, path, pointer)
      val drawing = baseDraw.copy(hovered = hover)
      val nodes = layout.inspectFor(drawing)
      val rDepth = LayerDepth.parse(layout.routing.depth).getOrElse(LayerDepth.base)
      LayoutTree.build(
        viewport = snapshot.size,
        children = nodes,
        focus = path.active(layout).map(_.id),
        hovered = hover,
        conflicts = layout.conflicts,
        routingDepth = rDepth
      )

  /** Run automated frame, layout, overlap, occlusion, focus, hover, and `Tab`-cycle audits. */
  def audit: AuditReport = auditWith(AuditConfig())

  /** Run automated audits with custom rule exclusions or `Tab`-cycle policy. */
  def audit(config: AuditConfig): AuditReport = auditWith(config)

  /** Sweep this app across `viewports` without mutating caller state and audit each viewport. */
  def auditViewports(
      viewports: Vector[Viewport],
      config: AuditConfig = AuditConfig()
  ): Vector[AuditReport] =
    viewports.map(vp => resize(vp).audit(config))

  private[app] def hasLocalTabHandler(id: Id): Boolean = phase match
    case Phase.Running(_, layout, _, _) =>
      layout.targets.find(_.id == id).exists(_.local(Key.Tab).isDefined)
    case Phase.Stopped(_) => false

  private[app] def auditWith(config: AuditConfig): AuditReport = phase match
    case Phase.Stopped(_) =>
      val subject = AuditSubject(
        viewport = snapshot.size,
        frame = snapshot.frame,
        tree = LayoutTree.empty(snapshot.size),
        allBindingIds = Vector.empty,
        activeTargets = Vector.empty,
        rawRegions = Vector.empty,
        focus = None,
        hovered = None,
        pointerPosition = None
      )
      FrameAudit.auditModel(subject, config)
    case Phase.Running(_, layout, path, pointer) =>
      val baseDraw = TestApp.baseDrawing(layout, path)
      val hover = TestApp.hoveredId(layout, path, pointer)
      val drawing = baseDraw.copy(hovered = hover)
      val tree = inspect
      val rawRegs = layout.regionsFor(drawing).map { r =>
        val focusability = r.target match
          case HitTarget.Control(_, PressFocus.Focus, _) => RegionFocusability.Focusable
          case _ => RegionFocusability.Passive
        AuditRegion(r.id, focusability, r.rect, r.layer)
      }
      val activeBinds = layout.activeBindings(drawing).map { b =>
        val vis =
          if b.visibility == BindingVisibility.Visible then TargetVisibility.Visible
          else TargetVisibility.Deferred
        AuditTarget(b.id, b.rect, vis)
      }
      val subject = AuditSubject(
        viewport = snapshot.size,
        frame = snapshot.frame,
        tree = tree,
        allBindingIds = layout.bindings.map(_.id),
        activeTargets = activeBinds,
        rawRegions = rawRegs,
        focus = path.active(layout).map(_.id),
        hovered = hover,
        pointerPosition = pointer.positionOption
      )
      val baseReport = FrameAudit.auditModel(subject, config)
      if config.tabAudit == TabAuditPolicy.SkipCycle || layout.targets.size <= 1 then baseReport
      else
        val tabFindings = Vector.newBuilder[AuditFinding]
        val startFocus = focus
        val visited = scala.collection.mutable.HashSet.empty[Id]
        startFocus.foreach(visited += _)
        var cur = this
        var steps = 0
        val maxSteps = layout.targets.size + 1
        var trapped = false
        var done = false
        while steps < maxSteps && !done do
          val prevFocus = cur.focus
          val next = cur.press(Key.Tab)
          steps += 1
          if next.stopped then done = true
          else
            val nf = next.focus
            nf.foreach(visited += _)
            if nf == prevFocus then
              prevFocus.foreach { id =>
                if cur.hasLocalTabHandler(id) then
                  trapped = true
                  if !config.excludedRules.contains(AuditRule.TabTrapped) then
                    tabFindings += AuditFinding.TabTrapped(id)
              }
              done = true
            else if nf == startFocus then done = true
            else cur = next
        end while
        if !trapped && !config.excludedRules.contains(AuditRule.UnreachableByTab) then
          layout.targets.foreach { t =>
            if !visited.contains(t.id) then tabFindings += AuditFinding.UnreachableByTab(t.id)
          }
        val extra = tabFindings.result()
        if extra.isEmpty then baseReport
        else AuditReport(baseReport.viewport, baseReport.findings ++ extra)
      end if
  end auditWith

  def text: String = snapshot.frame.text
  def press(key: Key): TestApp[S, M] = step(Event.Press(key))

  /** Deliver raw text as a sanitized atomic `Event.Paste`. */
  def paste(raw: String): TestApp[S, M] = step(Event.Paste(PasteText.fromRaw(raw)))

  /** Deliver a single typed pointer `MouseEvent`. */
  def mouse(event: MouseEvent): TestApp[S, M] = step(Event.Mouse(event))

  /** Deliver a `Press` followed by a `Release` at `point`. */
  def click(point: Point, button: MouseButton = MouseButton.Left): TestApp[S, M] =
    step(Event.Mouse(MouseEvent(MouseAction.Press(button), point)))
      .step(Event.Mouse(MouseEvent(MouseAction.Release(button), point)))

  /** Deliver a left click at `(column, row)`. */
  def click(column: Columns, row: Rows): TestApp[S, M] = click(Point(column, row))

  /** Move the pointer to `point` without holding a button. */
  def moveTo(point: Point): TestApp[S, M] =
    step(Event.Mouse(MouseEvent(MouseAction.Move, point)))

  /** Move the pointer to `(column, row)` without holding a button. */
  def moveTo(column: Columns, row: Rows): TestApp[S, M] = moveTo(Point(column, row))

  /** Deliver a scroll-wheel event at `point`. */
  def wheel(direction: WheelDirection, point: Point): TestApp[S, M] =
    step(Event.Mouse(MouseEvent(MouseAction.Wheel(direction), point)))

  /** Deliver a scroll-wheel event at `(column, row)`. */
  def wheel(direction: WheelDirection, column: Columns, row: Rows): TestApp[S, M] =
    wheel(direction, Point(column, row))

  /** Deliver a `Press` at `from`, a `Drag` to `to`, and a `Release` at `to`. */
  def drag(from: Point, to: Point, button: MouseButton = MouseButton.Left): TestApp[S, M] =
    dragPath(from, Vector(to), button)

  /** Deliver a `Press` at `from`, sequential `Drag` steps, and a final `Release`. */
  def dragPath(
      from: Point,
      steps: Vector[Point],
      button: MouseButton = MouseButton.Left
  ): TestApp[S, M] =
    val pressed = step(Event.Mouse(MouseEvent(MouseAction.Press(button), from)))
    val dragged = steps.foldLeft(pressed)((cur, pt) =>
      cur.step(Event.Mouse(MouseEvent(MouseAction.Drag(button), pt)))
    )
    val end = steps.lastOption.getOrElse(from)
    dragged.step(Event.Mouse(MouseEvent(MouseAction.Release(button), end)))

  def send(message: M): TestApp[S, M] = step(Event.Message(message))

  /** Apply a batch of messages in FIFO order and evaluate `app.view` / layout at most once at the
    * end of the batch (stopping early on `Action.Exit` while preserving `ClipboardLedger`).
    */
  def sendBatch(messages: Vector[M]): TestApp[S, M] =
    if messages.isEmpty then this
    else
      phase match
        case Phase.Stopped(_) => this
        case Phase.Running(value, _, path, pointer) =>
          TestApp.dispatchAll(
            app,
            value,
            messages,
            snapshot.size,
            path,
            pointer,
            snapshot,
            ledger,
            OnFocusMode.FireOnce
          )

  def resize(size: Viewport): TestApp[S, M] = step(Event.Resize(size))

  def step(event: Event[M]): TestApp[S, M] = phase match
    case Phase.Stopped(_) => this
    case Phase.Running(value, layout, path, pointer) =>
      val active = path.active(layout)
      def stop(end: S, currentLedger: ClipboardLedger = ledger) =
        new TestApp(app, Phase.Stopped(end), snapshot, currentLedger)
      def dispatch(
          message: M,
          nextPath: FocusPath = path,
          nextPointer: PointerState = pointer,
          onFocusMode: OnFocusMode = OnFocusMode.FireOnce
      ): TestApp[S, M] = app.update(value, message) match
        case Action.Continue(next) =>
          TestApp.mount(app, next, snapshot.size, nextPath, nextPointer, ledger = ledger)
        case Action.Focus(next, id) =>
          TestApp.mount(
            app,
            next,
            snapshot.size,
            nextPath,
            nextPointer,
            Some(id),
            onFocusMode,
            ledger
          )
        case Action.Copy(next, clip, target) =>
          val nextLedger = ledger.record(ClipboardWrite(clip, target))
          TestApp.mount(app, next, snapshot.size, nextPath, nextPointer, ledger = nextLedger)
        case Action.Exit(end) => stop(end)

      def finishPointer(nextPath: FocusPath, nextPointer: PointerState): TestApp[S, M] =
        val prevHover = TestApp.hoveredId(layout, path, pointer)
        val nextHover = TestApp.hoveredId(layout, nextPath, nextPointer)
        if nextPath == path && nextHover == prevHover then
          new TestApp(app, Phase.Running(value, layout, path, nextPointer), snapshot, ledger)
        else TestApp.paint(app, value, snapshot.size, layout, nextPath, nextPointer, ledger)

      event match
        case Event.Message(message) => dispatch(message)
        case Event.Resize(size) =>
          if size == snapshot.size then this
          else TestApp.mount(app, value, size, path, pointer, ledger = ledger)
        case Event.Press(Key.Interrupt | Key.Eof) => stop(value)
        case Event.Press(key @ (Key.Tab | Key.BackTab)) =>
          val localTab = if key == Key.Tab then active.flatMap(_.local(Key.Tab)) else None
          localTab match
            case Some(msg) => dispatch(msg)
            case None =>
              val targets = layout.targets
              active match
                case None => this
                case Some(current) =>
                  val delta = if key == Key.Tab then 1 else -1
                  val next = targets(Math.floorMod(targets.indexOf(current) + delta, targets.size))
                  val nextPath = path.resolve(layout, Some(next.id))
                  if next.id != current.id then
                    if next.onFocus.nonEmpty then
                      TestApp.dispatchAll(
                        app,
                        value,
                        next.onFocus,
                        snapshot.size,
                        nextPath,
                        pointer,
                        snapshot,
                        ledger
                      )
                    else TestApp.paint(app, value, snapshot.size, layout, nextPath, pointer, ledger)
                  else TestApp.paint(app, value, snapshot.size, layout, nextPath, pointer, ledger)
              end match
          end match
        case Event.Press(key) =>
          active
            .flatMap(_.handle(key))
            .orElse {
              layout.routing match
                case Routing.Modal(_) => None
                case Routing.Normal => app.shortcut(value, key)
            }
            .fold(this)(dispatch(_))
        case Event.Paste(text) =>
          active.flatMap(_.onPaste(text)).fold(this)(dispatch(_))
        case Event.Mouse(me) =>
          val baseDraw = TestApp.baseDrawing(layout, path)
          val regions = layout.validRegions(baseDraw)
          def priorFocus(region: HitRegion[M]): Focus =
            if region.id.exists(id => active.exists(_.id == id)) then Focus.Active
            else Focus.Inactive
          me.action match
            case MouseAction.Move =>
              val nextPointer = PointerState.Hovering(me.position)
              val msg = regions.reverseIterator
                .find(_.rect.contains(me.position))
                .flatMap(r =>
                  r.onMouse(me, r.localPoint(me.position), r.referenceRect, priorFocus(r))
                )
              msg.fold(finishPointer(path, nextPointer))(dispatch(_, path, nextPointer))
            case MouseAction.Wheel(_) =>
              val nextPointer = PointerState.Hovering(me.position)
              val msg = regions.reverseIterator
                .filter(_.rect.contains(me.position))
                .flatMap(r =>
                  r.onMouse(me, r.localPoint(me.position), r.referenceRect, priorFocus(r))
                )
                .nextOption()
              msg.fold(finishPointer(path, nextPointer))(dispatch(_, path, nextPointer))
            case MouseAction.Drag(button) =>
              pointer match
                case PointerState.Dragging(activeBtn, _, targetId) if activeBtn == button =>
                  regions.reverseIterator.find(_.id.contains(targetId)) match
                    case Some(region) =>
                      val nextPointer = PointerState.Dragging(button, me.position, targetId)
                      val msg = region.onMouse(
                        me,
                        region.localPoint(me.position),
                        region.referenceRect,
                        priorFocus(region)
                      )
                      msg.fold(finishPointer(path, nextPointer))(dispatch(_, path, nextPointer))
                    case None =>
                      finishPointer(path, PointerState.Hovering(me.position))
                case _ =>
                  finishPointer(path, PointerState.Hovering(me.position))
            case MouseAction.Release(button) =>
              val nextPointer = PointerState.Hovering(me.position)
              val targetRegion = pointer match
                case PointerState.Dragging(activeBtn, _, targetId) if activeBtn == button =>
                  regions.reverseIterator.find(_.id.contains(targetId))
                case _ =>
                  regions.reverseIterator.find(_.rect.contains(me.position))
              val msg = targetRegion.flatMap(r =>
                r.onMouse(me, r.localPoint(me.position), r.referenceRect, priorFocus(r))
              )
              msg.fold(finishPointer(path, nextPointer))(dispatch(_, path, nextPointer))
            case MouseAction.Press(button) =>
              regions.reverseIterator.find(_.rect.contains(me.position)) match
                case Some(region) =>
                  val (nextPath, nextPointer) = region.target match
                    case HitTarget.Anonymous =>
                      (path, PointerState.Hovering(me.position))
                    case HitTarget.Control(id, pressFocus, capture) =>
                      val focused =
                        if pressFocus == PressFocus.Focus && layout.targets.exists(_.id == id) then
                          path.resolve(layout, Some(id))
                        else path
                      val nextPtr = capture match
                        case PointerCapture.Drag => PointerState.Dragging(button, me.position, id)
                        case PointerCapture.None => PointerState.Hovering(me.position)
                      (focused, nextPtr)
                  val msg = region.onMouse(
                    me,
                    region.localPoint(me.position),
                    region.referenceRect,
                    priorFocus(region)
                  )
                  msg.fold(finishPointer(nextPath, nextPointer))(
                    dispatch(_, nextPath, nextPointer)
                  )
                case None =>
                  val nextPointer = PointerState.Hovering(me.position)
                  if button == MouseButton.Left && layout.routing != Routing.Normal then
                    layout.backdrop.fold(finishPointer(path, nextPointer))(
                      dispatch(_, path, nextPointer)
                    )
                  else finishPointer(path, nextPointer)
          end match
      end match
  end step
end TestApp

object TestApp:
  def apply[S, M](app: App[S, M], size: Viewport): TestApp[S, M] =
    mount(app, app.initial, size, FocusPath(Vector.empty), PointerState.Idle)

  private[app] def baseDrawing[M](layout: Layout[M], path: FocusPath): Drawing =
    Drawing(path.layers.dropRight(1) :+ path.active(layout).map(_.id), Focus.Active)

  private[app] def hoveredId[M](
      layout: Layout[M],
      path: FocusPath,
      pointer: PointerState
  ): Option[Id] =
    pointer.positionOption.flatMap { pos =>
      val drawing = baseDrawing(layout, path)
      layout.validRegions(drawing).reverseIterator.find(_.rect.contains(pos)).flatMap(_.id)
    }

  private[app] def dispatchAll[S, M](
      app: App[S, M],
      state: S,
      messages: Vector[M],
      size: Viewport,
      path: FocusPath,
      pointer: PointerState,
      fallbackSnapshot: => Snapshot,
      initialLedger: ClipboardLedger = ClipboardLedger.empty,
      onFocusMode: OnFocusMode = OnFocusMode.Skip
  ): TestApp[S, M] =
    @annotation.tailrec
    def loop(
        current: S,
        remaining: Vector[M],
        req: Option[Id],
        ledger: ClipboardLedger
    ): TestApp[S, M] =
      if remaining.isEmpty then mount(app, current, size, path, pointer, req, onFocusMode, ledger)
      else
        app.update(current, remaining.head) match
          case Action.Continue(next) => loop(next, remaining.tail, req, ledger)
          case Action.Focus(next, id) => loop(next, remaining.tail, Some(id), ledger)
          case Action.Copy(next, clip, target) =>
            loop(next, remaining.tail, req, ledger.record(ClipboardWrite(clip, target)))
          case Action.Exit(end) =>
            new TestApp(app, Phase.Stopped(end), fallbackSnapshot, ledger)
    loop(state, messages, None, initialLedger)
  end dispatchAll

  private def mount[S, M](
      app: App[S, M],
      state: S,
      size: Viewport,
      prior: FocusPath,
      pointer: PointerState,
      request: Option[Id] = None,
      onFocusMode: OnFocusMode = OnFocusMode.Skip,
      ledger: ClipboardLedger = ClipboardLedger.empty
  ): TestApp[S, M] =
    val baseFocusHint =
      Option.when(prior.layers.size <= 1)(request).flatten.orElse(prior.layers.headOption.flatten)
    val layerHints =
      if prior.layers.isEmpty then Vector(baseFocusHint)
      else prior.layers.updated(0, baseFocusHint)
    val layout =
      View.resolvePortals(app.view(state).layout(size, app.theme), size, app.theme, layerHints)
    val resolvedPath = prior.resolve(layout, request)
    val active = resolvedPath.active(layout)
    val baseDraw = baseDrawing(layout, resolvedPath)
    val validIds = layout.validRegions(baseDraw).flatMap(_.id).toSet
    val resolvedPointer = pointer.resolve(validIds)
    val focusMsgs = active.map(_.onFocus).getOrElse(Vector.empty)
    if onFocusMode == OnFocusMode.FireOnce && request.isDefined && focusMsgs.nonEmpty then
      dispatchAll(
        app,
        state,
        focusMsgs,
        size,
        resolvedPath,
        resolvedPointer,
        paint(app, state, size, layout, resolvedPath, resolvedPointer, ledger).snapshot,
        ledger
      )
    else paint(app, state, size, layout, resolvedPath, resolvedPointer, ledger)
  end mount

  private def paint[S, M](
      app: App[S, M],
      state: S,
      size: Viewport,
      layout: Layout[M],
      path: FocusPath,
      pointer: PointerState,
      ledger: ClipboardLedger
  ): TestApp[S, M] =
    val baseDraw = baseDrawing(layout, path)
    val validRegions = layout.validRegions(baseDraw)
    val resolvedPointer = pointer.resolve(validRegions.flatMap(_.id).toSet)
    val hover = resolvedPointer.positionOption.flatMap(pos =>
      validRegions.reverseIterator.find(_.rect.contains(pos)).flatMap(_.id)
    )
    val drawing = baseDraw.copy(hovered = hover)
    val frame = layout.draw(drawing).fit(size).resolve(app.theme)
    new TestApp(
      app,
      Phase.Running(state, layout, path, resolvedPointer),
      Snapshot(size, frame),
      ledger
    )
  end paint
end TestApp
