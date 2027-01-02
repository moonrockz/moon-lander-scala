package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private[app] enum Routing:
  case Normal
  case Modal(below: Routing)

  def depth: Int = this match
    case Normal => 0
    case Modal(below) => 1 + below.depth

  def over(base: Routing): Routing = this match
    case Normal | Modal(Normal) => Modal(base)
    case Modal(below) => Modal(below.over(base))

  /** Additive overlay push preserving any inner modal depth inside `this`. */
  def overlayOn(base: Routing): Routing = this match
    case Normal => Modal(base)
    case Modal(below) => Modal(below.overlayOn(base))
end Routing

final private[app] case class Binding[+M](
    id: Id,
    local: Key => Option[M],
    keys: Vector[Shortcut[M]] = Vector.empty,
    onPaste: PasteText => Option[M] = (_: PasteText) => None,
    onFocus: Vector[M] = Vector.empty,
    fallback: Key => Option[M] = (_: Key) => None,
    rect: Rect = Rect.empty,
    visibility: BindingVisibility = BindingVisibility.Visible
):
  def handle(key: Key): Option[M] =
    local(key)
      .orElse(keys.find(_.key == key).map(_.message))
      .orElse(fallback(key))

  def translate(dx: Columns, dy: Rows): Binding[M] =
    copy(rect = rect.translate(dx, dy))

  def scope(prefix: Id): Binding[M] =
    copy(id = prefix / id)
end Binding

/** A covered layer remembers which panel to paint but cannot show an active control. */
final private[app] case class Drawing(
    layers: Vector[Option[Id]],
    focus: Focus,
    hovered: Option[Id] = None
):
  def pane: Option[Id] = layers.lastOption.flatten
  def active: Option[Id] = if focus == Focus.Active then pane else None
  def background(routing: Routing): Drawing =
    Drawing(layers.take(routing.depth + 1), Focus.Inactive, None)
  def stripScope(prefix: Id): Drawing =
    Drawing(
      layers.map(_.flatMap(_.stripPrefix(prefix))),
      focus,
      hovered.flatMap(_.stripPrefix(prefix))
    )
end Drawing

/** A laid-out pointer target with clipped hit rect, reference rect, and scroll clip offset. */
final private[app] case class HitRegion[+M](
    target: HitTarget,
    rect: Rect,
    referenceRect: Rect,
    clipOffset: Point,
    onMouse: (MouseEvent, Point, Rect, Focus) => Option[M],
    layer: LayerDepth = LayerDepth.base
):
  def id: Option[Id] = target.idOption
  def shiftLayer(delta: LayerDepth): HitRegion[M] =
    if delta.depth == 0 then this else copy(layer = layer.shiftBy(delta))
  def localPoint(screenPos: Point): Point =
    Point(
      Columns((screenPos.column.count - rect.x.count + clipOffset.column.count).max(0)),
      Rows((screenPos.row.count - rect.y.count + clipOffset.row.count).max(0))
    )

  def translate(dx: Columns, dy: Rows): HitRegion[M] =
    copy(
      rect = rect.translate(dx, dy),
      referenceRect = referenceRect.translate(dx, dy)
    )

  def clip(bounds: Rect): Option[HitRegion[M]] =
    val clipped = rect.intersect(bounds)
    if clipped.isEmpty then None
    else
      val dx = (clipped.x.count - rect.x.count).max(0)
      val dy = (clipped.y.count - rect.y.count).max(0)
      Some(
        copy(
          rect = clipped,
          clipOffset = Point(
            Columns((clipOffset.column.count.toLong + dx.toLong).min(Int.MaxValue.toLong).toInt),
            Rows((clipOffset.row.count.toLong + dy.toLong).min(Int.MaxValue.toLong).toInt)
          )
        )
      )
  end clip

  /** Shift by signed scroll offset `(-scrollX, -scrollY)` and clip strictly to `[0, inner)`. */
  def scrollClip(scrollX: Columns, scrollY: Rows, inner: Viewport): Option[HitRegion[M]] =
    val x0 = rect.x.count.toLong - scrollX.count.toLong
    val y0 = rect.y.count.toLong - scrollY.count.toLong
    val x1 = x0 + rect.width.count.toLong
    val y1 = y0 + rect.height.count.toLong
    val cx0 = x0.max(0L)
    val cy0 = y0.max(0L)
    val cx1 = x1.min(inner.columns.count.toLong)
    val cy1 = y1.min(inner.rows.count.toLong)
    if cx1 <= cx0 || cy1 <= cy0 then None
    else
      val addLeft = (cx0 - x0).max(0L)
      val addTop = (cy0 - y0).max(0L)
      val refX = (referenceRect.x.count.toLong - scrollX.count.toLong).max(0L)
      val refY = (referenceRect.y.count.toLong - scrollY.count.toLong).max(0L)
      Some(
        copy(
          rect = Rect(
            Point(Columns(cx0.toInt), Rows(cy0.toInt)),
            Viewport(Columns((cx1 - cx0).toInt), Rows((cy1 - cy0).toInt))
          ),
          referenceRect = Rect(
            Point(Columns(refX.toInt), Rows(refY.toInt)),
            referenceRect.size
          ),
          clipOffset = Point(
            Columns((clipOffset.column.count.toLong + addLeft).min(Int.MaxValue.toLong).toInt),
            Rows((clipOffset.row.count.toLong + addTop).min(Int.MaxValue.toLong).toInt)
          )
        )
      )
    end if
  end scrollClip

  def scope(prefix: Id): HitRegion[M] =
    copy(target = target.scope(prefix))
end HitRegion

/** Floating overlay hoisted to the nearest toast or root viewport boundary. */
final private[app] case class Portal[+M](
    anchorId: Id,
    popup: View[M],
    limit: Viewport,
    placement: Placement,
    gap: PopoverGap,
    onBackdrop: Option[M]
):
  def scope(prefix: Id): Portal[M] =
    copy(anchorId = prefix / anchorId, popup = popup.scope(prefix))

  def withTheme(theme: Theme): Portal[M] =
    copy(popup = popup.withTheme(theme))

/** Non-modal corner toast stack rendered above resolved portals inside `rect`. */
final private[app] case class ToastOverlay[+M](
    stack: ToastStack,
    corner: ToastCorner,
    onDismiss: Option[ToastId => M],
    theme: Theme,
    rect: Rect
):
  def translate(dx: Columns, dy: Rows): ToastOverlay[M] =
    copy(rect = rect.translate(dx, dy))

  def clip(bounds: Rect): Option[ToastOverlay[M]] =
    val clipped = rect.intersect(bounds)
    Option.when(!clipped.isEmpty)(copy(rect = clipped))

/** Draw only after the runtime has resolved focus against visible controls. */
final private[app] case class Layout[+M](
    bindings: Vector[Binding[M]],
    draw: Drawing => Block,
    routing: Routing = Routing.Normal,
    regionsFor: Drawing => Vector[HitRegion[M]] = (_: Drawing) => Vector.empty,
    backdrop: Option[M] = None,
    anchorsFor: Drawing => Vector[(Id, Rect)] = (_: Drawing) => Vector.empty,
    portals: Vector[Portal[M]] = Vector.empty,
    toastsFor: Drawing => Vector[ToastOverlay[M]] = (_: Drawing) => Vector.empty,
    inspectFor: Drawing => Vector[RawLayoutNode] = (_: Drawing) => Vector.empty,
    activeBindingsFor: Option[Drawing => Vector[Binding[M]]] = None
):
  lazy val conflicts: Set[Id] = bindings
    .groupBy(_.id)
    .collect {
      case (key, matches) if matches.size > 1 => key
    }
    .toSet
  lazy val targets: Vector[Binding[M]] = bindings.filterNot(b => conflicts(b.id))

  def activeBindings(drawing: Drawing): Vector[Binding[M]] =
    activeBindingsFor.fold(bindings)(_(drawing))

  def validRegions(drawing: Drawing): Vector[HitRegion[M]] =
    val raw = regionsFor(drawing)
    val dupRegionIds = raw
      .flatMap(_.id)
      .groupBy(identity)
      .collect { case (id, hits) if hits.size > 1 => id }
      .toSet
    val blocked = conflicts ++ dupRegionIds
    raw.filterNot(r => r.id.exists(blocked))

  def translate(dx: Columns, dy: Rows): Layout[M] =
    if dx.count == 0 && dy.count == 0 then this
    else
      copy(
        bindings = bindings.map(_.translate(dx, dy)),
        regionsFor = drawing => regionsFor(drawing).map(_.translate(dx, dy)),
        anchorsFor = drawing => anchorsFor(drawing).map((id, r) => id -> r.translate(dx, dy)),
        toastsFor = drawing => toastsFor(drawing).map(_.translate(dx, dy)),
        inspectFor = drawing => inspectFor(drawing).map(_.translate(dx, dy)),
        activeBindingsFor = activeBindingsFor.map(fn => d => fn(d).map(_.translate(dx, dy)))
      )

  def clipRegions(bounds: Rect): Layout[M] =
    copy(
      regionsFor = drawing => regionsFor(drawing).flatMap(_.clip(bounds)),
      anchorsFor = drawing =>
        anchorsFor(drawing).flatMap { (id, r) =>
          val c = r.intersect(bounds)
          Option.when(!c.isEmpty)(id -> c)
        },
      toastsFor = drawing => toastsFor(drawing).flatMap(_.clip(bounds)),
      inspectFor = drawing => inspectFor(drawing).map(_.clip(bounds))
    )
