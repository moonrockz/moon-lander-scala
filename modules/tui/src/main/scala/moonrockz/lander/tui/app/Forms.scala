package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

private object Forms:
  def checkbox[M](id: Id, label: String, state: CheckState)(onToggle: CheckState => M): View[M] =
    val clean = PrintableCells.sanitize(label).value
    val naturalW = Line.plain(s"> [x] $clean").width
    View
      .interactiveControl(id)(
        handle = {
          case Key.Enter | Key.Text(' ') => Some(onToggle(state.toggle))
          case _ => None
        },
        onMouse = (_, ev, _, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) => Some(onToggle(state.toggle))
            case _ => None
        ,
        measure = (_, _) => Viewport(naturalW, Rows(1))
      ) { (_, focus) =>
        val cue = if focus == Focus.Active then "> " else "  "
        val box = if state.isChecked then "[x] " else "[ ] "
        val tone = if focus == Focus.Active then Tone.Active
        else if state.isChecked then Tone.Success
        else Tone.Normal
        Block(
          Vector(
            Line.plain(cue + box, tone) ++ Line
              .plain(clean, if focus == Focus.Active then Tone.Active else Tone.Normal)
          )
        )
      }
      .height(Rows(1))
  end checkbox

  def toggle[M](id: Id, label: String, state: ToggleState)(onToggle: ToggleState => M): View[M] =
    val clean = PrintableCells.sanitize(label).value
    val naturalW = Line.plain(s"> [○ OFF] $clean").width
    View
      .interactiveControl(id)(
        handle = {
          case Key.Enter | Key.Text(' ') => Some(onToggle(state.toggle))
          case Key.Left if state.isOn => Some(onToggle(ToggleState.Off))
          case Key.Right if !state.isOn => Some(onToggle(ToggleState.On))
          case _ => None
        },
        onMouse = (_, ev, _, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) => Some(onToggle(state.toggle))
            case _ => None
        ,
        measure = (_, _) => Viewport(naturalW, Rows(1))
      ) { (_, focus) =>
        val cue = if focus == Focus.Active then "> " else "  "
        val pill = if state.isOn then Line.plain("[● ON ]", Tone.Success)
        else Line.plain("[○ OFF]", Tone.Hint)
        val lblTone = if focus == Focus.Active then Tone.Active else Tone.Normal
        Block(Vector(Line.plain(cue, lblTone) ++ pill ++ Line.plain(" " + clean, lblTone)))
      }
      .height(Rows(1))
  end toggle

  def radioGroup[A, M](
      id: Id,
      options: Vector[A],
      selected: A,
      orientation: Orientation
  )(label: A => String, onSelect: A => M): View[M] =
    if options.isEmpty then View.text("No options", Tone.Hint)
    else
      val labels = options.map(o => PrintableCells.sanitize(label(o)).value)
      val selectedIdx = options.indexOf(selected)
      def moveBy(delta: Int): Option[M] =
        val next =
          if selectedIdx < 0 then 0
          else (selectedIdx + delta).max(0).min(options.size - 1)
        Option.when(next != selectedIdx || selectedIdx < 0)(onSelect(options(next)))

      orientation match
        case Orientation.Vertical =>
          def windowStart(height: Rows): Rows =
            val cur = selectedIdx.max(0)
            Rows((cur - height.count / 2).min(options.size - height.count))
          val naturalW =
            labels.iterator.map(l => Line.plain(s"> (●) $l").width.count).maxOption.getOrElse(6)
          View
            .interactiveControl(id)(
              handle = {
                case Key.Up | Key.Text('k') => moveBy(-1)
                case Key.Down | Key.Text('j') => moveBy(1)
                case Key.Home => Option.when(selectedIdx != 0)(onSelect(options.head))
                case Key.End => Option.when(selectedIdx != options.size - 1)(onSelect(options.last))
                case Key.Enter | Key.Text(' ') =>
                  val idx = selectedIdx.max(0)
                  Some(onSelect(options(idx)))
                case _ => None
              },
              onMouse = (size, ev, localPt, _, _) =>
                ev.action match
                  case MouseAction.Press(MouseButton.Left) =>
                    val idx = windowStart(size.rows).count + localPt.row.count
                    options.lift(idx).map(onSelect)
                  case MouseAction.Wheel(WheelDirection.Up) => moveBy(-1)
                  case MouseAction.Wheel(WheelDirection.Down) => moveBy(1)
                  case _ => None
              ,
              measure = (_, _) => Viewport(Columns(naturalW), Rows(options.size))
            ) { (size, focus) =>
              val start = windowStart(size.rows).count
              Block(labels.slice(start, start + size.rows.count).zipWithIndex.map { (text, i) =>
                val idx = start + i
                val isSel = idx == selectedIdx
                val cue =
                  if focus == Focus.Active && (isSel || (selectedIdx < 0 && idx == 0)) then "> "
                  else "  "
                val dot = if isSel then "(●) " else "( ) "
                val tone = if focus == Focus.Active && isSel then Tone.Active
                else if isSel then Tone.Success
                else Tone.Normal
                Line.plain(cue + dot, tone) ++ Line
                  .plain(text, if focus == Focus.Active && isSel then Tone.Active else Tone.Normal)
              })
            }
            .fitHeight
        case Orientation.Horizontal =>
          def segments(focus: Focus): Vector[Line] =
            labels.zipWithIndex.map { (text, i) =>
              val isSel = i == selectedIdx
              val dot = if isSel then "(●) " else "( ) "
              val sep = if i + 1 < labels.size then "  " else ""
              val tone = if focus == Focus.Active && isSel then Tone.Active
              else if isSel then Tone.Success
              else Tone.Normal
              Line.plain(dot + text + sep, tone)
            }
          def startShift(segs: Vector[Line], width: Columns): Columns =
            val focusIdx = selectedIdx.max(0)
            val before = segs.take(focusIdx).map(_.width.count).sum
            Columns((before + segs(focusIdx).width.count - width.count).min(before))
          val naturalW = Columns(segments(Focus.Inactive).map(_.width.count).sum + 2)
          View
            .interactiveControl(id)(
              handle = {
                case Key.Left | Key.Text('h') => moveBy(-1)
                case Key.Right | Key.Text('l') => moveBy(1)
                case Key.Home => Option.when(selectedIdx != 0)(onSelect(options.head))
                case Key.End => Option.when(selectedIdx != options.size - 1)(onSelect(options.last))
                case Key.Enter | Key.Text(' ') =>
                  val idx = selectedIdx.max(0)
                  Some(onSelect(options(idx)))
                case _ => None
              },
              onMouse = (size, ev, localPt, _, priorFocus) =>
                ev.action match
                  case MouseAction.Press(MouseButton.Left) =>
                    val segs = segments(priorFocus)
                    val cueW = if size.columns.count >= 4 then 2 else 0
                    if localPt.column.count < cueW then None
                    else
                      val avail = Columns((size.columns.count - cueW).max(0))
                      val shift = startShift(segs, avail).count
                      val targetCol = localPt.column.count - cueW + shift
                      var cursor = 0
                      var found: Option[A] = None
                      var i = 0
                      while i < segs.size && found.isEmpty do
                        val w = segs(i).width.count
                        if targetCol >= cursor && targetCol < cursor + w then
                          found = Some(options(i))
                        cursor += w
                        i += 1
                      found.map(onSelect)
                    end if
                  case MouseAction.Wheel(WheelDirection.Up | WheelDirection.Left) => moveBy(-1)
                  case MouseAction.Wheel(WheelDirection.Down | WheelDirection.Right) => moveBy(1)
                  case _ => None
              ,
              measure = (_, _) => Viewport(naturalW, Rows(1))
            ) { (size, focus) =>
              val segs = segments(focus)
              val cue = if size.columns.count >= 4 then
                Line.plain(
                  if focus == Focus.Active then "> " else "  ",
                  if focus == Focus.Active then Tone.Active else Tone.Normal
                )
              else Line.plain("")
              val avail = Columns((size.columns.count - cue.width.count).max(0))
              val shift = startShift(segs, avail)
              val strip = segs.reduce(_ ++ _).drop(shift).clip(avail)
              Block(Vector(cue ++ strip))
            }
            .height(Rows(1))
      end match
    end if
  end radioGroup

  def multiSelect[A, M](
      id: Id,
      options: Vector[A],
      state: MultiSelectState[A]
  )(label: A => String, change: MultiSelectState[A] => M): View[M] =
    if options.isEmpty then View.text("No options", Tone.Hint)
    else
      val labels = options.map(o => PrintableCells.sanitize(label(o)).value)
      val row = state.cursor.count.min(options.size - 1)
      def windowStart(height: Rows): Rows =
        Rows((row - height.count / 2).min(options.size - height.count))
      val optionCount = OptionCount.of(options)
      def go(to: Int): Option[M] =
        val clamped = to.max(0).min(options.size - 1)
        Option.when(clamped != row)(change(state.move(Rows(clamped), optionCount)))
      val naturalW =
        labels.iterator.map(l => Line.plain(s"> [x] $l").width.count).maxOption.getOrElse(6)
      View
        .interactiveControl(id)(
          handle = {
            case Key.Up | Key.Text('k') => go(row - 1)
            case Key.Down | Key.Text('j') => go(row + 1)
            case Key.Home | Key.Text('g') => go(0)
            case Key.End | Key.Text('G') => go(options.size - 1)
            case Key.PageUp => go(row - 4)
            case Key.PageDown => go(row + 4)
            case Key.Enter | Key.Text(' ') => Some(change(state.toggleAt(Rows(row), options)))
            case _ => None
          },
          onMouse = (size, ev, localPt, _, _) =>
            ev.action match
              case MouseAction.Press(MouseButton.Left) =>
                val idx = windowStart(size.rows).count + localPt.row.count
                Option.when(idx >= 0 && idx < options.size)(
                  change(state.toggleAt(Rows(idx), options))
                )
              case MouseAction.Wheel(WheelDirection.Up) => go(row - 1)
              case MouseAction.Wheel(WheelDirection.Down) => go(row + 1)
              case _ => None
          ,
          measure = (_, _) => Viewport(Columns(naturalW), Rows(options.size))
        ) { (size, focus) =>
          val start = windowStart(size.rows).count
          Block(options.slice(start, start + size.rows.count).zipWithIndex.map { (item, i) =>
            val idx = start + i
            val isCur = idx == row
            val isSel = state.selected(item)
            val cue = if !isCur then "  " else if focus == Focus.Active then "> " else "* "
            val box = if isSel then "[x] " else "[ ] "
            val tone = if isCur && focus == Focus.Active then Tone.Active
            else if isSel then Tone.Success
            else Tone.Normal
            Line.plain(cue + box, tone) ++ Line.plain(
              labels(idx),
              if isCur && focus == Focus.Active then Tone.Active else Tone.Normal
            )
          })
        }
        .fitHeight

  def inlineInput[M](
      id: Id,
      draft: Input,
      placeholder: String,
      mask: InputMask
  )(onEdit: Input => M, onSubmit: Option[String => M]): View[M] =
    val cleanPlaceholder = PrintableCells.sanitize(placeholder).value
    val naturalW = Columns(
      (if draft.isEmpty then Line.plain(cleanPlaceholder).width.count
       else if mask == InputMask.Masked then draft.size
       else Line.plain(draft.text).width.count) .max(12) + 4
    )
    View.themed { theme =>
      View
        .interactiveControl(id)(
          handle = {
            case Key.Enter => onSubmit.map(_(draft.text))
            case key if Input.isEditKey(key) => Some(onEdit(draft.edit(key)))
            case _ => None
          },
          onPaste = paste =>
            val next = draft.paste(paste)
            Some(onEdit(next))
          ,
          onMouse = (size, ev, localPt, _, priorFocus) =>
            ev.action match
              case MouseAction.Press(MouseButton.Left) =>
                val prefixW = if size.columns.count >= 4 then 2 else 0
                val innerW = Columns((size.columns.count - prefixW).max(0))
                val textCol = Columns((localPt.column.count - prefixW).max(0))
                val moved = draft.moveToColumn(textCol, innerW, priorFocus, mask)
                Option.when(moved != draft)(onEdit(moved))
              case _ => None
          ,
          measure = (_, _) => Viewport(naturalW, Rows(1))
        ) { (size, focus) =>
          val prefixW = if size.columns.count >= 4 then 2 else 0
          val cue =
            if prefixW == 0 then Line.plain("")
            else
              Line.plain(
                if focus == Focus.Active then "> " else "  ",
                if focus == Focus.Active then Tone.Active else Tone.Normal
              )
          val innerW = Columns((size.columns.count - prefixW).max(0))
          val decorated =
            if theme.roles.contains(Role.Input) then
              val inputStyle = theme.style(Role.Input)
              val inputTheme = theme.copy(normal = inputStyle)
              draft
                .draw(innerW, inputTheme, focus, mask, cleanPlaceholder)
                .pad(innerW)
                .resolve(inputTheme)
            else draft.draw(innerW, theme, focus, mask, cleanPlaceholder).pad(innerW)
          Block(Vector((cue ++ decorated).clip(size.columns)))
        }
        .height(Rows(1))
    }
  end inlineInput

  def select[A, M](
      id: Id,
      options: Vector[A],
      state: SelectState[A]
  )(label: A => String, change: SelectState[A] => M): View[M] =
    val selectedLabel = PrintableCells.sanitize(label(state.selected)).value
    val optionLabels = options.map(o => PrintableCells.sanitize(label(o)).value)
    val selectedW = Line.plain(selectedLabel).width.count
    val widestOption = optionLabels.iterator
      .map(l => Line.plain(l).width.count)
      .maxOption
      .getOrElse(selectedW)
    val triggerW = Columns(widestOption.max(selectedW) + 8)

    val trigger = View
      .interactiveControl(id)(
        handle = {
          case Key.Enter | Key.Text(' ') | Key.Down | Key.Up if options.nonEmpty =>
            Some(change(state.open(options)))
          case _ => None
        },
        onMouse = (_, ev, _, _, _) =>
          ev.action match
            case MouseAction.Press(MouseButton.Left) if options.nonEmpty =>
              Some(change(state.open(options)))
            case _ => None
        ,
        measure = (_, _) => Viewport(triggerW, Rows(1))
      ) { (_, focus) =>
        val cue = if focus == Focus.Active then "> " else "  "
        val arrow = if state.isOpen then "▴" else "▾"
        val tone = if focus == Focus.Active then Tone.Active else Tone.Normal
        Block(Vector(Line.plain(s"$cue[ $selectedLabel $arrow ]", tone)))
      }
      .height(Rows(1))

    state match
      case SelectState.Closed(_) => trigger
      case openState @ SelectState.Open(sel, rawHi) =>
        if options.isEmpty then trigger
        else
          val clampedHi = rawHi.count.min(options.size - 1)
          val popupId = id.child("popup")
          def windowStart(height: Rows): Rows =
            Rows((clampedHi - height.count / 2).min(options.size - height.count))
          val optionCount = OptionCount.of(options)
          val popupBody = View.themed { theme =>
            val surfaceStyle = theme.roles.getOrElse(Role.Popover, theme.style(Role.Menu))
            val local = theme.copy(normal = theme.normal ++ surfaceStyle)
            val popupControl = View.interactiveControl(popupId)(
              handle = {
                case Key.Up | Key.Text('k') =>
                  Some(change(openState.move(RowDelta(-1), optionCount)))
                case Key.Down | Key.Text('j') =>
                  Some(change(openState.move(RowDelta(1), optionCount)))
                case Key.Home => Some(change(openState.highlight(Rows(0), optionCount)))
                case Key.End =>
                  Some(change(openState.highlight(Rows(options.size - 1), optionCount)))
                case Key.PageUp => Some(change(openState.move(RowDelta(-4), optionCount)))
                case Key.PageDown => Some(change(openState.move(RowDelta(4), optionCount)))
                case Key.Enter | Key.Text(' ') => Some(change(openState.commit(options)))
                case Key.Escape => Some(change(openState.cancel))
                case _ => None
              },
              onMouse = (size, ev, localPt, _, _) =>
                ev.action match
                  case MouseAction.Press(MouseButton.Left) =>
                    val idx = windowStart(size.rows).count + localPt.row.count
                    options.lift(idx).map(chosen => change(SelectState.Closed(chosen)))
                  case MouseAction.Wheel(WheelDirection.Up) =>
                    Some(change(openState.move(RowDelta(-1), optionCount)))
                  case MouseAction.Wheel(WheelDirection.Down) =>
                    Some(change(openState.move(RowDelta(1), optionCount)))
                  case _ => None
              ,
              backdrop = Some(change(openState.cancel))
            ) { (area, _) =>
              val start = windowStart(area.rows).count
              Block(options.slice(start, start + area.rows.count).zipWithIndex.map { (opt, i) =>
                val idx = start + i
                val isHi = idx == clampedHi
                val isCur = opt == sel
                val cue = if isHi then ">" else if isCur then "*" else " "
                val style = if isHi then local.style(Role.MenuSelected, Tone.Active)
                else local.normal
                Line.plain(s"$cue ${optionLabels(idx)}").pad(area.columns).paint(style)
              })
            }
            val frameRole =
              theme.roles.getOrElse(Role.PopoverFrame, theme.style(Role.Frame, Tone.Hint))
            popupControl
              .border("Select")
              .withTheme(local.updated(Role.Frame, frameRole).updated(Role.Title, frameRole))
              .modal
          }
          val popupW = Columns((widestOption + 5).max(12))
          val popupH = Rows(options.size.min(8) + 2)
          // Attach portal directly so even at 0x0 viewport `Kit.scroll` preserves modal isolation.
          trigger.popover(
            id,
            popupBody,
            Viewport(popupW, popupH),
            Placement.BelowStart,
            Some(change(openState.cancel))
          )
    end match
  end select

  def field[M](
      label: String,
      control: View[M],
      note: FieldNote
  ): View[M] =
    val cleanLabel = PrintableCells.sanitize(label).value
    val footerOpt: Option[View[Nothing]] = note match
      case FieldNote.None => None
      case FieldNote.Hint(h) => Some(View.paragraph(h, Wrap.Word, Tone.Hint))
      case FieldNote.Error(e) => Some(View.paragraph(e, Wrap.Word, Tone.Failure))
    val labelView = View.text(cleanLabel, Tone.Heading)
    val children = Vector(labelView, control) ++ footerOpt.toVector
    View.vstack()(children*).fitHeight

  def validationSummaryStatic(issues: Vector[ValidationIssue]): View[Nothing] =
    if issues.isEmpty then
      new View(
        (_, _) => Layout(Vector.empty, _ => Block.empty),
        LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(0))))),
        (_, _) => Viewport(Columns(0), Rows(0))
      )
    else
      val lines = issues.map { issue =>
        Line.plain(s"! ${issue.label.value}: ", Tone.Failure) ++ Line.plain(issue.message.value)
      }
      Chrome
        .card(
          Some(s"Validation (${issues.size})"),
          Some(Line.plain(s" ${Severity.Error.tag} ", Tone.Failure)),
          None
        )(
          View.richText(lines, Wrap.Word)
        )
        .fitHeight

  def validationSummaryInteractive[M](
      id: Id,
      issues: Vector[ValidationIssue],
      cursor: Rows
  )(move: Rows => M, jump: Id => M): View[M] =
    if issues.isEmpty then
      new View(
        (_, _) => Layout(Vector.empty, _ => Block.empty),
        LayoutSpec(height = AxisSpec(Some(Sizing.Fixed(Rows(0))))),
        (_, _) => Viewport(Columns(0), Rows(0))
      )
    else
      val row = cursor.count.min(issues.size - 1)
      def windowStart(height: Rows): Rows =
        Rows((row - height.count / 2).min(issues.size - height.count))
      def go(to: Int): Option[M] =
        val clamped = to.max(0).min(issues.size - 1)
        Option.when(clamped != row)(move(Rows(clamped)))
      val rows = issues.map(issue => s"${issue.label.value}: ${issue.message.value}")
      val naturalW =
        rows.iterator.map(r => Line.plain(s"> ! $r").width.count).maxOption.getOrElse(16)
      val listControl = View
        .interactiveControl(id)(
          handle = {
            case Key.Up | Key.Text('k') => go(row - 1)
            case Key.Down | Key.Text('j') => go(row + 1)
            case Key.Home => go(0)
            case Key.End => go(issues.size - 1)
            case Key.Enter | Key.Text(' ') => issues.lift(row).flatMap(_.field).map(jump)
            case _ => None
          },
          onMouse = (size, ev, localPt, _, _) =>
            ev.action match
              case MouseAction.Press(MouseButton.Left) =>
                val idx = windowStart(size.rows).count + localPt.row.count
                issues.lift(idx).flatMap { issue =>
                  issue.field.map(jump).orElse(Option.when(idx != row)(move(Rows(idx))))
                }
              case MouseAction.Wheel(WheelDirection.Up) => go(row - 1)
              case MouseAction.Wheel(WheelDirection.Down) => go(row + 1)
              case _ => None
          ,
          measure = (_, _) => Viewport(Columns(naturalW), Rows(issues.size))
        ) { (size, focus) =>
          val start = windowStart(size.rows).count
          Block(rows.slice(start, start + size.rows.count).zipWithIndex.map { (text, i) =>
            val idx = start + i
            val isCur = idx == row
            val cue = if !isCur then "  " else if focus == Focus.Active then "> " else "* "
            val tone = if isCur && focus == Focus.Active then Tone.Active else Tone.Failure
            Line.plain(cue + "! ", tone) ++ Line
              .plain(text, if isCur && focus == Focus.Active then Tone.Active else Tone.Normal)
          })
        }
        .fitHeight
      Chrome
        .card(
          Some(s"Validation (${issues.size})"),
          Some(Line.plain(s" ${Severity.Error.tag} ", Tone.Failure)),
          None
        )(
          listControl
        )
        .fitHeight
  end validationSummaryInteractive
end Forms
