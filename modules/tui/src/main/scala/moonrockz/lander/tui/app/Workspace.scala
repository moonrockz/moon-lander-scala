package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** A reusable action for a focused view and its help strip. First matching shortcut wins. */
final case class Shortcut[+M](key: Key, label: String, message: M):
  def hint: Line =
    val name = key match
      case Key.Text(' ') => "Space"
      case Key.Text(c) => c.toString
      case Key.Escape => "Esc"
      case Key.Ctrl(letter) => s"Ctrl+$letter"
      case other => other.toString
    Line.plain(name, Tone.Active) ++ Line.plain(" " + label, Tone.Hint)

object Shortcut:
  private[app] def row(keys: Seq[Shortcut[?]]): Line =
    keys
      .distinctBy(_.key)
      .iterator
      .map(_.hint)
      .reduceOption(_ ++ Line.plain("   ") ++ _)
      .getOrElse(Line.plain(""))

object Workspace:
  enum Mode:
    case Split, Zoom

  /** Stack side panels beside the preview. On small screens, paint the active panel alone. Give
    * each panel a focusable child to make it reachable in compact mode.
    */
  def apply[M](
      side: Vector[View[M]],
      main: View[M],
      sidebar: Columns = Columns(32),
      mode: Mode = Mode.Split
  ): View[M] = View.responsive { size =>
    val width = size.columns.count
    if side.isEmpty then main
    else if mode == Mode.Zoom || width < 44 || size.rows.count / side.size < 3 then
      deck(side :+ main)
    else
      val left = Columns(sidebar.count.max(16).min(width - 24))
      View.row(View.column(side*).width(left), main)
  }

  private def deck[M](panes: Vector[View[M]]): View[M] = new View((size, theme) =>
    val parts = panes.map(_.layout(size, theme))
    parts.reverseIterator.find(_.routing != Routing.Normal).getOrElse {
      Layout(
        parts.flatMap(_.bindings),
        focus =>
          val selected = parts.find(_.targets.exists(t => focus.pane.contains(t.id)))
          selected.orElse(parts.headOption).fold(Block.empty)(_.draw(focus))
      )
    }
  )
end Workspace