end Layout

final private[app] case class AxisSpec[+D](
    sizing: Option[Sizing[D]] = None,
    min: Option[D] = None,
    max: Option[D] = None
):
  def effective: Sizing[D] = sizing.getOrElse(Sizing.Fill())

final private[app] case class LayoutSpec(
    width: AxisSpec[Columns] = AxisSpec(),
    height: AxisSpec[Rows] = AxisSpec()
)

/** A declarative subtree with sizing, bounds, padding, alignment and intrinsic measurement. */
final class View[+M] private[app] (
    private[app] val layout: (Viewport, Theme) => Layout[M],
    private[app] val spec: LayoutSpec = LayoutSpec(),
    private[app] val measureFn: (Viewport, Theme) => Viewport = (size, _) => size
):
  private def withSpec(next: LayoutSpec): View[M] = new View(layout, next, measureFn)

  private[app] def unconstrained: View[M] = new View(layout, LayoutSpec(), measureFn)

  /** Measure this view's finite intrinsic size within `available`. */
  def measure(available: Viewport, theme: Theme = Theme.dark): Viewport =
    val raw = measureFn(available, theme)
    val w = View.measureAxis(
      spec.width,
      View.IntrinsicExtent(raw.columns.count),
      View.AvailableExtent(available.columns.count),
      _.count
    )
    val h = View.measureAxis(
      spec.height,
      View.IntrinsicExtent(raw.rows.count),
      View.AvailableExtent(available.rows.count),
      _.count
    )
    Viewport(Columns(w.toInt), Rows(h.toInt))
  end measure

  /** Request a fixed display-column width. */
  def width(value: Columns): View[M] =
    withSpec(spec.copy(width = spec.width.copy(sizing = Some(Sizing.Fixed(value)))))

  /** Request a fixed row height. */
  def height(value: Rows): View[M] =
    withSpec(spec.copy(height = spec.height.copy(sizing = Some(Sizing.Fixed(value)))))

  /** Set the horizontal sizing policy explicitly. */
  def widthSizing(value: Sizing[Columns]): View[M] =
    withSpec(spec.copy(width = spec.width.copy(sizing = Some(value))))

  /** Set the vertical sizing policy explicitly. */
  def heightSizing(value: Sizing[Rows]): View[M] =
    withSpec(spec.copy(height = spec.height.copy(sizing = Some(value))))

  /** Share remaining horizontal space with `weight`. */
  def fillWidth(weight: Weight = Weight.one): View[M] = widthSizing(Sizing.Fill(weight))

  /** Share remaining vertical space with `weight`. */
  def fillHeight(weight: Weight = Weight.one): View[M] = heightSizing(Sizing.Fill(weight))

  /** Share remaining space on both axes with `weight`. */
  def fill(weight: Weight = Weight.one): View[M] = fillWidth(weight).fillHeight(weight)

  /** Request a percentage of the parent's width. */
  def percentWidth(percent: Percent): View[M] = widthSizing(Sizing.Percent(percent))

  /** Request a percentage of the parent's height. */
  def percentHeight(percent: Percent): View[M] = heightSizing(Sizing.Percent(percent))

  /** Size width to intrinsic content. */
  def fitWidth: View[M] = widthSizing(Sizing.Fit)

  /** Size height to intrinsic content. */
  def fitHeight: View[M] = heightSizing(Sizing.Fit)

  /** Size both width and height to intrinsic content. */
  def fit: View[M] = fitWidth.fitHeight

  /** Set a lower display-column bound. */
  def minWidth(value: Columns): View[M] =
    withSpec(spec.copy(width = spec.width.copy(min = Some(value))))

  /** Set an upper display-column bound. */
  def maxWidth(value: Columns): View[M] =
    withSpec(spec.copy(width = spec.width.copy(max = Some(value))))

  /** Set a lower row bound. */
  def minHeight(value: Rows): View[M] =
    withSpec(spec.copy(height = spec.height.copy(min = Some(value))))

  /** Set an upper row bound. */
  def maxHeight(value: Rows): View[M] =
    withSpec(spec.copy(height = spec.height.copy(max = Some(value))))

  /** Reserve padding around this view; collapses per axis when insets would leave zero cells. */
  def pad(insets: Insets): View[M] =
    val hSum = insets.left.count.toLong + insets.right.count.toLong
    val vSum = insets.top.count.toLong + insets.bottom.count.toLong
    val paddedSpec = View.shiftSpec(
      spec,
      Columns(hSum.min(Int.MaxValue.toLong).toInt),
      Rows(vSum.min(Int.MaxValue.toLong).toInt)
    )
    new View(
      (size, theme) =>
        val (left, right) =
          if size.columns.count > 0 && hSum >= size.columns.count.toLong then (0, 0)
          else (insets.left.count, insets.right.count)
        val (top, bottom) =
          if size.rows.count > 0 && vSum >= size.rows.count.toLong then (0, 0)
          else (insets.top.count, insets.bottom.count)
        val inner = Viewport(
          Columns((size.columns.count - left - right).max(0)),
          Rows((size.rows.count - top - bottom).max(0))
        )
        val child = layout(inner, theme)
        val shifted = child
          .translate(Columns(left), Rows(top))
          .clipRegions(Rect(Point(Columns(left), Rows(top)), inner))
        shifted.copy(
          inspectFor = drawing =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Padding,
                label = None,
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = measure(size, theme),
                children = shifted.inspectFor(drawing)
              )
            ),
          draw = focus =>
            if left == 0 && right == 0 && top == 0 && bottom == 0 then child.draw(focus)
            else
              val body = child.draw(focus).lines
              val blank = Line.plain("")
              val topLines = Vector.fill(top)(blank)
              val middle = Vector.tabulate(inner.rows.count) { r =>
                val line = body.lift(r).getOrElse(blank)
                val prefixed =
                  if left == 0 then line
                  else Line.plain(" " * left) ++ line
                prefixed.clip(Columns(left + inner.columns.count))
              }
              val bottomLines = Vector.fill(bottom)(blank)
              Block(topLines ++ middle ++ bottomLines).fit(size)
        )
      ,
      paddedSpec,
      (available, theme) =>
        val innerCols =
          if available.columns.count > 0 && hSum >= available.columns.count.toLong then
            available.columns.count
          else (available.columns.count.toLong - hSum).max(0L).toInt
        val innerRows =
          if available.rows.count > 0 && vSum >= available.rows.count.toLong then
            available.rows.count
          else (available.rows.count.toLong - vSum).max(0L).toInt
        val innerM = measure(Viewport(Columns(innerCols), Rows(innerRows)), theme)
        Viewport(
          Columns((innerM.columns.count.toLong + hSum).min(Int.MaxValue.toLong).toInt),
          Rows((innerM.rows.count.toLong + vSum).min(Int.MaxValue.toLong).toInt)
        )
    )
  end pad

  /** Position this view's measured content inside its assigned rectangle. */
  def align(
      horizontal: Alignment = Alignment.Left,
      vertical: VerticalAlignment = VerticalAlignment.Top
  ): View[M] = new View(
    (size, theme) =>
      val wanted = measure(size, theme)
      val innerW = wanted.columns.count.min(size.columns.count)
      val innerH = wanted.rows.count.min(size.rows.count)
      val dx = horizontal match
        case Alignment.Left => 0
        case Alignment.Center => (size.columns.count - innerW) / 2
        case Alignment.Right => size.columns.count - innerW
      val dy = vertical match
        case VerticalAlignment.Top => 0
        case VerticalAlignment.Middle => (size.rows.count - innerH) / 2
        case VerticalAlignment.Bottom => size.rows.count - innerH
      val childArea = Viewport(Columns(innerW), Rows(innerH))
      val child = layout(childArea, theme)
      val shifted = child
        .translate(Columns(dx), Rows(dy))
        .clipRegions(Rect(Point(Columns(dx), Rows(dy)), childArea))
      shifted.copy(
        inspectFor = drawing =>
          Vector(
            RawLayoutNode(
              kind = NodeKind.Align,
              label = None,
              identity = NodeIdentity.Passive(None),
              assigned = Rect.atOrigin(size),
              intrinsic = wanted,
              children = shifted.inspectFor(drawing)
            )
          ),
        draw = focus =>
          val lines = child.draw(focus).lines
          val blank = Line.plain("")
          val topPad = Vector.fill(dy)(blank)
          val body = lines.map { line =>
            val shiftedLine = if dx == 0 then line else Line.plain(" " * dx) ++ line
            shiftedLine.clip(size.columns)
          }
          Block(topPad ++ body).fit(size)
      )
    ,
    LayoutSpec(),
    (available, theme) => measure(available, theme)
  )

  def withTheme(theme: Theme): View[M] = new View(
    (size, _) =>
      val child = layout(size, theme)
      child.copy(
        draw = focus => child.draw(focus).resolve(theme),
        portals = child.portals.map(_.withTheme(theme))
      )
    ,
    spec,
    (available, _) => measure(available, theme)
  )

  /** Paint the entire assigned rectangle. Inner backgrounds and explicit colors win. */
  def surface(role: Role): View[M] = new View(
    (size, theme) =>
      val local = theme.copy(normal = theme.style(role))
      val child = layout(size, local)
      child.copy(draw = focus =>
        val lines = child.draw(focus).lines
        Block(Vector.tabulate(size.rows.count) { row =>
          lines
            .lift(row)
            .getOrElse(Line.plain(""))
            .pad(size.columns)
            .resolve(local)
            .mapStyle(span => local.normal ++ span.style)
        }))
    ,
    spec,
    measureFn
  )

  private[app] def decorated(role: Role): View[M] = new View(
    (size, theme) =>
      if theme.roles.contains(role) then surface(role).layout(size, theme)
      else layout(size, theme),
    spec,
    measureFn
  )

  /** Prefix every descendant control and hit-region ID without string-delimiter collisions. */
  def scope(prefix: Id): View[M] = new View(
    (size, theme) =>
      val child = layout(size, theme)
      Layout(
        child.bindings.map(_.scope(prefix)),
        drawing => child.draw(drawing.stripScope(prefix)),
        child.routing,
        drawing => child.regionsFor(drawing.stripScope(prefix)).map(_.scope(prefix)),
        child.backdrop,
        drawing => child.anchorsFor(drawing.stripScope(prefix)).map((id, r) => (prefix / id) -> r),
        child.portals.map(_.scope(prefix)),
        drawing => child.toastsFor(drawing.stripScope(prefix)),
        drawing =>
          Vector(
            RawLayoutNode(
              kind = NodeKind.Scope,
              label = None,
              identity = NodeIdentity.Passive(Some(prefix)),
              assigned = Rect.atOrigin(size),
              intrinsic = measure(size, theme),
              children = child.inspectFor(drawing.stripScope(prefix)).map(_.scope(prefix))
            )
          ),
        child.activeBindingsFor.map(fn => d => fn(d.stripScope(prefix)).map(_.scope(prefix)))
      )
    ,
    spec,
    measureFn
  )

  /** Register this view's visible bounds as a popover anchor under `id`, overriding any descendant
    * anchor with the same `id` so `control(id).anchor(id)` does not self-conflict.
    */
  def anchor(id: Id): View[M] = new View(
    (size, theme) =>
      val child = layout(size, theme)
      val bounds = Rect.atOrigin(size)
      if bounds.isEmpty then child
      else
        child.copy(anchorsFor =
          drawing => (id -> bounds) +: child.anchorsFor(drawing).filterNot(_._1 == id)
        )
    ,
    spec,
    measureFn
  )

  /** Hoist a modal popover anchored to `anchorId` to the root viewport, flipping automatically when
    * the preferred edge overflows and falling back to centered placement if hidden.
    */
  def popover[N >: M](
      anchorId: Id,
      popup: View[N],
      limit: Viewport,
      placement: Placement = Placement.BelowStart,
      onBackdrop: Option[N] = None,
      gap: PopoverGap = PopoverGap.zero
  ): View[N] = new View(
    (size, theme) =>
      val base = layout(size, theme)
      base.copy(portals =
        base.portals :+ Portal(anchorId, popup, limit, placement, gap, onBackdrop)
      )
    ,
    spec,
    measureFn
  )

  /** Layer non-modal toast notifications in a viewport corner above resolved popovers without
    * trapping keyboard focus or obstructing background clicks outside the toasts.
    */
  def withToasts[N >: M](
      stack: ToastStack,
      corner: ToastCorner = ToastCorner.TopRight,
      onDismiss: Option[ToastId => N] = None
  ): View[N] = new View(
    (size, theme) =>
      val base = layout(size, theme)
      val rect = Rect.atOrigin(size)
      if stack.isEmpty || rect.isEmpty then base
      else
        val overlay = ToastOverlay(stack, corner, onDismiss, theme, rect)
        base.copy(toastsFor = drawing => base.toastsFor(drawing) :+ overlay)
    ,
    spec,
    measureFn
  )

  /** A modal owns all routing, including unhandled keys and empty viewports. */
  def modal: View[M] = focusTrap(None)

  /** Trap keyboard traversal and pointer routing inside this subtree until removed. */
  def focusTrap: View[M] = focusTrap(None)

  /** Trap keyboard traversal and pointer routing, optionally dismissing on backdrop clicks. */
  def focusTrap[N >: M](onBackdrop: Option[N]): View[N] =
    new View(
      (size, theme) =>
        val child = layout(size, theme)
        child.copy(
          routing = child.routing.over(Routing.Normal),
          backdrop = onBackdrop.orElse(child.backdrop)
        )
      ,
      spec,
      measureFn
    )

  /** Center a modal within the available space, retaining styled cells outside its rectangle. */
  def overlay[N >: M](top: View[N], limit: Viewport, onBackdrop: Option[N] = None): View[N] =
    overlayAt(top, limit, None, onBackdrop)

  private[app] def overlayAt[N >: M](
      top: View[N],
      limit: Viewport,
      anchor: Option[(Columns, Rows)],
      onBackdrop: Option[N] = None,
      extraRegions: Vector[HitRegion[N]] = Vector.empty
  ): View[N] = new View(
    (size, theme) =>
      val base = layout(size, theme)
      View.overlayLayout(base, size, theme, top, limit, anchor, onBackdrop, extraRegions)
    ,
    spec,
    measureFn
  )

  /** Handle keys left unclaimed by the focused child, before app shortcuts. */
  def shortcuts[N >: M](keys: Shortcut[N]*): View[N] = new View(
    (size, theme) =>
      val child = layout(size, theme)
      if child.routing != Routing.Normal then child
      else
        child.copy(bindings = child.bindings.map { binding =>
          binding.copy(keys = binding.keys ++ keys)
        })
    ,
    spec,
    measureFn
  )

  /** Reserve the last row for shortcuts on the focused control followed by application hints. */
  def withHints(global: Shortcut[?]*): View[M] = new View(
    (size, theme) =>
      if size.rows.count < 2 then layout(size, theme)
      else
        val rows = size.rows.count - 1
        val childArea = size.copy(rows = Rows(rows))
        val child = layout(childArea, theme).clipRegions(Rect.atOrigin(childArea))
        child.copy(draw = focus =>
          val local = child.targets.find(b => focus.active.contains(b.id)).toVector.flatMap(_.keys)
          val keys =
            if child.routing == Routing.Normal && child.portals.isEmpty then local ++ global
            else local
          val line = Shortcut.row(keys, theme, size.columns)
          Block(child.draw(focus).lines.padTo(rows, Line.plain("")) :+ line))
    ,
    LayoutSpec(),
    (available, theme) =>
      val inner = measure(available.copy(rows = Rows((available.rows.count - 1).max(0))), theme)
      Viewport(inner.columns, Rows((inner.rows.count.toLong + 1L).min(Int.MaxValue.toLong).toInt))
  )

  /** Mark the active panel even when color is disabled. */
  def panel(title: String): View[M] = frame(title, View.Frame.Panel).decorated(Role.Panel)

  private[app] def dialogFrame(title: String): View[M] =
    frame(title, View.Frame.Dialog).decorated(Role.Dialog)

  /** Collapse the border when it would leave no content cells. */
  def border(title: String): View[M] = frame(title, View.Frame.Border)

  private def frame(title: String, kind: View.Frame): View[M] = new View(
    (size, theme) =>
      val width = size.columns.count
      val height = size.rows.count
      if width < 3 || height < 3 then layout(size, theme)
      else
        val inner = Viewport(Columns(width - 2), Rows(height - 2))
        val child = layout(inner, theme)
        val shifted = child
          .translate(Columns(1), Rows(1))
          .clipRegions(Rect(Point(Columns(1), Rows(1)), inner))
        val frameKind = kind match
          case View.Frame.Panel => NodeKind.Panel
          case View.Frame.Border => NodeKind.Border
          case View.Frame.Dialog => NodeKind.Dialog
        val cleanTitle = PrintableCells.sanitize(title)
        shifted.copy(
          inspectFor = drawing =>
            Vector(
              RawLayoutNode(
                kind = frameKind,
                label = Option.when(cleanTitle.value.nonEmpty)(cleanTitle),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = measure(size, theme),
                children = shifted.inspectFor(drawing)
              )
            ),
          draw = focus =>
            val body = child.draw(focus).lines
            val hot =
              kind == View.Frame.Panel && focus.active.exists(id =>
                child.targets.exists(_.id == id)
              )
            val dialog = kind == View.Frame.Dialog
            val rule =
              if dialog then Role.DialogFrame else if hot then Role.FocusFrame else Role.Frame
            val label =
              if dialog then Role.DialogTitle else if hot then Role.FocusTitle else Role.Title
            val accent = theme.style(rule, if hot then Tone.Active else Tone.Hint)
            val heading = theme.style(label, if hot then Tone.Active else Tone.Heading)
            val borders = theme.borders
            def glyph(g: BorderGlyph) = Line.border(g, accent)
            val edge = glyph(borders.vertical)
            val mark = if hot then Line.styled("*", accent) else glyph(borders.top.horizontal)
            val captionBudget = Columns((width - 3).max(0))
            val captionLine = Line.styled(" " + title + " ", heading).clip(captionBudget)
            val fillWidth = Columns((captionBudget.count - captionLine.width.count).max(0))
            val top = glyph(borders.top.left) ++ mark ++ captionLine ++
              Line.border(borders.top.horizontal, accent, fillWidth) ++ glyph(borders.top.right)
            val bottom = glyph(borders.bottom.left) ++
              Line.border(borders.bottom.horizontal, accent, inner.columns) ++ glyph(
                borders.bottom.right
              )
            val lines = Vector.tabulate(inner.rows.count)(i =>
              edge ++ body.lift(i).getOrElse(Line.plain("")).pad(inner.columns) ++ edge
            )
            Block((top +: lines) :+ bottom)
        )
      end if
    ,
    if kind == View.Frame.Panel then LayoutSpec() else View.shiftSpec(spec, Columns(2), Rows(2)),
    (available, theme) =>
      val innerAvail = Viewport(
        Columns((available.columns.count - 2).max(0)),
        Rows((available.rows.count - 2).max(0))
      )
      val innerM = measure(innerAvail, theme)
      val titleWidth = Line.plain(" " + title + " ").width.count + 1
      Viewport(
        Columns((innerM.columns.count.max(titleWidth).toLong + 2L).min(Int.MaxValue.toLong).toInt),
        Rows((innerM.rows.count.toLong + 2L).min(Int.MaxValue.toLong).toInt)
      )
  )
