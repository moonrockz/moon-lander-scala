package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private object Feedback:
  def spinner(
      frame: SpinnerFrame,
      label: String,
      style: SpinnerStyle,
      tone: Tone
  ): View[Nothing] =
    val glyph = frame.glyph(style)
    val cleanLabel = PrintableCells.sanitize(label)
    val text = if cleanLabel.value.isEmpty then glyph else s"$glyph ${cleanLabel.value}"
    val naturalW = Line.plain(text).width
    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ => Block(Vector(Line.plain(text, tone).clip(size.columns))).fit(size),
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = Option.when(cleanLabel.value.nonEmpty)(cleanLabel),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(naturalW, Rows(1))
              )
            )
        ),
      LayoutSpec(
        width = AxisSpec(Some(Sizing.Fit)),
        height = AxisSpec(Some(Sizing.Fixed(Rows(1))))
      ),
      (_, _) => Viewport(naturalW, Rows(1))
    )
  end spinner

  def alertStatic(severity: Severity, title: String, detail: String): View[Nothing] =
    buildAlert[Nothing](severity, title, detail, None)

  def alertDismissible[M](
      id: Id,
      severity: Severity,
      title: String,
      detail: String,
      onDismiss: M
  ): View[M] =
    val closeBtn = View
      .interactiveControl(id)(
        handle = {
          case Key.Enter | Key.Text(' ') => Some(onDismiss)
          case _ => None
        },
        onMouse = (_, ev, _, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) => Some(onDismiss)
            case _ => None
        ,
        measure = (_, _) => Viewport(Columns(3), Rows(1))
      ) { (_, focus) =>
        Block(Vector(Line.plain("[x]", if focus == Focus.Active then Tone.Active else Tone.Hint)))
      }
      .width(Columns(3))
      .height(Rows(1))
    buildAlert(severity, title, detail, Some(closeBtn))
  end alertDismissible

  private def buildAlert[M](
      severity: Severity,
      title: String,
      detail: String,
      dismissBtn: Option[View[M]]
  ): View[M] =
    val cleanTitle = PrintableCells.sanitize(title).value
    val cleanDetail = PrintableCells.sanitize(detail).value
    val tag = s"[${severity.tag}]"
    val headerLine = View
      .hstack(gap = Columns(1))(
        (Vector(
          View.text(tag, severity.tone).fitWidth,
          View.text(cleanTitle, Tone.Heading).fillWidth()
        ) ++ dismissBtn.toVector)*
      )
      .fitHeight
    val content: View[M] =
      if cleanDetail.isEmpty then headerLine
      else View.vstack()(headerLine, View.paragraph(cleanDetail, Wrap.Word, Tone.Normal)).fitHeight

    new View(
      (size, theme) =>
        val width = size.columns.count
        val height = size.rows.count
        if width < 5 || height < 3 then content.layout(size, theme)
        else
          val innerArea = Viewport(Columns(width - 4), Rows(height - 2))
          val child = content.layout(innerArea, theme)
          val shifted = child
            .translate(Columns(2), Rows(1))
            .clipRegions(Rect(Point(Columns(2), Rows(1)), innerArea))
          val borderStyle = theme(severity.tone)
          val borders = theme.borders
          def bg(g: BorderGlyph) = Line.border(g, borderStyle)
          val edge = bg(borders.vertical)
          val pad = Line.plain(" ")
          val innerSpan = Columns(width - 2)
          val top =
            bg(borders.top.left) ++ Line.border(borders.top.horizontal, borderStyle, innerSpan) ++
              bg(borders.top.right)
          val bottom = bg(borders.bottom.left) ++
            Line.border(borders.bottom.horizontal, borderStyle, innerSpan) ++
            bg(borders.bottom.right)
          shifted.copy(draw = focus =>
            val lines = child.draw(focus).lines
            val middle = Vector.tabulate(innerArea.rows.count) { r =>
              edge ++ pad ++ lines
                .lift(r)
                .getOrElse(Line.plain(""))
                .pad(innerArea.columns) ++ pad ++ edge
            }
            Block((top +: middle) :+ bottom))
        end if
      ,
      LayoutSpec(),
      (available, theme) =>
        def borderedMeasure: Viewport =
          val innerAvail = Viewport(
            Columns((available.columns.count - 4).max(0)),
            Rows((available.rows.count - 2).max(0))
          )
          val innerM = content.measure(innerAvail, theme)
          Viewport(
            Columns((innerM.columns.count.toLong + 4L).min(Int.MaxValue.toLong).toInt),
            Rows((innerM.rows.count.toLong + 2L).min(Int.MaxValue.toLong).toInt)
          )

        if available.columns.count < 5 then content.measure(available, theme)
        else if available.rows.count < 3 then
          val flat = content.measure(available, theme)
          if flat.rows.count < 3 then flat else borderedMeasure
        else borderedMeasure
    )
  end buildAlert

  final private case class PlacedToast(toast: Toast, rect: Rect, lines: Vector[Line])

  private def renderToastCard(toast: Toast, cardWidth: Columns, theme: Theme): Vector[Line] =
    val w = cardWidth.count
    val innerW = Columns((w - 4).max(1))
    val baseStyle = theme.roles.getOrElse(Role.Toast, theme.normal)
    val toastTheme = theme.copy(normal = baseStyle)
    val sevStyle = Chrome.semanticBadgeStyle(theme, toast.severity)
    val accent = toastTheme(toast.severity.tone)
    val borders = theme.borders
    def bg(g: BorderGlyph) = Line.border(g, accent)
    val edge = bg(borders.vertical)
    val pad = Line.styled(" ", baseStyle)
    val cleanTitle = PrintableCells.sanitize(toast.title).value
    val cleanDetail = PrintableCells.sanitize(toast.detail).value

    val tagLine = Line.styled(s" ${toast.severity.tag} ", sevStyle)
    val titleSpace = Columns((innerW.count - tagLine.width.count - 1).max(0))
    val header =
      if titleSpace.count > 0 then
        (tagLine ++ Line.styled(" ", baseStyle) ++
          Line.styled(cleanTitle, baseStyle.bold).clip(titleSpace)).pad(innerW)
      else
        Line.styled(s"${toast.severity.tag} $cleanTitle", baseStyle.bold).clip(innerW).pad(innerW)

    val detailLines: Vector[Line] =
      if cleanDetail.isEmpty then Vector.empty
      else
        Line
          .styled(cleanDetail, baseStyle)
          .wrap(innerW, Wrap.Word)
          .take(2)
          .map(_.pad(innerW).mapStyle(s => baseStyle ++ s.style))

    val contentRows = (header +: detailLines).map(row => edge ++ pad ++ row ++ pad ++ edge)
    val innerSpan = Columns((w - 2).max(0))
    val top =
      bg(borders.top.left) ++ Line.border(borders.top.horizontal, accent, innerSpan) ++
        bg(borders.top.right)
    val bottom = bg(borders.bottom.left) ++
      Line.border(borders.bottom.horizontal, accent, innerSpan) ++
      bg(borders.bottom.right)
    (top +: contentRows) :+ bottom
  end renderToastCard

  private def placeToastOverlay[M](overlay: ToastOverlay[M]): Vector[PlacedToast] =
    val bounds = overlay.rect
    if overlay.stack.isEmpty || bounds.width.count < 14 || bounds.height.count < 3 then Vector.empty
    else
      val cardW = Columns((bounds.width.count - 2).min(38).max(12).min(bounds.width.count))
      val marginX = if bounds.width.count > cardW.count then 1 else 0
      val x = overlay.corner match
        case ToastCorner.TopLeft | ToastCorner.BottomLeft => bounds.x.count + marginX
        case ToastCorner.TopRight | ToastCorner.BottomRight =>
          (bounds.right.count - cardW.count - marginX).max(bounds.x.count)

      val newestFirst = overlay.stack.visible.reverse
      val placed = Vector.newBuilder[PlacedToast]
      overlay.corner match
        case ToastCorner.TopLeft | ToastCorner.TopRight =>
          var curY = bounds.y.count
          var stop = false
          newestFirst.foreach { toast =>
            if !stop then
              val lines = renderToastCard(toast, cardW, overlay.theme)
              val h = lines.size
              if curY + h <= bounds.bottom.count then
                val rect = Rect(Point(Columns(x), Rows(curY)), Viewport(cardW, Rows(h)))
                placed += PlacedToast(toast, rect, lines)
                curY += h
              else stop = true
          }
        case ToastCorner.BottomLeft | ToastCorner.BottomRight =>
          var curBottom = bounds.bottom.count
          var stop = false
          newestFirst.foreach { toast =>
            if !stop then
              val lines = renderToastCard(toast, cardW, overlay.theme)
              val h = lines.size
              if curBottom - h >= bounds.y.count then
                val y = curBottom - h
                val rect = Rect(Point(Columns(x), Rows(y)), Viewport(cardW, Rows(h)))
                placed += PlacedToast(toast, rect, lines)
                curBottom = y
              else stop = true
          }
      end match
      placed.result()
    end if
  end placeToastOverlay

  private[app] def applyToastsDynamic[M](
      base: Layout[M],
      overlaysFor: Drawing => Vector[ToastOverlay[M]]
  ): Layout[M] =
    def toastLayerFor(drawing: Drawing): LayerDepth =
      val regMax = base
        .regionsFor(drawing)
        .foldLeft(LayerDepth.parse(base.routing.depth).getOrElse(LayerDepth.base))((acc, r) =>
          if r.layer.depth > acc.depth then r.layer else acc
        )
      val nodeMax = base
        .inspectFor(drawing)
        .foldLeft(regMax)((acc, n) =>
          val m = n.maxLayer
          if m.depth > acc.depth then m else acc
        )
      nodeMax.next

    base.copy(
      toastsFor = _ => Vector.empty,
      regionsFor = drawing =>
        val overlays = overlaysFor(drawing)
        if overlays.isEmpty then base.regionsFor(drawing)
        else
          val baseRegs = base.regionsFor(drawing)
          val regLayer = baseRegs
            .foldLeft(LayerDepth.parse(base.routing.depth).getOrElse(LayerDepth.base))((acc, r) =>
              if r.layer.depth > acc.depth then r.layer else acc
            )
            .next
          val toastRegions = overlays.flatMap { overlay =>
            overlay.onDismiss match
              case None => Vector.empty
              case Some(dismiss) =>
                placeToastOverlay(overlay).map { item =>
                  HitRegion[M](
                    HitTarget.Anonymous,
                    item.rect,
                    item.rect,
                    Point.zero,
                    (ev, _, _, _) =>
                      ev.action match
                        case MouseAction.Press(MouseButton.Left) => Some(dismiss(item.toast.id))
                        case _ => None
                    ,
                    layer = regLayer
                  )
                }
          }
          baseRegs ++ toastRegions
        end if
      ,
      inspectFor = drawing =>
        val baseNodes = base.inspectFor(drawing)
        val overlays = overlaysFor(drawing)
        if overlays.isEmpty then baseNodes
        else
          val tLayer = toastLayerFor(drawing)
          val toastNodes = overlays.flatMap { overlay =>
            placeToastOverlay(overlay).map { item =>
              RawLayoutNode(
                kind = NodeKind.Toast,
                label = Some(PrintableCells.sanitize(item.toast.title)),
                identity = NodeIdentity.Passive(None),
                assigned = item.rect,
                intrinsic = item.rect.size,
                layer = tLayer
              )
            }
          }
          baseNodes ++ toastNodes
        end if
      ,
      draw = focus =>
        val overlays = overlaysFor(focus)
        if overlays.isEmpty then base.draw(focus)
        else
          val below = base.draw(focus).lines
          val maxBottom = overlays.iterator.map(_.rect.bottom.count).maxOption.getOrElse(0)
          val totalRows = below.size.max(maxBottom)
          var grid = Vector.tabulate(totalRows)(i => below.lift(i).getOrElse(Line.plain("")))
          overlays.foreach { overlay =>
            placeToastOverlay(overlay).foreach { item =>
              val r = item.rect
              val tx = r.x.count
              val tw = r.width.count
              val ty = r.y.count
              var rowIdx = 0
              while rowIdx < item.lines.size do
                val screenRow = ty + rowIdx
                if screenRow >= 0 && screenRow < grid.size then
                  val existing = grid(screenRow)
                  val patch = item.lines(rowIdx).pad(Columns(tw))
                  val updated =
                    existing.pad(Columns(tx)) ++ patch ++ existing.drop(Columns(tx + tw))
                  grid = grid.updated(screenRow, updated)
                rowIdx += 1
            }
          }
          Block(grid)
        end if
    )
  end applyToastsDynamic
end Feedback
