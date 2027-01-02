package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private object Chrome:
  private[app] def semanticBadgeStyle(theme: Theme, severity: Severity): Style =
    val semantic = severity match
      case Severity.Info =>
        if theme.heading.foreground == theme.active.foreground then Style.fg(Ink.Cyan).bold
        else theme(Tone.Heading)
      case Severity.Success => theme(Tone.Success)
      case Severity.Warning =>
        if theme.heading.foreground == theme.active.foreground then Style.fg(Ink.Yellow).bold
        else theme(Tone.Active)
      case Severity.Error => theme(Tone.Failure)
    semantic ++ theme.roles.getOrElse(Role.Badge, Style.default.reverse)

  def badge(label: String, severity: Severity): View[Nothing] =
    val clean = PrintableCells.sanitize(label)
    val text = " " + clean.value + " "
    val natural = Line.plain(text).width
    new View(
      (size, theme) =>
        val style = semanticBadgeStyle(theme, severity)
        Layout(
          Vector.empty,
          _ => Block(Vector(Line.styled(text, style).clip(size.columns))).fit(size),
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = Option.when(clean.value.nonEmpty)(clean),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(natural, Rows(1))
              )
            )
        )
      ,
      LayoutSpec(
        width = AxisSpec(Some(Sizing.Fit)),
        height = AxisSpec(Some(Sizing.Fixed(Rows(1))))
      ),
      (_, _) => Viewport(natural, Rows(1))
    )
  end badge

  def styledBadge(label: String, style: Style): View[Nothing] =
    val clean = PrintableCells.sanitize(label)
    val text = " " + clean.value + " "
    val natural = Line.plain(text).width
    new View(
      (size, _) =>
        Layout(
          Vector.empty,
          _ => Block(Vector(Line.styled(text, style).clip(size.columns))).fit(size),
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = Option.when(clean.value.nonEmpty)(clean),
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(natural, Rows(1))
              )
            )
        ),
      LayoutSpec(
        width = AxisSpec(Some(Sizing.Fit)),
        height = AxisSpec(Some(Sizing.Fixed(Rows(1))))
      ),
      (_, _) => Viewport(natural, Rows(1))
    )
  end styledBadge

  def divider(label: Option[String]): View[Nothing] =
    val cleanOpt = label.map(PrintableCells.sanitize).filter(_.value.nonEmpty)
    new View(
      (size, theme) =>
        val ruleStyle = theme.style(Role.Divider, Tone.Hint)
        val glyph = theme.borders.row.horizontal
        val rendered =
          if size.columns.count == 0 then Line.plain("")
          else
            cleanOpt match
              case Some(clean) =>
                val caption =
                  Line.styled(" " + clean.value + " ", theme.style(Role.Title, Tone.Heading))
                val capW = caption.width.count
                if size.columns.count >= capW + 4 then
                  val left = Line.border(glyph, ruleStyle, Columns(2))
                  val rightW = Columns((size.columns.count - 2 - capW).max(0))
                  (left ++ caption ++ Line.border(glyph, ruleStyle, rightW)).clip(size.columns)
                else Line.border(glyph, ruleStyle, size.columns)
              case None =>
                Line.border(glyph, ruleStyle, size.columns)
        Layout(
          Vector.empty,
          _ => Block(Vector(rendered)).fit(size),
          inspectFor = _ =>
            val minW = cleanOpt.map(_.width.count + 6).getOrElse(1)
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = cleanOpt,
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(Columns(size.columns.count.min(minW)), Rows(1))
              )
            )
        )
      ,
      LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(1))))),
      (available, _) =>
        val minW = cleanOpt.map(_.width.count + 6).getOrElse(1)
        Viewport(Columns(available.columns.count.min(minW)), Rows(1))
    )
  end divider

  val verticalDivider: View[Nothing] =
    new View(
      (size, theme) =>
        val ruleStyle = theme.style(Role.Divider, Tone.Hint)
        val glyph = theme.borders.vertical
        Layout(
          Vector.empty,
          _ =>
            if size.columns.count == 0 || size.rows.count == 0 then Block.empty
            else
              Block(Vector.fill(size.rows.count)(Line.border(glyph, ruleStyle).clip(size.columns)))
          ,
          inspectFor = _ =>
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = None,
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(Columns(1), Rows(1))
              )
            )
        )
      ,
      LayoutSpec(width = AxisSpec(Some(Sizing.Fixed(Columns(1))))),
      (_, _) => Viewport(Columns(1), Rows(1))
    )

  def card[M](
      title: Option[String],
      badge: Option[Line],
      footer: Option[View[M]]
  )(body: View[M]): View[M] =
    def innerContent(availRows: Rows): View[M] = footer match
      case None => body
      case Some(foot) =>
        if availRows.count >= 3 then View.vstack()(body, divider(None), foot.fitHeight)
        else View.vstack()(body, foot.fitHeight)

    new View(
      (size, theme) =>
        val width = size.columns.count
        val height = size.rows.count
        if width < 5 || height < 3 then innerContent(size.rows).layout(size, theme)
        else
          val innerArea = Viewport(Columns(width - 4), Rows(height - 2))
          val surfaceTheme =
            if theme.roles.contains(Role.Card) then theme.copy(normal = theme.style(Role.Card))
            else theme
          val child = innerContent(innerArea.rows).layout(innerArea, surfaceTheme)
          val shifted = child
            .translate(Columns(2), Rows(1))
            .clipRegions(Rect(Point(Columns(2), Rows(1)), innerArea))
          val frameStyle = surfaceTheme.style(Role.CardFrame, Tone.Hint)
          val titleStyle = surfaceTheme.style(Role.CardTitle, Tone.Heading)
          val borders = surfaceTheme.borders
          def borderGlyph(g: BorderGlyph) = Line.border(g, frameStyle)
          val edge = borderGlyph(borders.vertical)
          val padCell = Line.styled(" ", surfaceTheme.normal)

          val innerSpan = Columns(width - 2)
          val topInner: Line =
            val titlePart = title
              .map(t => PrintableCells.sanitize(t).value)
              .filter(_.nonEmpty)
              .map(clean => Line.styled(" " + clean + " ", titleStyle))
            val badgePart = badge.filter(_.width.count > 0)
            (titlePart, badgePart) match
              case (Some(t), Some(b)) if innerSpan.count >= t.width.count + b.width.count + 3 =>
                val fillW = Columns(
                  (innerSpan.count - 1 - t.width.count - b.width.count - 1).max(0)
                )
                borderGlyph(borders.top.horizontal) ++ t ++
                  Line.border(borders.top.horizontal, frameStyle, fillW) ++ b ++
                  borderGlyph(borders.top.horizontal)
              case (Some(t), _) =>
                val clipped = t.clip(Columns((innerSpan.count - 1).max(0)))
                val fillW = Columns((innerSpan.count - 1 - clipped.width.count).max(0))
                borderGlyph(borders.top.horizontal) ++ clipped ++
                  Line.border(borders.top.horizontal, frameStyle, fillW)
              case (None, Some(b)) if innerSpan.count >= b.width.count + 2 =>
                val fillW = Columns((innerSpan.count - b.width.count - 1).max(0))
                Line.border(borders.top.horizontal, frameStyle, fillW) ++ b ++
                  borderGlyph(borders.top.horizontal)
              case _ =>
                Line.border(borders.top.horizontal, frameStyle, innerSpan)
            end match
          end topInner

          val topLine = borderGlyph(borders.top.left) ++ topInner.clip(innerSpan) ++
            borderGlyph(borders.top.right)
          val bottomLine = borderGlyph(borders.bottom.left) ++
            Line.border(borders.bottom.horizontal, frameStyle, innerSpan) ++
            borderGlyph(borders.bottom.right)

          shifted.copy(draw = focus =>
            val bodyLines = child.draw(focus).lines
            val middle = Vector.tabulate(innerArea.rows.count) { r =>
              val line = bodyLines
                .lift(r)
                .getOrElse(Line.plain(""))
                .pad(innerArea.columns)
                .resolve(surfaceTheme)
                .mapStyle(span => surfaceTheme.normal ++ span.style)
              edge ++ padCell ++ line ++ padCell ++ edge
            }
            Block((topLine +: middle) :+ bottomLine))
        end if
      ,
      LayoutSpec(),
      (available, theme) =>
        def borderedMeasure: Viewport =
          val innerAvail =
            Viewport(
              Columns((available.columns.count - 4).max(0)),
              Rows((available.rows.count - 2).max(0))
            )
          val innerM = footer match
            case None => body.measure(innerAvail, theme)
            case Some(foot) =>
              if innerAvail.rows.count >= 3 then
                View.vstack()(body, divider(None), foot.fitHeight).measure(innerAvail, theme)
              else
                val compact = View.vstack()(body, foot.fitHeight).measure(innerAvail, theme)
                if compact.rows.count >= 2 then
                  View.vstack()(body, divider(None), foot.fitHeight).measure(innerAvail, theme)
                else compact
          val headerW =
            title.map(t => PrintableCells.sanitize(t).width.count + 4).getOrElse(0) +
              badge.map(_.width.count + 2).getOrElse(0)
          Viewport(
            Columns(
              (innerM.columns.count.toLong + 4L)
                .max(headerW.toLong + 2L)
                .min(Int.MaxValue.toLong)
                .toInt
            ),
            Rows((innerM.rows.count.toLong + 2L).min(Int.MaxValue.toLong).toInt)
          )
        end borderedMeasure

        if available.columns.count < 5 then innerContent(available.rows).measure(available, theme)
        else if available.rows.count < 3 then
          val flat = innerContent(available.rows).measure(available, theme)
          if flat.rows.count < 3 then flat else borderedMeasure
        else borderedMeasure
    )
  end card

  def statusBar(
      left: Vector[Line],
      center: Vector[Line],
      right: Vector[Line],
      separator: String
  ): View[Nothing] =
    val sep = Line.plain(separator)
    def join(parts: Vector[Line]): Line =
      val nonEmpty = parts.filter(_.width.count > 0)
      if nonEmpty.isEmpty then Line.plain("")
      else nonEmpty.reduce(_ ++ sep ++ _)

    val leftLine = join(left)
    val centerLine = join(center)
    val rightLine = join(right)

    new View(
      (size, theme) =>
        val w = size.columns.count
        val barStyle = theme.style(Role.Status, Tone.Normal)
        val rendered: Line =
          if w == 0 then Line.plain("")
          else
            val lw = leftLine.width.count
            val cw = centerLine.width.count
            val rw = rightLine.width.count
            val leftGap = if lw > 0 then 1 else 0
            val rightGap = if rw > 0 then 1 else 0
            val raw =
              if cw > 0 && lw.toLong + leftGap + cw.toLong + rightGap + rw.toLong <= w.toLong then
                val minX = lw + leftGap
                val maxX = (w - rw - rightGap - cw).max(minX)
                val cx = ((w - cw) / 2).max(minX).min(maxX)
                val gap1 = (cx - lw).max(0)
                val gap2 = (w - cx - cw - rw).max(0)
                leftLine ++ Line.plain(" " * gap1) ++ centerLine ++ Line.plain(
                  " " * gap2
                ) ++ rightLine
              else if lw > 0 && rw > 0 && lw.toLong + 1L + rw.toLong <= w.toLong then
                val gap = (w - lw - rw).max(1)
                leftLine ++ Line.plain(" " * gap) ++ rightLine
              else if rw >= w then rightLine.clip(Columns(w))
              else if lw > 0 && rw > 0 then
                val keptLeft = Columns((w - rw - 1).max(0))
                if keptLeft.count == 0 then rightLine.clip(Columns(w))
                else leftLine.clip(keptLeft) ++ Line.plain(" ") ++ rightLine
              else if lw > 0 then leftLine.clip(Columns(w))
              else if rw > 0 then Line.plain(" " * (w - rw).max(0)) ++ rightLine
              else Line.plain("")
            val barTheme = theme.copy(normal = barStyle)
            raw
              .clip(Columns(w))
              .pad(Columns(w))
              .resolve(barTheme)
        Layout(
          Vector.empty,
          _ => Block(Vector(rendered)).fit(size),
          inspectFor = _ =>
            val minW =
              (leftLine.width.count.toLong + centerLine.width.count.toLong + rightLine.width.count.toLong)
                .min(Int.MaxValue.toLong)
                .toInt
            Vector(
              RawLayoutNode(
                kind = NodeKind.Leaf,
                label = None,
                identity = NodeIdentity.Passive(None),
                assigned = Rect.atOrigin(size),
                intrinsic = Viewport(Columns(minW), Rows(1))
              )
            )
        )
      ,
      LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(1))))),
      (_, _) =>
        val minW =
          (leftLine.width.count.toLong + centerLine.width.count.toLong + rightLine.width.count.toLong)
            .min(Int.MaxValue.toLong)
            .toInt
        Viewport(Columns(minW), Rows(1))
    )
  end statusBar

  def emptyState[M](
      title: String,
      detail: String,
      action: Option[View[M]]
  ): View[M] =
    val heading = View.line(Line.plain(title, Tone.Heading), align = Alignment.Center)
    val body = View.paragraph(detail, Wrap.Word, Tone.Hint, Alignment.Center)
    val pieces: Vector[View[M]] = action match
      case Some(act) =>
        Vector(heading, body, act.fitWidth.align(horizontal = Alignment.Center))
      case None =>
        Vector(heading, body)
    View
      .vstack(gap = Rows(1), align = CrossAlign.Center)(pieces*)
      .fitHeight
      .align(Alignment.Center, VerticalAlignment.Middle)
  end emptyState
end Chrome