end View

object View:
  private enum Frame:
    case Panel, Border, Dialog

  private[app] object AxisExtents:
    opaque type IntrinsicExtent = Long
    object IntrinsicExtent:
      def apply(cells: Int): IntrinsicExtent = cells.toLong.max(0L)
      extension (e: IntrinsicExtent) def cells: Long = e

    opaque type AvailableExtent = Long
    object AvailableExtent:
      def apply(cells: Int): AvailableExtent = cells.toLong.max(0L)
      extension (e: AvailableExtent) def cells: Long = e

  export AxisExtents.{IntrinsicExtent, AvailableExtent}

  private[app] def shiftSpec(
      spec: LayoutSpec,
      extraWidth: Columns,
      extraHeight: Rows
  ): LayoutSpec =
    def shiftAxis[D](
        axis: AxisSpec[D],
        extra: D,
        unwrap: D => Int,
        wrap: Int => D
    ): AxisSpec[D] =
      val delta = unwrap(extra).toLong
      def add(d: D): D = wrap((unwrap(d).toLong + delta).min(Int.MaxValue.toLong).toInt)
      val nextSizing = axis.sizing.map {
        case Sizing.Fixed(d) => Sizing.Fixed(add(d))
        case other => other
      }
      AxisSpec(nextSizing, axis.min.map(add), axis.max.map(add))
    LayoutSpec(
      width = shiftAxis(spec.width, extraWidth, _.count, Columns.apply),
      height = shiftAxis(spec.height, extraHeight, _.count, Rows.apply)
    )
  end shiftSpec

  private[app] def measureAxis[D](
      axis: AxisSpec[D],
      intrinsic: IntrinsicExtent,
      available: AvailableExtent,
      unwrap: D => Int
  ): FlexSolver.Extent =
    val target: FlexSolver.Extent = axis.sizing match
      case Some(Sizing.Fixed(d)) => FlexSolver.Extent(unwrap(d))
      case Some(Sizing.Percent(p)) =>
        FlexSolver.Extent(((available.cells * p.value.toLong) / 100L).toInt)
      case _ => FlexSolver.Extent(intrinsic.cells.min(Int.MaxValue.toLong).toInt)
    val bounds = FlexSolver.Bounds(
      min = axis.min.fold(FlexSolver.Extent.zero)(d => FlexSolver.Extent(unwrap(d))),
      max = axis.max.map(d => FlexSolver.Extent(unwrap(d)))
    )
    bounds.clamp(target)
  end measureAxis

  def withTheme[M](theme: Theme)(child: View[M]): View[M] = child.withTheme(theme)

  def themed[M](choose: Theme => View[M]): View[M] =
    new View(
      (size, theme) => choose(theme).layout(size, theme),
      LayoutSpec(),
      (available, theme) => choose(theme).measure(available, theme)
    )

  def styled(raw: String, style: Style): View[Nothing] =
    val rendered = Line.styled(raw, style)
    val label = PrintableCells.sanitize(raw)
    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ => Block(Vector(rendered)).fit(size),
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = Option.when(label.value.nonEmpty)(label),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(rendered.width, Rows(1))
              )
            )
        ),
      LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(1))))),
      (_, _) => Viewport(rendered.width, Rows(1))
    )
  end styled

  /** Resolve breakpoints against the actual space assigned to this subtree. */
  def responsive[M](choose: Viewport => View[M]): View[M] =
    new View(
      (size, theme) => choose(size).layout(size, theme),
      LayoutSpec(),
      (available, theme) => choose(available).measure(available, theme)
    )

  def canvas(draw: Viewport => Block): View[Nothing] =
    new View((size, _) =>
      Layout(
        Vector.empty,
        _ => draw(size).fit(size),
        inspectFor = _ =>
          Vector(
            RawLayoutNode(
              kind = NodeKind.Leaf,
              label = None,
              identity = NodeIdentity.Passive(None),
              assigned = Rect.atOrigin(size),
              intrinsic = size
            )
          )
      )
    )

  /** Render an existing pre-built block with exact intrinsic dimensions. */
  def block(content: Block): View[Nothing] =
    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ => content.fit(size),
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = None,
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = content.size
              )
            )
        ),
      LayoutSpec(height = AxisSpec(Some(Sizing.Fit))),
      (_, _) => content.size
    )

  /** Flexible empty space that absorbs leftover extent in stacks without claiming intrinsic space.
    */
  val spacer: View[Nothing] =
    new View(
      (_, _) => Layout(Vector.empty, _ => Block.empty),
      LayoutSpec(),
      (_, _) => Viewport(Columns(0), Rows(0))
    )

  def text(raw: String, tone: Tone = Tone.Normal): View[Nothing] =
    val rendered = Line.plain(raw, tone)
    val label = PrintableCells.sanitize(raw)
    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ => Block(Vector(rendered)).fit(size),
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = Option.when(label.value.nonEmpty)(label),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(rendered.width, Rows(1))
              )
            )
        ),
      LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(1))))),
      (_, _) => Viewport(rendered.width, Rows(1))
    )
  end text

  /** Single styled line with alignment and overflow policy. */
  def line(
      value: Line,
      overflow: Overflow = Overflow.Clip,
      align: Alignment = Alignment.Left
  ): View[Nothing] =
    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ => Block(Vector(value.align(size.columns, align, overflow))).fit(size),
          inspectFor = _ =>
            val lbl = PrintableCells.sanitize(value.text)
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = Option.when(lbl.value.nonEmpty)(lbl),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(value.width, Rows(1))
              )
            )
        ),
      LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(1))))),
      (_, _) => Viewport(value.width, Rows(1))
    )

  /** Multiline paragraph supporting explicit line breaks, width-aware wrapping and alignment. */
  def paragraph(
      raw: String,
      wrap: Wrap = Wrap.Word,
      tone: Tone = Tone.Normal,
      align: Alignment = Alignment.Left
  ): View[Nothing] =
    val paragraphs = raw.replace("\r\n", "\n").split("\n", -1).toVector.map(Line.plain(_, tone))
    richText(paragraphs, wrap, align)

  /** Multiline styled lines wrapped to available width with horizontal alignment. */
  def richText(
      lines: Vector[Line],
      wrap: Wrap = Wrap.Word,
      align: Alignment = Alignment.Left
  ): View[Nothing] =
    def renderWrapped(width: Columns): Vector[Line] =
      if width.count == 0 then Vector.empty
      else if wrap == Wrap.NoWrap then lines
      else lines.flatMap(_.wrap(width, wrap))

    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ =>
            val wrapped = renderWrapped(size.columns)
            val aligned =
              if align == Alignment.Left then wrapped
              else wrapped.map(_.align(size.columns, align))
            Block(aligned).fit(size)
          ,
          inspectFor = _ =>
            val wrapped =
              if wrap == Wrap.NoWrap then lines
              else renderWrapped(size.columns)
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = None,
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Block(wrapped).size
              )
            )
        ),
      LayoutSpec(height = AxisSpec(Some(Sizing.Fit))),
      (available, _) =>
        val wrapped =
          if wrap == Wrap.NoWrap then lines
          else renderWrapped(available.columns)
        Block(wrapped).size
    )
  end richText

  /** Only the focused control's handler is consulted for input. */
  def control[M](id: Id)(handle: Key => Option[M])(draw: (Viewport, Focus) => Block): View[M] =
    interactiveControl(id)(handle = handle)(draw = draw)

  /** Focusable control accepting both keyboard input and control-local pointer events. */
  def clickableControl[M](id: Id)(
      handle: Key => Option[M],
      onMouse: (MouseEvent, Point) => Option[M]
  )(draw: (Viewport, Focus) => Block): View[M] =
    interactiveControl(id)(
      handle = handle,
      onMouse = (_, ev, local, _, _) => onMouse(ev, local)
    )(draw = draw)

  private[app] def interactiveControl[M](id: Id)(
      handle: Key => Option[M],
      onPaste: PasteText => Option[M] = (_: PasteText) => None,
      onMouse: (Viewport, MouseEvent, Point, Rect, Focus) => Option[M] =
        (_: Viewport, _: MouseEvent, _: Point, _: Rect, _: Focus) => None,
      backdrop: Option[M] = None,
      capture: PointerCapture = PointerCapture.None,
      measure: (Viewport, Theme) => Viewport = (size, _) => size
  )(draw: (Viewport, Focus) => Block): View[M] =
    new View(
      (size, theme) =>
        val visible = size.columns.count > 0 && size.rows.count > 0
        val bounds = Rect.atOrigin(size)
        Layout(
          Option.when(visible)(Binding(id, handle, onPaste = onPaste, rect = bounds)).toVector,
          drawing =>
            draw(size, if drawing.active.contains(id) then Focus.Active else Focus.Inactive)
              .fit(size),
          Routing.Normal,
          _ =>
            Option
              .when(visible)(
                HitRegion(
                  HitTarget.Control(id, PressFocus.Focus, capture),
                  bounds,
                  bounds,
                  Point.zero,
                  (ev, local, ref, focus) => onMouse(size, ev, local, ref, focus)
                )
              )
              .toVector,
          backdrop,
          _ => Option.when(visible)(id -> bounds).toVector,
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Control,
                label = None,
                identity = NodeIdentity.Focusable(id),
                assigned = bounds,
                intrinsic = measure(size, theme)
              )
            )
        )
      ,
      LayoutSpec(),
      measure
    )

  /** Single-pass modal overlay over an already-evaluated `base` layout (no double layout pass). */
  private[app] def overlayLayout[M](
      base: Layout[M],
      size: Viewport,
      theme: Theme,
      top: View[M],
      limit: Viewport,
      anchor: Option[(Columns, Rows)],
      onBackdrop: Option[M] = None,
      extraRegions: Vector[HitRegion[M]] = Vector.empty,
      overlayKind: NodeKind = NodeKind.Overlay
  ): Layout[M] =
    val paintedBase = Feedback.applyToastsDynamic(base, base.toastsFor)
    val width = size.columns.count.min(limit.columns.count)
    val height = size.rows.count.min(limit.rows.count)
    val x =
      anchor.fold((size.columns.count - width) / 2)(_._1.count.min(size.columns.count - width))
    val y = anchor.fold((size.rows.count - height) / 2)(_._2.count.min(size.rows.count - height))
    val aboveArea = Viewport(Columns(width), Rows(height))
    val aboveRect = Rect(Point(Columns(x), Rows(y)), aboveArea)
    val above = top.layout(aboveArea, theme)
    val shifted = above
      .translate(Columns(x), Rows(y))
      .clipRegions(aboveRect)
    val shield = Option.when(!aboveRect.isEmpty)(
      HitRegion[M](
        HitTarget.Anonymous,
        aboveRect,
        aboveRect,
        Point.zero,
        (_, _, _, _) => None
      )
    )
    shifted.copy(
      routing = above.routing.overlayOn(paintedBase.routing),
      regionsFor = drawing =>
        val baseLayer = paintedBase
          .regionsFor(drawing.background(paintedBase.routing))
          .foldLeft(LayerDepth.parse(paintedBase.routing.depth).getOrElse(LayerDepth.base))(
            (acc, r) => if r.layer.depth > acc.depth then r.layer else acc
          )
          .next
        ((shield.toVector ++ shifted.regionsFor(drawing)) ++ extraRegions).map(
          _.shiftLayer(baseLayer)
        )
      ,
      backdrop = onBackdrop.orElse(above.backdrop),
      portals = above.portals,
      inspectFor = drawing =>
        val bgDraw = drawing.background(paintedBase.routing)
        val baseNodes = paintedBase.inspectFor(bgDraw)
        val baseMax = baseNodes.foldLeft(
          LayerDepth.parse(paintedBase.routing.depth).getOrElse(LayerDepth.base)
        )((acc, n) =>
          val m = n.maxLayer
          if m.depth > acc.depth then m else acc
        )
        val nextLayer = baseMax.next
        val aboveNodes = shifted.inspectFor(drawing).map(_.shiftLayer(nextLayer))
        val overlayNode = RawLayoutNode(
          kind = overlayKind,
          label = None,
          identity = NodeIdentity.Passive(None),
          assigned = aboveRect,
          intrinsic = top.measure(aboveArea, theme),
          layer = nextLayer,
          children = aboveNodes
        )
        baseNodes :+ overlayNode
      ,
      draw = focus =>
        val below = paintedBase.draw(focus.background(paintedBase.routing)).lines
        val lines = above.draw(focus).lines
        Block(Vector.tabulate(below.size.max(y + height)) { index =>
          val line = below.lift(index).getOrElse(Line.plain(""))
          if index < y || index >= y + height then line
          else
            val middle = lines.lift(index - y).getOrElse(Line.plain("")).pad(Columns(width))
            line.pad(Columns(x)) ++ middle ++ line.drop(Columns(x + width))
        })
    )
  end overlayLayout

  /** Resolve hoisted portals (such as `View.popover` and open `Kit.select`) up to depth 4,
    * preserving any root `ToastOverlay` layers so toasts remain painted and clickable on top.
    */
  private[app] def resolvePortals[M](
      raw: Layout[M],
      size: Viewport,
      theme: Theme,
      layerHints: Vector[Option[Id]]
  ): Layout[M] =
    @scala.annotation.tailrec
    def loop(
        current: Layout[M],
        savedToastsFor: Drawing => Vector[ToastOverlay[M]],
        depth: Int
    ): Layout[M] =
      if current.portals.isEmpty || depth >= 4 then
        val combined: Drawing => Vector[ToastOverlay[M]] =
          drawing => current.toastsFor(drawing) ++ savedToastsFor(drawing)
        Feedback.applyToastsDynamic(current.copy(portals = Vector.empty), combined)
      else
        val hint = layerHints.lift(depth).flatten
        val layerDraw = Drawing(Vector(hint), Focus.Active)
        val curToasts = current.toastsFor
        val curRouting = current.routing
        val allToastsFor: Drawing => Vector[ToastOverlay[M]] =
          drawing => savedToastsFor(drawing) ++ curToasts(drawing.background(curRouting))
        val layerAnchors = current.anchorsFor(layerDraw)
        val layerConflicts = current.conflicts
        def lookupAnchor(id: Id): Option[Rect] =
          if layerConflicts(id) then None
          else
            val found = layerAnchors.collect { case (aid, r) if aid == id => r }
            if found.size == 1 then found.headOption else None

        val portalsToResolve = current.portals
        val baseWithoutOverlays =
          current.copy(portals = Vector.empty, toastsFor = _ => Vector.empty)
        var acc = baseWithoutOverlays
        var nextPortals = Vector.empty[Portal[M]]
        var nextToastsFor = allToastsFor
        portalsToResolve.foreach { portal =>
          val placedOpt = lookupAnchor(portal.anchorId).map(a =>
            PopoverGeometry.place(a, portal.limit, size, portal.placement, portal.gap)
          )
          val (limit, anchorPos) = placedOpt match
            case Some(r) if !r.isEmpty => (r.size, Some(r.origin.column -> r.origin.row))
            case _ => (portal.limit, None)
          val overlaid = overlayLayout(
            acc,
            size,
            theme,
            portal.popup,
            limit,
            anchorPos,
            portal.onBackdrop,
            overlayKind = NodeKind.Popover
          )
          val ovToasts = overlaid.toastsFor
          val prevToasts = nextToastsFor
          nextPortals = nextPortals ++ overlaid.portals
          nextToastsFor = drawing => prevToasts(drawing) ++ ovToasts(drawing)
          acc = overlaid.copy(portals = Vector.empty, toastsFor = _ => Vector.empty)
        }
        loop(acc.copy(portals = nextPortals), nextToastsFor, depth + 1)
    end loop

    loop(raw, _ => Vector.empty, 0)
  end resolvePortals

  private[app] def hitRegions[M](
      draw: Viewport => Block,
      regions: Viewport => Vector[HitRegion[M]]
  ): View[M] =
    new View((size, _) =>
      Layout(
        Vector.empty,
        _ => draw(size).fit(size),
        Routing.Normal,
        _ => regions(size),
        inspectFor = _ =>
          Vector(
            RawLayoutNode(
              kind = NodeKind.Leaf,
              label = None,
              identity = NodeIdentity.Passive(None),
              assigned = Rect.atOrigin(size),
              intrinsic = size
            )
          )
      )
    )

  private[app] def contextualHitRegions[M](
      draw: (Viewport, Drawing) => Block,
      regions: (Viewport, Drawing) => Vector[HitRegion[M]]
  ): View[M] =
    new View((size, _) =>
      Layout(
        Vector.empty,
        drawing => draw(size, drawing).fit(size),
        Routing.Normal,
        drawing => regions(size, drawing),
        inspectFor = _ =>
          Vector(
            RawLayoutNode(
              kind = NodeKind.Leaf,
              label = None,
              identity = NodeIdentity.Passive(None),
              assigned = Rect.atOrigin(size),
              intrinsic = size
            )
          )
      )
    )

  /** Typed available axis budget for `View.zstack` layer resolution (unswappable with intrinsic or
    * the perpendicular axis).
    */
  final private[app] case class LayerAvailable[D](value: D)

  /** Typed intrinsic axis measurement for `View.zstack` layer resolution (unswappable with
    * available or the perpendicular axis).
    */
  final private[app] case class LayerIntrinsic[D](value: D)

  /** Closed typeclass restricting `View.zstack` axis resolution to typed `Columns` and `Rows`. */
  sealed private[app] trait AxisDimension[D]:
    def percentOf(p: Percent, available: LayerAvailable[D]): D
    def clamp(target: D, spec: AxisSpec[D], available: LayerAvailable[D]): D

  private[app] object AxisDimension:
    given AxisDimension[Columns] with
      def percentOf(p: Percent, available: LayerAvailable[Columns]): Columns =
        p.ofColumns(available.value)
      def clamp(
          target: Columns,
          spec: AxisSpec[Columns],
          available: LayerAvailable[Columns]
      ): Columns =
        val avail = available.value.count
        val lo = spec.min.fold(0)(_.count)
        val hi = spec.max.fold(avail)(_.count)
        Columns(target.count.max(lo).min(hi).min(avail))

    given AxisDimension[Rows] with
      def percentOf(p: Percent, available: LayerAvailable[Rows]): Rows =
        p.ofRows(available.value)
      def clamp(
          target: Rows,
          spec: AxisSpec[Rows],
          available: LayerAvailable[Rows]
      ): Rows =
        val avail = available.value.count
        val lo = spec.min.fold(0)(_.count)
        val hi = spec.max.fold(avail)(_.count)
        Rows(target.count.max(lo).min(hi).min(avail))
  end AxisDimension

  private[app] def resolveLayerExtent[D](
      axisSpec: AxisSpec[D],
      available: LayerAvailable[D],
      intrinsic: LayerIntrinsic[D]
  )(using dim: AxisDimension[D]): D =
    val target: D = axisSpec.sizing match
      case Some(Sizing.Fixed(n)) => n
      case Some(Sizing.Percent(p)) => dim.percentOf(p, available)
      case Some(Sizing.Fill(_)) => available.value
      case _ => intrinsic.value
    dim.clamp(target, axisSpec, available)

  /** Layer non-modal overlays over `base` without trapping keyboard focus, compositing each layer's
    * resolved rectangle with wide-Unicode cell boundary safety and viewport clamping.
    */
  def zstack[M](base: View[M], overlays: ZLayer[M]*): View[M] =
    val overlayVec = overlays.toVector
    if overlayVec.isEmpty then base
    else
      def resolveLayerArea(child: View[M], size: Viewport, theme: Theme): Viewport =
        val measured = child.measure(size, theme)
        val w = resolveLayerExtent(
          child.spec.width,
          LayerAvailable(size.columns),
          LayerIntrinsic(measured.columns)
        )
        val h = resolveLayerExtent(
          child.spec.height,
          LayerAvailable(size.rows),
          LayerIntrinsic(measured.rows)
        )
        Viewport(w, h)

      new View(
        (size, theme) =>
          val viewportRect = Rect.atOrigin(size)
          val baseLayout = base.layout(size, theme).clipRegions(viewportRect)
          val placedOverlays = overlayVec.map { layer =>
            val area = resolveLayerArea(layer.view, size, theme)
            val (dx, dy) = layer.origin match
              case LayerOrigin.Aligned(h, v) =>
                val x = h match
                  case Alignment.Left => 0
                  case Alignment.Center => (size.columns.count - area.columns.count) / 2
                  case Alignment.Right => (size.columns.count - area.columns.count).max(0)
                val y = v match
                  case VerticalAlignment.Top => 0
                  case VerticalAlignment.Middle => (size.rows.count - area.rows.count) / 2
                  case VerticalAlignment.Bottom => (size.rows.count - area.rows.count).max(0)
                (Columns(x), Rows(y))
              case LayerOrigin.Offset(pt) =>
                (
                  Columns(pt.column.count.min(size.columns.count)),
                  Rows(pt.row.count.min(size.rows.count))
                )
            val visibleRect = Rect(Point(dx, dy), area).intersect(viewportRect)
            val rawLayout = layer.view.layout(area, theme)
            val translated = rawLayout.translate(dx, dy).clipRegions(visibleRect)
            def clipBindings(binds: Vector[Binding[M]]): Vector[Binding[M]] =
              binds.flatMap { b =>
                val clamped = b.rect.intersect(visibleRect)
                Option.when(!clamped.isEmpty)(b.copy(rect = clamped))
              }
            val clippedLayout = translated.copy(
              bindings = clipBindings(translated.bindings),
              activeBindingsFor = translated.activeBindingsFor.map(fn => d => clipBindings(fn(d)))
            )
            (dx, dy, visibleRect, area, rawLayout, clippedLayout)
          }
          val allLayouts = baseLayout +: placedOverlays.map(_._6)
          val modal = allLayouts.reverseIterator.find(_.routing != Routing.Normal)
          val controls = modal.fold(allLayouts.flatMap(_.bindings))(_.bindings)
          val activeBindingsOpt: Option[Drawing => Vector[Binding[M]]] = modal match
            case Some(m) => m.activeBindingsFor
            case None =>
              if allLayouts.exists(_.activeBindingsFor.isDefined) then
                Some(drawing => allLayouts.flatMap(_.activeBindings(drawing)))
              else None
          val regionFn: Drawing => Vector[HitRegion[M]] = modal match
            case Some(m) => m.regionsFor
            case None => drawing => allLayouts.flatMap(_.regionsFor(drawing))
          val anchorFn: Drawing => Vector[(Id, Rect)] = modal match
            case Some(m) => m.anchorsFor
            case None => drawing => allLayouts.flatMap(_.anchorsFor(drawing))
          val portals = modal.fold(allLayouts.flatMap(_.portals))(_.portals)
          val toastFn: Drawing => Vector[ToastOverlay[M]] = modal match
            case Some(m) => m.toastsFor
            case None => drawing => allLayouts.flatMap(_.toastsFor(drawing))
          val inspectFn: Drawing => Vector[RawLayoutNode] = drawing =>
            val childNodes = allLayouts.flatMap { part =>
              val partDraw =
                if modal.forall(_ eq part) then drawing else drawing.background(part.routing)
              part.inspectFor(partDraw)
            }
            Vector(
              RawLayoutNode(
                kind = NodeKind.ZStack,
                label = None,
                identity = NodeIdentity.Passive(None),
                assigned = viewportRect,
                intrinsic = base.measure(size, theme),
                children = childNodes
              )
            )
          Layout(
            controls,
            active =>
              val baseDraw = baseLayout
                .draw(
                  if modal.forall(_ eq baseLayout) then active
                  else active.background(baseLayout.routing)
                )
                .resolve(theme)
              if size.columns.count == 0 || size.rows.count == 0 then Block.empty
              else
                val canvas = CellCanvas.fromBlock(baseDraw, size, theme.normal)
                placedOverlays.foreach { (dx, dy, visRect, area, rawLayout, clippedLayout) =>
                  if !visRect.isEmpty then
                    val layerDrawing =
                      if modal.forall(_ eq clippedLayout) then active
                      else active.background(clippedLayout.routing)
                    val lines = rawLayout.draw(layerDrawing).resolve(theme).lines
                    val blitW = visRect.width
                    var rowIdx = 0
                    val maxRows = visRect.height.count
                    while rowIdx < maxRows do
                      val srcLine =
                        lines
                          .lift(rowIdx)
                          .getOrElse(Line.plain(""))
                          .pad(area.columns)
                          .resolve(theme)
                      val srcRow = CellRow.fromLine(srcLine, area.columns, theme.normal)
                      canvas.blitRow(dx, Rows(dy.count + rowIdx), srcRow, blitW)
                      rowIdx += 1
                }
                canvas.toBlock
              end if
            ,
            modal.fold(Routing.Normal)(_.routing),
            regionFn,
            modal.flatMap(_.backdrop),
            anchorFn,
            portals,
            toastFn,
            inspectFn,
            activeBindingsOpt
          )
        ,
        base.spec,
        (available, theme) => base.measure(available, theme)
      )
    end if
  end zstack

  def row[M](children: View[M]*): View[M] =
    hstack()(children*)

  def column[M](children: View[M]*): View[M] =
    vstack()(children*)

  /** Arrange children horizontally with typed column gaps, justification and cross-axis alignment.
    */
  def hstack[M](
      gap: Columns = Columns(0),
      justify: Justify = Justify.Start,
      align: CrossAlign = CrossAlign.Stretch
  )(children: View[M]*): View[M] =
    split(Axis.Horizontal, FlexSolver.Gap.fromColumns(gap), justify, align, children.toVector)

  /** Arrange children vertically with typed row gaps, justification and cross-axis alignment. */
  def vstack[M](
      gap: Rows = Rows(0),
      justify: Justify = Justify.Start,
      align: CrossAlign = CrossAlign.Stretch
  )(children: View[M]*): View[M] =
    split(Axis.Vertical, FlexSolver.Gap.fromRows(gap), justify, align, children.toVector)

  /** Track sizing for `View.grid` and `View.gridWith`. Tracks override child extents. */
  enum Track[+D]:
    case Fixed(size: D)
    case Flex
    case Weighted(weight: Weight)
    case Percent(value: moonrockz.lander.tui.Percent)
    case Fit

  /** Place cells in row-major order. Tracks override child extents. Missing cells are blank, and
    * children beyond the last track are ignored.
    */
  def grid[M](columns: Vector[Track[Columns]], rows: Vector[Track[Rows]])(
      cells: View[M]*
  ): View[M] =
    gridWith(columns, rows, Columns(0), Rows(0))(cells*)

  /** Place cells in row-major order with typed column and row gaps and aligned `Track.Fit` tracks.
    */
  def gridWith[M](
      columns: Vector[Track[Columns]],
      rows: Vector[Track[Rows]],
      columnGap: Columns = Columns(0),
      rowGap: Rows = Rows(0)
  )(cells: View[M]*): View[M] =
    val items = cells.iterator
    val matrix: Vector[Vector[View[M]]] = rows.map { _ =>
      columns.map { _ =>
        items.nextOption().getOrElse(text("")).unconstrained
      }
    }

    def colSpecs(size: Viewport, theme: Theme): Vector[FlexSolver.Spec] =
      columns.zipWithIndex.map { (track, c) =>
        val b = FlexSolver.Bounds()
        track match
          case Track.Fixed(n) => FlexSolver.Spec.Exact(FlexSolver.Extent.fromColumns(n), b)
          case Track.Flex => FlexSolver.Spec.Flexible(Weight.one, b)
          case Track.Weighted(w) => FlexSolver.Spec.Flexible(w, b)
          case Track.Percent(p) =>
            FlexSolver.Spec.Exact(FlexSolver.Extent.fromColumns(p.ofColumns(size.columns)), b)
          case Track.Fit =>
            val intrinsic =
              matrix.iterator
                .map(row => row(c).measure(size, theme).columns.count)
                .maxOption
                .getOrElse(0)
            FlexSolver.Spec.Exact(FlexSolver.Extent(intrinsic), b)
      }

    def rowSpecs(
        size: Viewport,
        colWidths: Vector[Columns],
        theme: Theme
    ): Vector[FlexSolver.Spec] =
      rows.zipWithIndex.map { (track, r) =>
        val b = FlexSolver.Bounds()
        track match
          case Track.Fixed(n) => FlexSolver.Spec.Exact(FlexSolver.Extent.fromRows(n), b)
          case Track.Flex => FlexSolver.Spec.Flexible(Weight.one, b)
          case Track.Weighted(w) => FlexSolver.Spec.Flexible(w, b)
          case Track.Percent(p) =>
            FlexSolver.Spec.Exact(FlexSolver.Extent.fromRows(p.ofRows(size.rows)), b)
          case Track.Fit =>
            val intrinsic =
              matrix(r)
                .zip(colWidths)
                .iterator
                .map((cell, cw) => cell.measure(Viewport(cw, size.rows), theme).rows.count)
                .maxOption
                .getOrElse(0)
            FlexSolver.Spec.Exact(FlexSolver.Extent(intrinsic), b)
        end match
      }

    val colGap = FlexSolver.Gap.fromColumns(columnGap)
    val rGap = FlexSolver.Gap.fromRows(rowGap)

    val measureGrid: (Viewport, Theme) => Viewport = (available, theme) =>
      if columns.isEmpty || rows.isEmpty then Viewport(Columns(0), Rows(0))
      else
        val naturalColWidths = columns.zipWithIndex.map { (track, c) =>
          track match
            case Track.Fixed(n) => n.count
            case Track.Percent(p) => p.ofColumns(available.columns).count
            case _ =>
              matrix.iterator
                .map(row => row(c).measure(available, theme).columns.count)
                .maxOption
                .getOrElse(0)
        }
        val totalW = naturalColWidths.foldLeft(0L)(_ + _.toLong) +
          (columns.size - 1).max(0).toLong * columnGap.count.toLong
        val resolvedCols =
          FlexSolver
            .distribute(
              FlexSolver.Extent.fromColumns(available.columns),
              colGap,
              Justify.Start,
              colSpecs(available, theme)
            )
            .map(p => Columns(p.extent.toInt))
        val naturalRowHeights = rows.zipWithIndex.map { (track, r) =>
          track match
            case Track.Fixed(n) => n.count
            case Track.Percent(p) => p.ofRows(available.rows).count
            case _ =>
              matrix(r)
                .zip(resolvedCols)
                .iterator
                .map((cell, cw) => cell.measure(Viewport(cw, available.rows), theme).rows.count)
                .maxOption
                .getOrElse(0)
        }
        val totalH = naturalRowHeights.foldLeft(0L)(_ + _.toLong) +
          (rows.size - 1).max(0).toLong * rowGap.count.toLong
        Viewport(
          Columns(totalW.min(Int.MaxValue.toLong).toInt),
          Rows(totalH.min(Int.MaxValue.toLong).toInt)
        )

    new View(
      (size, theme) =>
        if columns.isEmpty || rows.isEmpty then Layout(Vector.empty, _ => Block.empty)
        else
          val colPlaces = FlexSolver.distribute(
            FlexSolver.Extent.fromColumns(size.columns),
            colGap,
            Justify.Start,
            colSpecs(size, theme)
          )
          val colWidths = colPlaces.map(p => Columns(p.extent.toInt))
          val rowPlaces = FlexSolver.distribute(
            FlexSolver.Extent.fromRows(size.rows),
            rGap,
            Justify.Start,
            rowSpecs(size, colWidths, theme)
          )
          val laidOut = rowPlaces.zipWithIndex.map { (rp, r) =>
            val tiles = colPlaces.zipWithIndex.map { (cp, c) =>
              val area = Viewport(Columns(cp.extent.toInt), Rows(rp.extent.toInt))
              val dx = Columns(cp.offset.cells)
              val dy = Rows(rp.offset.cells)
              val part = matrix(r)(c)
                .layout(area, theme)
                .translate(dx, dy)
                .clipRegions(Rect(Point(dx, dy), area))
              (cp, area, part)
            }
            (rp, tiles)
          }
          val flatLayouts = laidOut.flatMap(_._2.map(_._3))
          val modal = flatLayouts.reverseIterator.find(_.routing != Routing.Normal)
          val controls = modal.fold(flatLayouts.flatMap(_.bindings))(_.bindings)
          val regionFn: Drawing => Vector[HitRegion[M]] = modal match
            case Some(m) => m.regionsFor
            case None => drawing => flatLayouts.flatMap(_.regionsFor(drawing))
          val anchorFn: Drawing => Vector[(Id, Rect)] = modal match
            case Some(m) => m.anchorsFor
            case None => drawing => flatLayouts.flatMap(_.anchorsFor(drawing))
          val portals = modal.fold(flatLayouts.flatMap(_.portals))(_.portals)
          val toastFn: Drawing => Vector[ToastOverlay[M]] = modal match
            case Some(m) => m.toastsFor
            case None => drawing => flatLayouts.flatMap(_.toastsFor(drawing))
          Layout(
            controls,
            active =>
              val outRows = Vector.newBuilder[Line]
              var cursorY = 0
              laidOut.foreach { (rp, tiles) =>
                while cursorY < rp.offset.cells do
                  outRows += Line.plain("")
                  cursorY += 1
                val renderedTiles = tiles.map { (cp, area, part) =>
                  val block = part.draw(
                    if modal.forall(_ eq part) then active else active.background(part.routing)
                  )
                  (cp, area, block.lines)
                }
                var rowIdx = 0
                while rowIdx < rp.extent.toInt do
                  var line = Line.plain("")
                  var cursorX = 0
                  renderedTiles.foreach { (cp, area, lines) =>
                    if cp.offset.cells > cursorX then
                      line = line ++ Line.plain(" " * (cp.offset.cells - cursorX))
                      cursorX = cp.offset.cells
                    val cellLine = lines.lift(rowIdx).getOrElse(Line.plain("")).pad(area.columns)
                    line = line ++ cellLine
                    cursorX += cp.extent.toInt
                  }
                  outRows += line
                  rowIdx += 1
                  cursorY += 1
              }
              Block(outRows.result())
            ,
            modal.fold(Routing.Normal)(_.routing),
            regionFn,
            modal.flatMap(_.backdrop),
            anchorFn,
            portals,
            toastFn,
            drawing =>
              val childNodes = flatLayouts.flatMap { part =>
                val partDraw =
                  if modal.forall(_ eq part) then drawing else drawing.background(part.routing)
                part.inspectFor(partDraw)
              }
              Vector(
                RawLayoutNode(
                  kind = NodeKind.Grid,
                  label = None,
                  identity = NodeIdentity.Passive(None),
                  assigned = Rect.atOrigin(size),
                  intrinsic = measureGrid(size, theme),
                  children = childNodes
                )
              )
            ,
            modal match
              case Some(m) => m.activeBindingsFor
              case None =>
                if flatLayouts.exists(_.activeBindingsFor.isDefined) then
                  Some(drawing => flatLayouts.flatMap(_.activeBindings(drawing)))
                else None
          )
      ,
      LayoutSpec(),
      measureGrid
    )
  end gridWith

  private enum Axis:
    case Horizontal, Vertical

  private def buildSpec[D](
      axisSpec: AxisSpec[D],
      percentOf: Percent => FlexSolver.Extent,
      intrinsic: => FlexSolver.Extent,
      unwrap: D => Int
  ): FlexSolver.Spec =
    val bounds = FlexSolver.Bounds(
      min = axisSpec.min.fold(FlexSolver.Extent.zero)(d => FlexSolver.Extent(unwrap(d))),
      max = axisSpec.max.map(d => FlexSolver.Extent(unwrap(d)))
    )
    axisSpec.effective match
      case Sizing.Fixed(d) => FlexSolver.Spec.Exact(FlexSolver.Extent(unwrap(d)), bounds)
      case Sizing.Percent(p) => FlexSolver.Spec.Exact(percentOf(p), bounds)
      case Sizing.Fit => FlexSolver.Spec.Exact(intrinsic, bounds)
      case Sizing.Fill(w) => FlexSolver.Spec.Flexible(w, bounds)
  end buildSpec

  private def resolveCross[D](
      axisSpec: AxisSpec[D],
      crossTotal: FlexSolver.Extent,
      align: CrossAlign,
      percentOf: Percent => FlexSolver.Extent,
      intrinsic: => FlexSolver.Extent,
      unwrap: D => Int
  ): FlexSolver.Placement =
    val bounds = FlexSolver.Bounds(
      min = axisSpec.min.fold(FlexSolver.Extent.zero)(d => FlexSolver.Extent(unwrap(d))),
      max = axisSpec.max.map(d => FlexSolver.Extent(unwrap(d)))
    )
    val wanted: FlexSolver.Extent = axisSpec.sizing match
      case Some(Sizing.Fixed(d)) => FlexSolver.Extent(unwrap(d))
      case Some(Sizing.Percent(p)) => percentOf(p)
      case Some(Sizing.Fit) => intrinsic
      case Some(Sizing.Fill(_)) => crossTotal
      case None =>
        if align == CrossAlign.Stretch then crossTotal
        else intrinsic
    val clamped = bounds.clamp(wanted)
    val extent = FlexSolver.Extent(clamped.cells.min(crossTotal.cells).toInt)
    val offsetCells = align match
      case CrossAlign.Stretch | CrossAlign.Start => 0
      case CrossAlign.Center => (crossTotal.toInt - extent.toInt) / 2
      case CrossAlign.End => crossTotal.toInt - extent.toInt
    FlexSolver.Placement(FlexSolver.Offset(offsetCells), extent)
  end resolveCross

  private def split[M](
      axis: Axis,
      requestedGap: FlexSolver.Gap,
      justify: Justify,
      align: CrossAlign,
      children: Vector[View[M]]
  ): View[M] =
    def specsFor(size: Viewport, theme: Theme): Vector[FlexSolver.Spec] =
      children.map { child =>
        axis match
          case Axis.Horizontal =>
            buildSpec(
              child.spec.width,
              p => FlexSolver.Extent.fromColumns(p.ofColumns(size.columns)),
              FlexSolver.Extent.fromColumns(child.measure(size, theme).columns),
              _.count
            )
          case Axis.Vertical =>
            buildSpec(
              child.spec.height,
              p => FlexSolver.Extent.fromRows(p.ofRows(size.rows)),
              FlexSolver.Extent.fromRows(child.measure(size, theme).rows),
              _.count
            )
      }

    val measureSplit: (Viewport, Theme) => Viewport = (available, theme) =>
      if children.isEmpty then Viewport(Columns(0), Rows(0))
      else
        axis match
          case Axis.Vertical =>
            val measured = children.map { child =>
              val cross = resolveCross(
                child.spec.width,
                FlexSolver.Extent.fromColumns(available.columns),
                align,
                p => FlexSolver.Extent.fromColumns(p.ofColumns(available.columns)),
                FlexSolver.Extent.fromColumns(child.measure(available, theme).columns),
                _.count
              )
              child.measure(Viewport(Columns(cross.extent.toInt), available.rows), theme)
            }
            val maxW = measured.iterator.map(_.columns.count).maxOption.getOrElse(0)
            val sumH = measured.foldLeft(0L)(_ + _.rows.count.toLong) +
              (children.size - 1).max(0).toLong * requestedGap.cells.toLong
            Viewport(Columns(maxW), Rows(sumH.min(Int.MaxValue.toLong).toInt))
          case Axis.Horizontal =>
            val naturalW = children.foldLeft(0L)((acc, child) =>
              acc + child.measure(available, theme).columns.count.toLong
            ) + (children.size - 1).max(0).toLong * requestedGap.cells.toLong
            val placements = FlexSolver.distribute(
              FlexSolver.Extent.fromColumns(available.columns),
              requestedGap,
              justify,
              specsFor(available, theme)
            )
            val maxH = children
              .zip(placements)
              .iterator
              .map { (child, place) =>
                val w =
                  if place.extent.toInt > 0 then Columns(place.extent.toInt)
                  else available.columns
                child.measure(Viewport(w, available.rows), theme).rows.count
              }
              .maxOption
              .getOrElse(0)
            Viewport(Columns(naturalW.min(Int.MaxValue.toLong).toInt), Rows(maxH))

    new View(
      (size, theme) =>
        if children.isEmpty then Layout(Vector.empty, _ => Block.empty)
        else
          val total = axis match
            case Axis.Horizontal => FlexSolver.Extent.fromColumns(size.columns)
            case Axis.Vertical => FlexSolver.Extent.fromRows(size.rows)
          val placements =
            FlexSolver.distribute(total, requestedGap, justify, specsFor(size, theme))
          val parts = children.zip(placements).map { (child, place) =>
            axis match
              case Axis.Horizontal =>
                val colW = Columns(place.extent.toInt)
                val cross = resolveCross(
                  child.spec.height,
                  FlexSolver.Extent.fromRows(size.rows),
                  align,
                  p => FlexSolver.Extent.fromRows(p.ofRows(size.rows)),
                  FlexSolver.Extent.fromRows(child.measure(Viewport(colW, size.rows), theme).rows),
                  _.count
                )
                val area = Viewport(colW, Rows(cross.extent.toInt))
                val dx = Columns(place.offset.cells)
                val dy = Rows(cross.offset.cells)
                val part = child
                  .layout(area, theme)
                  .translate(dx, dy)
                  .clipRegions(Rect(Point(dx, dy), area))
                (place, cross.offset, area, part)
              case Axis.Vertical =>
                val rowH = Rows(place.extent.toInt)
                val cross = resolveCross(
                  child.spec.width,
                  FlexSolver.Extent.fromColumns(size.columns),
                  align,
                  p => FlexSolver.Extent.fromColumns(p.ofColumns(size.columns)),
                  FlexSolver.Extent.fromColumns(
                    child.measure(Viewport(size.columns, rowH), theme).columns
                  ),
                  _.count
                )
                val area = Viewport(Columns(cross.extent.toInt), rowH)
                val dx = Columns(cross.offset.cells)
                val dy = Rows(place.offset.cells)
                val part = child
                  .layout(area, theme)
                  .translate(dx, dy)
                  .clipRegions(Rect(Point(dx, dy), area))
                (place, cross.offset, area, part)
          }
          val modal = parts.reverseIterator.map(_._4).find(_.routing != Routing.Normal)
          val controls = modal.fold(parts.flatMap(_._4.bindings))(_.bindings)
          val regionFn: Drawing => Vector[HitRegion[M]] = modal match
            case Some(m) => m.regionsFor
            case None => drawing => parts.flatMap(_._4.regionsFor(drawing))
          val anchorFn: Drawing => Vector[(Id, Rect)] = modal match
            case Some(m) => m.anchorsFor
            case None => drawing => parts.flatMap(_._4.anchorsFor(drawing))
          val portals = modal.fold(parts.flatMap(_._4.portals))(_.portals)
          val toastFn: Drawing => Vector[ToastOverlay[M]] = modal match
            case Some(m) => m.toastsFor
            case None => drawing => parts.flatMap(_._4.toastsFor(drawing))
          Layout(
            controls,
            active =>
              val rendered = parts.map { (place, crossOff, area, part) =>
                val block = part.draw(
                  if modal.forall(_ eq part) then active else active.background(part.routing)
                )
                (place, crossOff, area, block.lines)
              }
              axis match
                case Axis.Vertical =>
                  val out = Vector.newBuilder[Line]
                  var cursorY = 0
                  rendered.foreach { (place, xOff, area, lines) =>
                    while cursorY < place.offset.cells do
                      out += Line.plain("")
                      cursorY += 1
                    val padded = lines.padTo(area.rows.count, Line.plain(""))
                    if xOff.cells == 0 && area.columns == size.columns then out ++= padded
                    else
                      val prefix =
                        if xOff.cells == 0 then None else Some(Line.plain(" " * xOff.cells))
                      padded.foreach { line =>
                        val clipped = line.clip(area.columns)
                        out += prefix.fold(clipped)(_ ++ clipped)
                      }
                    cursorY += area.rows.count
                  }
                  Block(out.result())
                case Axis.Horizontal =>
                  val height = rendered
                    .map { (_, yOff, _, lines) =>
                      if lines.isEmpty then 0 else yOff.cells + lines.size
                    }
                    .maxOption
                    .getOrElse(0)
                    .min(size.rows.count)
                  Block(Vector.tabulate(height) { rowIdx =>
                    var line = Line.plain("")
                    var cursorX = 0
                    rendered.foreach { (place, yOff, area, lines) =>
                      if place.offset.cells > cursorX then
                        line = line ++ Line.plain(" " * (place.offset.cells - cursorX))
                        cursorX = place.offset.cells
                      val localRow = rowIdx - yOff.cells
                      val cellLine =
                        if localRow >= 0 && localRow < area.rows.count then
                          lines.lift(localRow).getOrElse(Line.plain("")).pad(area.columns)
                        else Line.plain("").pad(area.columns)
                      line = line ++ cellLine
                      cursorX += place.extent.toInt
                    }
                    line
                  })
              end match
            ,
            modal.fold(Routing.Normal)(_.routing),
            regionFn,
            modal.flatMap(_.backdrop),
            anchorFn,
            portals,
            toastFn,
            drawing =>
              val childNodes = parts.flatMap { (_, _, _, part) =>
                val partDraw =
                  if modal.forall(_ eq part) then drawing else drawing.background(part.routing)
                part.inspectFor(partDraw)
              }
              val stackKind = axis match
                case Axis.Horizontal => NodeKind.HStack
                case Axis.Vertical => NodeKind.VStack
              Vector(
                RawLayoutNode(
                  kind = stackKind,
                  label = None,
                  identity = NodeIdentity.Passive(None),
                  assigned = Rect.atOrigin(size),
                  intrinsic = measureSplit(size, theme),
                  children = childNodes
                )
              )
            ,
            modal match
              case Some(m) => m.activeBindingsFor
              case None =>
                if parts.exists(_._4.activeBindingsFor.isDefined) then
                  Some(drawing => parts.flatMap(_._4.activeBindings(drawing)))
                else None
          )
      ,
      LayoutSpec(),
      measureSplit
    )
  end split
end View

enum Focus:
  case Active, Inactive
