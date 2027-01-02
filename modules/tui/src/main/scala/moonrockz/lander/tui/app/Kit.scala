package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** Controls emit application messages. Their selection and content belong to application state. */
object Kit:
  /** A passive, single-row menu strip. Opening it is an application command. */
  def menuBar[A, M](bar: MenuBar[A])(body: View[M]): View[M] =
    MenuView.closed(bar, body)

  /** A clickable menu strip that opens the clicked group directly via `onOpen`. */
  def menuBar[A, M](bar: MenuBar[A], onOpen: MenuBar.Open[A] => M)(body: View[M]): View[M] =
    MenuView.closed(bar, body, Some(onOpen))

  /** A clickable menu strip whose menu groups derive directly from the active focused control ID.
    */
  def menuBar[A, M](barFor: Option[Id] => MenuBar[A], onOpen: MenuBar.Open[A] => M)(
      body: View[M]
  ): View[M] =
    MenuView.closedContextual(barFor, body, Some(onOpen))

  /** An open menu takes focus until the caller handles the invoked command or dismissal. */
  def menuBar[A, M](id: Id, session: MenuBar.Open[A])(
      move: MenuBar.Open[A] => M,
      invoke: A => M,
      dismiss: => M
  )(body: View[M]): View[M] =
    MenuView.open(id, session, move, invoke, dismiss, body)

  /** Single-line modal draft with explicit commit, paste and cancellation. */
  def input[M](id: Id, draft: Input)(edit: Input => M, submit: String => M, dismiss: M): View[M] =
    View
      .themed { theme =>
        View
          .interactiveControl(id)(
            handle = {
              case Key.Enter => Some(submit(draft.text))
              case Key.Escape => Some(dismiss)
              case key =>
                val next = draft.edit(key)
                Option.when(next != draft)(edit(next))
            },
            onPaste = paste =>
              val next = draft.paste(paste)
              Option.when(next != draft)(edit(next))
            ,
            backdrop = Some(dismiss)
          )((size, _) => Block(Vector(draft.draw(size.columns, theme))))
      }
      .decorated(Role.Input)
      .height(Rows(1))
      .modal

  /** Scroll a styled document without losing the selection when the panel shrinks. */
  def viewer[M](id: Id, doc: Document)(change: Document => M): View[M] =
    View.responsive { area =>
      View.themed { theme =>
        def stepDoc(key: Key): Option[Document] =
          val end = (0 until 3).foldLeft(doc)((cur, _) => cur.handle(key, area).getOrElse(cur))
          Option.when(end != doc)(end)
        View.interactiveControl(id)(
          handle = key => doc.handle(key, area).map(change),
          onMouse = (_, ev, _, _, _) =>
            ev.action match
              case MouseAction.Wheel(WheelDirection.Up) => stepDoc(Key.Up).map(change)
              case MouseAction.Wheel(WheelDirection.Down) => stepDoc(Key.Down).map(change)
              case MouseAction.Wheel(WheelDirection.Left) => stepDoc(Key.Left).map(change)
              case MouseAction.Wheel(WheelDirection.Right) => stepDoc(Key.Right).map(change)
              case _ => None
        )((size, focus) => doc.draw(size, focus, theme))
      }
    }

  private enum ScrollBars:
    case None, Vertical, Horizontal, Both
    def vertical: Boolean = this == Vertical || this == Both
    def horizontal: Boolean = this == Horizontal || this == Both
    def withVertical: ScrollBars = if horizontal then Both else Vertical
    def withHorizontal: ScrollBars = if vertical then Both else Horizontal

  final private case class ScrollResolved(
      inner: Viewport,
      contentSize: Viewport,
      bars: ScrollBars
  )

  /** Scroll any composed view (static or interactive) along one or two axes with optional
    * proportional scrollbars, wheel scrolling, track paging and thumb dragging.
    */
  def scroll[M](
      id: Id,
      state: ScrollState,
      axes: ScrollAxes = ScrollAxes.Vertical,
      scrollbars: ScrollbarPolicy = ScrollbarPolicy.Auto
  )(content: View[M])(onScroll: ScrollState => M): View[M] =
    def resolve(size: Viewport, theme: Theme): ScrollResolved =
      def measureAt(inner: Viewport): Viewport =
        val first = content.measure(inner, theme)
        if axes.allowsHorizontal && first.columns.count > inner.columns.count then
          val wide = first.columns
          val second = content.measure(Viewport(wide, inner.rows), theme)
          Viewport(Columns(wide.count.max(second.columns.count)), second.rows)
        else if axes.allowsVertical && !axes.allowsHorizontal then
          Viewport(inner.columns, first.rows)
        else first

      val canV = axes.allowsVertical && size.columns.count >= 2
      val canH = axes.allowsHorizontal && size.rows.count >= 2
      val withInitV =
        if scrollbars == ScrollbarPolicy.Always && canV then ScrollBars.Vertical
        else ScrollBars.None
      val initial =
        if scrollbars == ScrollbarPolicy.Always && canH then withInitV.withHorizontal
        else withInitV

      @scala.annotation.tailrec
      def loop(bars: ScrollBars, pass: Int): ScrollResolved =
        val innerW = Columns((size.columns.count - (if bars.vertical then 1 else 0)).max(0))
        val innerH = Rows((size.rows.count - (if bars.horizontal then 1 else 0)).max(0))
        val inner = Viewport(innerW, innerH)
        val measured = measureAt(inner)
        val afterV =
          if !bars.vertical && scrollbars == ScrollbarPolicy.Auto && canV &&
            measured.rows.count > innerH.count
          then bars.withVertical
          else bars
        val next =
          if !afterV.horizontal && scrollbars == ScrollbarPolicy.Auto && canH &&
            measured.columns.count > innerW.count
          then afterV.withHorizontal
          else afterV
        if next == bars || pass >= 3 then ScrollResolved(inner, measured, bars)
        else loop(next, pass + 1)
      end loop

      loop(initial, 1)
    end resolve

    new View(
      (area, theme) =>
        if area.columns.count == 0 || area.rows.count == 0 then
          val zeroChild = content.layout(Viewport(Columns(0), Rows(0)), theme)
          Layout(
            Vector.empty,
            _ => Block.empty,
            zeroChild.routing,
            _ => Vector.empty,
            zeroChild.backdrop,
            _ => Vector.empty,
            zeroChild.portals,
            _ => Vector.empty
          )
        else
          val resolved = resolve(area, theme)
          val inner = resolved.inner
          val contentSize = resolved.contentSize
          val layoutSize = Viewport(
            Columns(
              if axes.allowsHorizontal then contentSize.columns.count.max(inner.columns.count)
              else inner.columns.count
            ),
            Rows(
              if axes.allowsVertical then contentSize.rows.count.max(inner.rows.count)
              else inner.rows.count
            )
          )
          val childLayout = content.layout(layoutSize, theme)
          val clampedState = state.clamp(axes, contentSize, inner)
          val clamped = clampedState.offset
          val maxOff = state.maxOffset(axes, contentSize, inner)
          val vMetrics =
            if resolved.bars.vertical then
              ScrollbarMetrics.vertical(inner.rows, contentSize, inner, clamped)
            else None
          val hMetrics =
            if resolved.bars.horizontal then
              ScrollbarMetrics.horizontal(inner.columns, contentSize, inner, clamped)
            else None

          def wheelHandler(ev: MouseEvent): Option[M] = ev.action match
            case MouseAction.Wheel(dir) =>
              state
                .handleWheel(dir, ev.modifiers, axes, contentSize, inner)
                .filter(_ != clampedState)
                .map(onScroll)
            case _ => None

          val vBarRegions: Vector[HitRegion[M]] = vMetrics.toVector.flatMap { m =>
            val trackRect = Rect(Point(inner.columns, Rows(0)), Viewport(Columns(1), inner.rows))
            val thumbRect = Rect(
              Point(inner.columns, Rows(m.start.value)),
              Viewport(Columns(1), Rows(m.size.value))
            )
            val track = HitRegion[M](
              HitTarget.Control(id.child("vtrack"), PressFocus.Preserve, PointerCapture.None),
              trackRect,
              trackRect,
              Point.zero,
              (ev, local, _, _) =>
                ev.action match
                  case MouseAction.Press(MouseButton.Left) =>
                    if local.row.count < m.start.value then
                      Some(onScroll(state.pageUp(axes, contentSize, inner)))
                    else if local.row.count >= m.start.value + m.size.value then
                      Some(onScroll(state.pageDown(axes, contentSize, inner)))
                    else None
                  case MouseAction.Wheel(_) => wheelHandler(ev)
                  case _ => None
            )
            val thumb = HitRegion[M](
              HitTarget.Control(id.child("vthumb"), PressFocus.Preserve, PointerCapture.Drag),
              thumbRect,
              trackRect,
              Point.zero,
              (ev, _, refRect, _) =>
                ev.action match
                  case MouseAction.Drag(MouseButton.Left) =>
                    val travel = (inner.rows.count - m.size.value).max(0)
                    val maxY = maxOff.y.count
                    if travel > 0 && maxY > 0 then
                      val signedRow = ev.position.row.count - refRect.y.count
                      val centered = (signedRow - m.size.value / 2).max(0).min(travel)
                      val nextY =
                        ((centered.toLong * maxY.toLong + travel.toLong / 2L) / travel.toLong).toInt
                          .max(0)
                          .min(maxY)
                      val next =
                        ScrollState(clamped.copy(y = Rows(nextY))).clamp(axes, contentSize, inner)
                      Option.when(next != clampedState)(onScroll(next))
                    else None
                  case MouseAction.Wheel(_) => wheelHandler(ev)
                  case _ => None
            )
            Vector(track, thumb)
          }

          val hBarRegions: Vector[HitRegion[M]] = hMetrics.toVector.flatMap { m =>
            val trackRect = Rect(Point(Columns(0), inner.rows), Viewport(inner.columns, Rows(1)))
            val thumbRect = Rect(
              Point(Columns(m.start.value), inner.rows),
              Viewport(Columns(m.size.value), Rows(1))
            )
            val track = HitRegion[M](
              HitTarget.Control(id.child("htrack"), PressFocus.Preserve, PointerCapture.None),
              trackRect,
              trackRect,
              Point.zero,
              (ev, local, _, _) =>
                ev.action match
                  case MouseAction.Press(MouseButton.Left) =>
                    if local.column.count < m.start.value then
                      Some(onScroll(state.pageLeft(axes, contentSize, inner)))
                    else if local.column.count >= m.start.value + m.size.value then
                      Some(onScroll(state.pageRight(axes, contentSize, inner)))
                    else None
                  case MouseAction.Wheel(_) => wheelHandler(ev)
                  case _ => None
            )
            val thumb = HitRegion[M](
              HitTarget.Control(id.child("hthumb"), PressFocus.Preserve, PointerCapture.Drag),
              thumbRect,
              trackRect,
              Point.zero,
              (ev, _, refRect, _) =>
                ev.action match
                  case MouseAction.Drag(MouseButton.Left) =>
                    val travel = (inner.columns.count - m.size.value).max(0)
                    val maxX = maxOff.x.count
                    if travel > 0 && maxX > 0 then
                      val signedCol = ev.position.column.count - refRect.x.count
                      val centered = (signedCol - m.size.value / 2).max(0).min(travel)
                      val nextX =
                        ((centered.toLong * maxX.toLong + travel.toLong / 2L) / travel.toLong).toInt
                          .max(0)
                          .min(maxX)
                      val next = ScrollState(clamped.copy(x = Columns(nextX)))
                        .clamp(axes, contentSize, inner)
                      Option.when(next != clampedState)(onScroll(next))
                    else None
                  case MouseAction.Wheel(_) => wheelHandler(ev)
                  case _ => None
            )
            Vector(track, thumb)
          }

          val interactive = childLayout.bindings.nonEmpty
          val innerRect = Rect.atOrigin(inner)
          def projectBinding(b: Binding[M]): Binding[M] =
            val ensured = clampedState
              .ensureVisible(b.rect.y, b.rect.height, axes, contentSize, inner)
              .ensureVisibleColumn(b.rect.x, b.rect.width, axes, contentSize, inner)
            val ensureMsg = Option.when(ensured != clampedState)(onScroll(ensured))
            // Project child rect into this scroll container's viewport space for outer containers.
            val vx = (b.rect.x.count.toLong - ensured.offset.x.count.toLong)
              .max(0L)
              .min(inner.columns.count.toLong)
              .toInt
            val vy = (b.rect.y.count.toLong - ensured.offset.y.count.toLong)
              .max(0L)
              .min(inner.rows.count.toLong)
              .toInt
            val vw = b.rect.width.count.min((inner.columns.count - vx).max(0))
            val vh = b.rect.height.count.min((inner.rows.count - vy).max(0))
            val visibleInScroll = !b.rect
              .intersect(
                Rect(Point(clamped.x, clamped.y), inner)
              )
              .isEmpty
            val nextVisibility =
              if b.visibility != BindingVisibility.Visible then b.visibility
              else if visibleInScroll then BindingVisibility.Visible
              else BindingVisibility.ScrolledOut
            b.copy(
              onFocus = ensureMsg.toVector ++ b.onFocus,
              fallback = key =>
                b.fallback(key)
                  .orElse(state.handlePage(key, axes, contentSize, inner).map(onScroll)),
              rect = Rect(Point(Columns(vx), Rows(vy)), Viewport(Columns(vw), Rows(vh))),
              visibility = nextVisibility
            )
          end projectBinding

          val bindings: Vector[Binding[M]] =
            if !interactive then
              Vector(
                Binding(
                  id,
                  key => state.handle(key, axes, contentSize, inner).map(onScroll),
                  rect = Rect.atOrigin(area)
                )
              )
            else childLayout.bindings.map(projectBinding)

          val activeBindingsOpt: Option[Drawing => Vector[Binding[M]]] =
            if !interactive then None
            else childLayout.activeBindingsFor.map(fn => d => fn(d).map(projectBinding))

          val regionsFn: Drawing => Vector[HitRegion[M]] =
            if !interactive then
              val viewportRegion = HitRegion[M](
                HitTarget.Control(id, PressFocus.Focus, PointerCapture.None),
                innerRect,
                innerRect,
                Point.zero,
                (ev, _, _, _) => wheelHandler(ev)
              )
              _ => (viewportRegion +: vBarRegions) ++ hBarRegions
            else
              val wheelRegion = HitRegion[M](
                HitTarget.Anonymous,
                innerRect,
                innerRect,
                Point.zero,
                (ev, _, _, _) => wheelHandler(ev)
              )
              drawing =>
                val childRegions = childLayout
                  .regionsFor(drawing)
                  .flatMap(_.scrollClip(clamped.x, clamped.y, inner))
                ((wheelRegion +: childRegions) ++ vBarRegions) ++ hBarRegions

          def scrollClipRect(rect: Rect): Option[Rect] =
            val x0 = rect.x.count.toLong - clamped.x.count.toLong
            val y0 = rect.y.count.toLong - clamped.y.count.toLong
            val x1 = x0 + rect.width.count.toLong
            val y1 = y0 + rect.height.count.toLong
            val cx0 = x0.max(0L)
            val cy0 = y0.max(0L)
            val cx1 = x1.min(inner.columns.count.toLong)
            val cy1 = y1.min(inner.rows.count.toLong)
            if cx1 <= cx0 || cy1 <= cy0 then None
            else
              Some(
                Rect(
                  Point(Columns(cx0.toInt), Rows(cy0.toInt)),
                  Viewport(Columns((cx1 - cx0).toInt), Rows((cy1 - cy0).toInt))
                )
              )
          end scrollClipRect

          val anchorsFn: Drawing => Vector[(Id, Rect)] = drawing =>
            val childAnchors = childLayout
              .anchorsFor(drawing)
              .flatMap((aid, r) => scrollClipRect(r).map(aid -> _))
            if interactive then childAnchors
            else (id -> Rect.atOrigin(area)) +: childAnchors.filterNot(_._1 == id)

          Layout(
            bindings,
            drawing =>
              val childFocus =
                if interactive then drawing else Drawing(Vector.empty, Focus.Inactive)
              val rendered = childLayout.draw(childFocus).lines
              val activeThumb =
                if interactive then
                  drawing.active.exists(a => childLayout.targets.exists(_.id == a))
                else drawing.active.contains(id)
              val sbTheme = theme.scrollbar
              val trackStyle = theme.roles
                .get(Role.ScrollbarTrack)
                .fold(theme.normal ++ sbTheme.trackStyle)(theme.normal ++ _)
              val thumbStyle = theme.roles
                .get(Role.ScrollbarThumb)
                .fold(
                  theme.normal ++ sbTheme.thumbStyle ++
                    (if activeThumb then theme.active else Style.default)
                )(theme.normal ++ _)
              val rows = Vector.tabulate(inner.rows.count) { r =>
                val line = rendered
                  .lift(clamped.y.count + r)
                  .getOrElse(Line.plain(""))
                  .drop(clamped.x)
                  .pad(inner.columns)
                vMetrics match
                  case None => line
                  case Some(m) =>
                    val active = r >= m.start.value && r < m.start.value + m.size.value
                    val cell =
                      if active then Line.border(sbTheme.thumbVertical, thumbStyle)
                      else Line.border(sbTheme.trackVertical, trackStyle)
                    line ++ cell
              }
              val bottom =
                if !resolved.bars.horizontal then Vector.empty
                else
                  val before = hMetrics.fold(0)(_.start.value)
                  val thumb = hMetrics.fold(inner.columns.count)(_.size.value)
                  val after = (inner.columns.count - before - thumb).max(0)
                  val hBar =
                    Line.border(sbTheme.trackHorizontal, trackStyle, Columns(before)) ++
                      Line.border(sbTheme.thumbHorizontal, thumbStyle, Columns(thumb)) ++
                      Line.border(sbTheme.trackHorizontal, trackStyle, Columns(after))
                  val full =
                    if resolved.bars.vertical then hBar ++ Line.border(sbTheme.corner, trackStyle)
                    else hBar
                  Vector(full)
              Block(rows ++ bottom)
            ,
            childLayout.routing,
            regionsFn,
            childLayout.backdrop,
            anchorsFn,
            childLayout.portals,
            drawing => childLayout.toastsFor(drawing).flatMap(_.clip(innerRect)),
            inspectFor = drawing =>
              val childFocus =
                if interactive then drawing else Drawing(Vector.empty, Focus.Inactive)
              val childNodes = childLayout
                .inspectFor(childFocus)
                .map(_.scrollClip(clamped.x, clamped.y, inner))
              val identity =
                if interactive then NodeIdentity.Passive(Some(id))
                else NodeIdentity.Focusable(id)
              Vector(
                RawLayoutNode(
                  kind = NodeKind.Scroll,
                  label = None,
                  identity = identity,
                  assigned = Rect.atOrigin(area),
                  intrinsic = contentSize,
                  children = childNodes
                )
              )
            ,
            activeBindingsFor = activeBindingsOpt
          )
        end if
      ,
      LayoutSpec(),
      (available, theme) => content.measure(available, theme)
    )
  end scroll

  def list[A, K, M](id: Id, model: Picker[A, K], mark: A => Mark = (_: A) => Mark.Clear)(
      draw: A => Line,
      change: Picker[A, K] => M,
      activate: A => M
  ): View[M] = View.responsive { area =>
    val row = model.cursor.count
    def startFor(height: Rows): Rows =
      Rows((row - height.count / 2).min(model.items.size - height.count))
    View.themed { theme =>
      def go(to: Rows) = model.current.map(_ => change(model.move(to)))
      View.interactiveControl(id)(
        handle = {
          case Key.Home | Key.Text('g') => go(Rows(0))
          case Key.End | Key.Text('G') => go(Rows(model.items.size - 1))
          case Key.PageUp => go(Rows(row - area.rows.count))
          case Key.PageDown => go(Rows(row + area.rows.count.min(model.items.size - row)))
          case Key.Up | Key.Text('k') => go(Rows(row - 1))
          case Key.Down | Key.Text('j') => go(Rows(row + 1))
          case Key.Enter => model.current.map(activate)
          case _ => None
        },
        onMouse = (size, ev, localPt, _, priorFocus) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) =>
              val idx = startFor(size.rows).count + localPt.row.count
              model.items.lift(idx).flatMap { item =>
                if priorFocus == Focus.Active && idx == row then Some(activate(item))
                else if idx != row then Some(change(model.move(Rows(idx))))
                else None
              }
            case MouseAction.Wheel(WheelDirection.Up) => go(Rows(row - 1))
            case MouseAction.Wheel(WheelDirection.Down) => go(Rows(row + 1))
            case _ => None
      ) { (size, focus) =>
        if model.items.isEmpty then Block.line("No matches", Tone.Hint)
        else
          val start = startFor(size.rows).count
          Block(model.items.slice(start, start + size.rows.count).zipWithIndex.map { (item, i) =>
            val cursor = Option.when(i + start == row)(focus)
            val state = RowState(cursor, mark(item))
            val tone = if cursor.isDefined then Tone.Active else Tone.Normal
            val line = Line.plain(state.prefix(size.columns), tone) ++ draw(item)
            val highlight = state.overlay(theme)
            if highlight == Style.default then line
            else
              line
                .pad(size.columns)
                .resolve(theme)
                .mapStyle(s => theme.normal ++ s.style ++ highlight)
          })
      }
    }
  }

  /** The active page owns its bindings. Use a stable control ID across pages to keep focus. */
  def tabs[A, M](id: Id, pages: Vector[A], selected: A)(
      label: A => String,
      change: A => M,
      body: A => View[M]
  ): View[M] =
    if pages.isEmpty then View.text("No pages", Tone.Hint)
    else
      val index = pages.indexOf(selected).max(0)
      val current = pages(index)
      val active = body(current)
      val page = new View[M]((area, theme) =>
        val child = active.layout(area, theme)
        if child.bindings.nonEmpty || child.routing != Routing.Normal || area.columns.count == 0 || area.rows.count == 0
        then child
        else
          child.copy(bindings =
            Vector(
              Binding(
                id,
                _ => None,
                rect = Rect.atOrigin(area),
                visibility = BindingVisibility.KeyboardOnly
              )
            )
          )
      ).shortcuts(
        Shortcut(
          Key.Text('['),
          "previous tab",
          change(pages(Math.floorMod(index - 1, pages.size)))
        ),
        Shortcut(Key.Text(']'), "next tab", change(pages((index + 1) % pages.size)))
      )
      View.responsive { size =>
        if size.rows.count < 2 then page
        else
          val header = View
            .themed { theme =>
              def tabLabels: Vector[Line] = pages.zipWithIndex.map { (item, i) =>
                if i == index then
                  Line.styled(
                    "[" + label(item) + "]",
                    theme.style(Role.MenuSelected, Tone.Active)
                  )
                else Line.styled(" " + label(item) + " ", theme.style(Role.Menu, Tone.Hint))
              }
              def startOffset(labels: Vector[Line], width: Columns): Columns =
                val before = labels.take(index).map(_.width.count).sum
                Columns((before + labels(index).width.count - width.count).min(before))

              View.hitRegions(
                area =>
                  val labels = tabLabels
                  val start = startOffset(labels, area.columns)
                  Block(Vector(labels.reduce(_ ++ _).drop(start)))
                ,
                area =>
                  val labels = tabLabels
                  val start = startOffset(labels, area.columns).count
                  val out = Vector.newBuilder[HitRegion[M]]
                  var cursor = 0
                  labels.zipWithIndex.foreach { (lbl, i) =>
                    val w = lbl.width.count
                    val visStart = (cursor - start).max(0)
                    val visEnd = (cursor + w - start).min(area.columns.count)
                    if visEnd > visStart then
                      val rect = Rect(
                        Point(Columns(visStart), Rows(0)),
                        Viewport(Columns(visEnd - visStart), Rows(1))
                      )
                      out += HitRegion(
                        HitTarget.Anonymous,
                        rect,
                        rect,
                        Point.zero,
                        (ev, _, _, _) =>
                          ev.action match
                            case MouseAction.Press(MouseButton.Left) => Some(change(pages(i)))
                            case _ => None
                      )
                    end if
                    cursor += w
                  }
                  out.result()
              )
            }
            .decorated(Role.Menu)
            .height(Rows(1))
          View.column(header, page)
      }

  /** Render the same shortcut declarations passed to View.shortcuts. */
  def hints(keys: Shortcut[?]*): View[Nothing] =
    View
      .themed(theme => View.canvas(size => Block(Vector(Shortcut.row(keys, theme, size.columns)))))
      .height(Rows(1))

  def button[M](id: Id, label: String, onPress: M): View[M] =
    val clean = PrintableCells.sanitize(label).value
    val naturalW = Line.plain(s"> [ $clean ]").width
    View
      .interactiveControl(id)(
        handle = {
          case Key.Enter | Key.Text(' ') => Some(onPress)
          case _ => None
        },
        onMouse = (_, ev, _, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) => Some(onPress)
            case _ => None
        ,
        measure = (_, _) => Viewport(naturalW, Rows(1))
      ) { (_, focus) =>
        if focus == Focus.Active then Block.line(s"> [ $clean ]", Tone.Active)
        else Block.line(s"  [ $clean ]")
      }
      .height(Rows(1))
  end button

  /** Keyboard- and mouse-accessible checkbox with typed `CheckState`. */
  def checkbox[M](id: Id, label: String, state: CheckState)(onToggle: CheckState => M): View[M] =
    Forms.checkbox(id, label, state)(onToggle)

  /** Keyboard- and mouse-accessible on/off switch with typed `ToggleState`. */
  def toggle[M](id: Id, label: String, state: ToggleState)(onToggle: ToggleState => M): View[M] =
    Forms.toggle(id, label, state)(onToggle)

  /** Exclusive option selector supporting vertical and scrolling horizontal layouts. */
  def radioGroup[A, M](
      id: Id,
      options: Vector[A],
      selected: A,
      orientation: Orientation = Orientation.Vertical
  )(label: A => String, onSelect: A => M): View[M] =
    Forms.radioGroup(id, options, selected, orientation)(label, onSelect)

  /** Single-choice dropdown with anchored portal popup when open and wheel pass-through when
    * closed.
    */
  def select[A, M](id: Id, options: Vector[A], state: SelectState[A])(
      label: A => String,
      change: SelectState[A] => M
  ): View[M] =
    Forms.select(id, options, state)(label, change)

  /** Multi-choice checkbox list with atomic cursor and membership transitions. */
  def multiSelect[A, M](id: Id, options: Vector[A], state: MultiSelectState[A])(
      label: A => String,
      change: MultiSelectState[A] => M
  ): View[M] =
    Forms.multiSelect(id, options, state)(label, change)

  /** Non-modal inline text field claiming edit keys and paste without trapping Tab navigation. */
  def textField[M](id: Id, draft: Input, placeholder: String = "")(
      onEdit: Input => M,
      onSubmit: Option[String => M] = None
  ): View[M] =
    Forms.inlineInput(id, draft, placeholder, InputMask.Plain)(onEdit, onSubmit)

  /** Non-modal inline password field masking every grapheme cluster without revealing cleartext. */
  def passwordField[M](id: Id, draft: Input, placeholder: String = "")(
      onEdit: Input => M,
      onSubmit: Option[String => M] = None
  ): View[M] =
    Forms.inlineInput(id, draft, placeholder, InputMask.Masked)(onEdit, onSubmit)

  /** Grapheme-accurate multiline editor with word motion, selection, undo/redo, copy/cut and
    * optional pluggable syntax highlighting.
    */
  def textArea[M](
      id: Id,
      state: EditorState,
      placeholder: String = "",
      lineNumbers: LineNumbers = LineNumbers.Hidden,
      tabPolicy: TabPolicy = TabPolicy.FocusTraversal,
      highlighter: Option[SyntaxHighlighter] = None
  )(onEvent: EditorEvent => M): View[M] =
    TextAreaView.draw(id, state, placeholder, lineNumbers, tabPolicy, highlighter)(onEvent)

  /** Virtualized list rendering strictly `O(viewport.rows + 2 * overscan)` items for uniform or
    * variable-height collections of 100,000+ rows, with `FollowTail`, keyboard/mouse navigation and
    * proportional scrollbar drag.
    */
  def virtualList[M](
      id: Id,
      state: VirtualListState,
      heights: HeightIndex,
      scrollbar: ScrollbarPolicy = ScrollbarPolicy.Auto
  )(
      renderItem: (ItemIndex, Columns, ItemSelection) => Block
  )(
      onState: VirtualListState => M,
      onActivate: Option[ItemIndex => M] = None
  ): View[M] =
    VirtualListView.draw(id, state, heights, scrollbar)(renderItem)(onState, onActivate)

  /** Labeled form field wrapper with an optional mutually exclusive hint or validation error. */
  def field[M](
      label: String,
      control: View[M],
      note: FieldNote = FieldNote.None
  ): View[M] =
    Forms.field(label, control, note)

  /** Static form validation summary that collapses to zero rows when valid. */
  def validationSummary(issues: Vector[ValidationIssue]): View[Nothing] =
    Forms.validationSummaryStatic(issues)

  /** Interactive validation summary whose entries jump focus to linked runtime field IDs. */
  def validationSummary[M](id: Id, issues: Vector[ValidationIssue], cursor: Rows)(
      move: Rows => M,
      jump: Id => M
  ): View[M] =
    Forms.validationSummaryInteractive(id, issues, cursor)(move, jump)

  /** Semantic status pill honoring `Severity` and `Role.Badge`. */
  def badge(label: String, severity: Severity = Severity.Info): View[Nothing] =
    Chrome.badge(label, severity)

  /** Explicitly styled pill badge with intrinsic fit width. */
  def styledBadge(label: String, style: Style): View[Nothing] =
    Chrome.styledBadge(label, style)

  /** Single-row horizontal divider rule with optional centered/inline caption. */
  def divider(label: Option[String] = None): View[Nothing] =
    Chrome.divider(label)

  /** Single-column vertical divider rule. */
  def verticalDivider: View[Nothing] =
    Chrome.verticalDivider

  /** Framed card surface with optional title, header badge and interactive footer. */
  def card[M](
      title: Option[String] = None,
      badge: Option[Line] = None,
      footer: Option[View[M]] = None
  )(body: View[M]): View[M] =
    Chrome.card(title, badge, footer)(body)

  /** Single-row status bar with non-overlapping left, center and right zones. */
  def statusBar(
      left: Vector[Line],
      center: Vector[Line] = Vector.empty,
      right: Vector[Line] = Vector.empty,
      separator: String = " | "
  ): View[Nothing] =
    Chrome.statusBar(left, center, right, separator)

  /** Centered empty-state placeholder with optional recovery action. */
  def emptyState[M](
      title: String,
      detail: String,
      action: Option[View[M]] = None
  ): View[M] =
    Chrome.emptyState(title, detail, action)

  /** Pure deterministic spinner driven by explicit `SpinnerFrame` steps. */
  def spinner(
      frame: SpinnerFrame,
      label: String = "",
      style: SpinnerStyle = SpinnerStyle.Dots,
      tone: Tone = Tone.Active
  ): View[Nothing] =
    Feedback.spinner(frame, label, style, tone)

  /** Accessible semantic alert banner with non-color severity tag. */
  def alert(severity: Severity, title: String, detail: String = ""): View[Nothing] =
    Feedback.alertStatic(severity, title, detail)

  /** Accessible dismissible alert banner with keyboard- and mouse-accessible close control. */
  def alert[M](
      id: Id,
      severity: Severity,
      title: String,
      detail: String,
      onDismiss: M
  ): View[M] =
    Feedback.alertDismissible(id, severity, title, detail, onDismiss)

  /** A fixed-width field, or share remaining space with other flexible fields. */
  type Column[A] = Table.Column[A]
  val Column: Table.Column.type = Table.Column

  def table[A, M](id: Id, items: Vector[A], selected: A, columns: Vector[Column[A]])(
      select: A => M,
      activate: A => M
  ): View[M] = table(id, Table(items, columns), selected)(select, activate)

  /** A missing selection defaults to the first row. */
  def table[A, M](id: Id, report: Table[A], selected: A)(
      select: A => M,
      activate: A => M
  ): View[M] = View.themed { theme =>
    val cursor = Rows(report.rows.indexOf(selected))
    View.interactiveControl(id)(
      handle = key => navigate(report.rows, cursor, key, select, activate),
      onMouse = (size, ev, localPt, _, priorFocus) =>
        ev.action match
          case MouseAction.Press(MouseButton.Left) =>
            report.rowAt(size, theme, localPt.row, cursor).flatMap { rowIdx =>
              report.rows.lift(rowIdx.count).flatMap { item =>
                if priorFocus == Focus.Active && rowIdx == cursor then Some(activate(item))
                else if rowIdx != cursor then Some(select(item))
                else None
              }
            }
          case MouseAction.Wheel(WheelDirection.Up) =>
            report.rows.lift(cursor.count - 1).map(select)
          case MouseAction.Wheel(WheelDirection.Down) =>
            report.rows.lift(cursor.count + 1).map(select)
          case _ => None
    ) { (size, focus) =>
      report.draw(size, theme, Some(cursor -> focus))
    }
  }

  /** Emit a new model on interaction and activate the current row with Enter. An editor owns the
    * routing scope until submission or cancellation.
    */
  def grid[A, K, M](id: Id, model: Grid[A, K])(
      change: Grid[A, K] => M,
      activate: A => M
  ): View[M] =
    val control = View.themed { theme =>
      View.interactiveControl(id)(
        handle = key => model.handle(key, change, activate),
        onPaste = paste => model.paste(paste, change)
      ) { (size, focus) =>
        GridView.draw(model, size, focus, theme)
      }
    }
    if model.draft.isDefined then control.modal else control

  /** A node can have children even when none are currently expanded. */
  type Node[+A] = Tree[A]
  val Node: Tree.type = Tree

  /** Move through visible branches with up/down. Left collapses and right expands. */
  def tree[A, M](id: Id, roots: Vector[Node[A]], expanded: Set[A], selected: A)(
      label: A => String,
      select: A => M,
      toggle: A => M
  ): View[M] =
    styledTree(id, roots, expanded, selected)(a => Tree.Label(label(a)), select, toggle)

  /** Use distinct values for independently selectable occurrences, even with identical labels. */
  def styledTree[A, M](id: Id, roots: Vector[Tree[A]], expanded: Set[A], selected: A)(
      describe: A => Tree.Label,
      select: A => M,
      toggle: A => M
  ): View[M] =
    val visible = Tree.walk(roots, expanded).toVector
    val values = visible.map(_.node.value)
    val cursor = Rows(values.indexOf(selected))
    View.themed { theme =>
      View.interactiveControl(id)(
        handle = key =>
          visible.lift(cursor.count).flatMap { row =>
            val node = row.node
            key match
              case Key.Left | Key.Right =>
                Option.when(node.children.nonEmpty && (key == Key.Left) == expanded(node.value))(
                  toggle(node.value)
                )
              case Key.Enter if node.children.nonEmpty => Some(toggle(node.value))
              case _ => navigate(values, cursor, key, select, select)
          },
        onMouse = (size, ev, localPt, _, priorFocus) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) =>
              val marker = Columns(if size.columns.count >= 3 then 2 else 0)
              val flags = size.columns.count >= 5
              val start =
                (cursor.count - size.rows.count / 2).min(visible.size - size.rows.count).max(0)
              val idx = start + localPt.row.count
              visible.lift(idx).flatMap { row =>
                val node = row.node
                val hitDisclosure = flags && localPt.column.count < marker.count + 2
                if node.children.nonEmpty && ((priorFocus == Focus.Active && idx == cursor.count) || hitDisclosure)
                then Some(toggle(node.value))
                else if idx != cursor.count then Some(select(node.value))
                else None
              }
            case MouseAction.Wheel(WheelDirection.Up) =>
              values.lift(cursor.count - 1).map(select)
            case MouseAction.Wheel(WheelDirection.Down) =>
              values.lift(cursor.count + 1).map(select)
            case _ => None
      ) { (size, focus) =>
        val marker = Columns(if size.columns.count >= 3 then 2 else 0)
        val flags = size.columns.count >= 5
        val width = Columns(size.columns.count - marker.count - (if flags then 2 else 0))
        Block(window(visible, cursor, size.rows, focus, marker) { (row, tone) =>
          val flag = if !flags then ""
          else if row.node.children.isEmpty then "  "
          else if expanded(row.node.value) then "- "
          else "+ "
          Line.plain(flag, tone) ++ row.draw(describe(row.node.value), width, theme, tone)
        })
      }
    }
  end styledTree

  /** A determinate progress bar for a batch. The count and bar use the same outcomes. */
  def progress(statuses: Vector[Status]): View[Nothing] = View
    .canvas { size =>
      val count = statuses.count(_.finished)
      val caption = s"$count/${statuses.size} complete"
      val width = (size.columns.count - caption.length - 3).max(0)
      val filled = (count.toLong * width / statuses.size.max(1)).toInt
      val bar = if width == 0 then "" else " [" + "#" * filled + "-" * (width - filled) + "]"
      val tone = if statuses.exists { case Status.Failed(_) => true; case _ => false } then
        Tone.Failure
      else if count == statuses.size then Tone.Success
      else Tone.Active
      Block.line(caption + bar, tone)
    }
    .height(Rows(1))

  /** Offset zero follows the tail. Up scrolls back, Down returns toward the latest entry. */
  def log[M](id: Id, entries: Vector[Line], offset: Rows)(scroll: Rows => M): View[M] =
    View.responsive { size =>
      val max = (entries.size - size.rows.count).max(0)
      val back = offset.count.min(max)
      View.interactiveControl(id)(
        handle = {
          case Key.Up | Key.Text('k') => Some(scroll(Rows((back + 1).min(max))))
          case Key.Down | Key.Text('j') => Some(scroll(Rows(back - 1)))
          case _ => None
        },
        onMouse = (_, ev, _, _, _) =>
          ev.action match
            case MouseAction.Wheel(WheelDirection.Up) => Some(scroll(Rows((back + 3).min(max))))
            case MouseAction.Wheel(WheelDirection.Down) => Some(scroll(Rows((back - 3).max(0))))
            case _ => None
      ) { (_, focus) =>
        val end = entries.size - back
        val visible = entries.slice((end - size.rows.count).max(0), end)
        val prefix = if focus == Focus.Active then "| " else "  "
        Block(visible.map(Line.plain(prefix, Tone.Active) ++ _))
      }
    }

  /** An isolated confirmation with explicit accept and dismiss messages. */
  def dialog[M](id: Id, title: String, question: Block, accept: M, dismiss: M): View[M] =
    View
      .themed { theme =>
        View
          .interactiveControl(id)(
            handle = {
              case Key.Enter => Some(accept)
              case Key.Escape => Some(dismiss)
              case _ => None
            },
            backdrop = Some(dismiss)
          )((_, _) =>
            question ++ Block(
              Vector(
                Line.styled("Enter confirm   Esc cancel", theme.style(Role.DialogAction, Tone.Hint))
              )
            )
          )
      }
      .dialogFrame(title)
      .modal

  final case class Command[+M](label: String, message: M)

  /** Command entry for `Kit.fuzzyPalette` with optional right-aligned detail caption. */
  final case class PaletteItem[+M](label: String, message: M, detail: Option[String] = None)

  /** The query and current command together define the palette cursor. */
  final case class Search(query: String = "", choice: Rows = Rows(0))

  /** Ranked Unicode fuzzy command palette highlighting matched clusters via `Role.Match`. */
  def fuzzyPalette[M](id: Id, items: Vector[PaletteItem[M]], search: Search)(
      edit: Search => M,
      dismiss: M
  ): View[M] =
    FuzzyPaletteView.draw(id, items, search)(edit, dismiss)

  /** Case-insensitive substring search. Printable keys and paste edit the query safely. */
  def palette[M](id: Id, commands: Vector[Command[M]], search: Search)(
      edit: Search => M,
      dismiss: M
  ): View[M] =
    def lower(value: String) = value.toLowerCase(java.util.Locale.ROOT)
    val matches = commands.filter(c => lower(c.label).contains(lower(search.query)))
    val cursor = Rows(search.choice.count.min(matches.size - 1))
    View
      .interactiveControl(id)(
        handle = {
          case Key.Escape => Some(dismiss)
          case Key.Text(c) if Unicode.isKeyChar(c) => Some(edit(Search(search.query + c)))
          case Key.Cluster(kc) => Some(edit(Search(search.query + kc.value)))
          case Key.Backspace =>
            val kept = PrintableCells.sanitize(search.query).clusters.dropRight(1)
            Some(edit(Search(PrintableCells.fromClusters(kept).value)))
          case key =>
            navigate(
              matches.indices.toVector,
              cursor,
              key,
              i => edit(search.copy(choice = Rows(i))),
              i => matches(i).message
            )
        },
        onPaste = paste =>
          val inserted = paste.singleLine.value
          Option.when(inserted.nonEmpty)(edit(Search(search.query + inserted)))
        ,
        onMouse = (size, ev, localPt, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) =>
              val bodyTop = if size.rows.count == 1 then 0 else 1
              val bodyRows = (size.rows.count - bodyTop).max(1)
              val start = (cursor.count - bodyRows / 2).min(matches.size - bodyRows).max(0)
              val idx = start + (localPt.row.count - bodyTop)
              Option.when(localPt.row.count >= bodyTop)(matches.lift(idx).map(_.message)).flatten
            case MouseAction.Wheel(WheelDirection.Up) =>
              Option.when(cursor.count > 0)(edit(search.copy(choice = Rows(cursor.count - 1))))
            case MouseAction.Wheel(WheelDirection.Down) =>
              Option.when(cursor.count + 1 < matches.size)(
                edit(search.copy(choice = Rows(cursor.count + 1)))
              )
            case _ => None
        ,
        backdrop = Some(dismiss)
      ) { (size, focus) =>
        val shown =
          PrintableCells.sanitize(search.query).takeRight(Columns((size.columns.count - 2).max(0)))
        val prompt = Block.line("/ " + shown.value, Tone.Heading)
        val optionRows = Rows(if size.rows.count == 1 then 1 else size.rows.count - 1)
        val options = if matches.isEmpty then Block.line("No matches", Tone.Hint)
        else
          Block(
            window(matches, cursor, optionRows, focus)((cmd, tone) => Line.plain(cmd.label, tone))
          )
        if size.rows.count == 1 then options else prompt ++ options
      }
      .border("Commands")
      .modal
  end palette

  private def navigate[A, M](
      items: Vector[A],
      cursor: Rows,
      key: Key,
      select: A => M,
      activate: A => M
  ): Option[M] =
    key match
      case Key.Up | Key.Text('k') => items.lift(cursor.count - 1).map(select)
      case Key.Down | Key.Text('j') => items.lift(cursor.count + 1).map(select)
      case Key.Enter => items.lift(cursor.count).map(activate)
      case _ => None

  private def window[A](
      items: Vector[A],
      cursor: Rows,
      height: Rows,
      focus: Focus,
      markerWidth: Columns = Columns(2)
  )(
      draw: (A, Tone) => Line
  ): Vector[Line] =
    val start = (cursor.count - height.count / 2).min(items.size - height.count).max(0)
    items.drop(start).take(height.count).zipWithIndex.map { (item, index) =>
      val selected = index + start == cursor.count
      val marker = if !selected then "  " else if focus == Focus.Active then "> " else "* "
      val tone = if selected then Tone.Active else Tone.Normal
      Line.plain(marker.take(markerWidth.count), tone) ++ draw(item, tone)
    }
  end window
end Kit
