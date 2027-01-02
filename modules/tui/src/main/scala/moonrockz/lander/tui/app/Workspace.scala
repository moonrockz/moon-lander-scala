package moonrockz.lander.tui.app

import moonrockz.lander.tui.{View as Block, *}

/** A reusable action for a focused view and its help strip. First matching shortcut wins. */
final case class Shortcut[+M](key: Key, label: String, message: M):
  def hint: Line = hint(Theme.dark)

  def hint(theme: Theme): Line =
    val name = key match
      case Key.Text(' ') => "Space"
      case Key.Text(c) => c.toString
      case Key.Cluster(kc) => kc.value
      case Key.Escape => "Esc"
      case Key.Ctrl(letter) => s"Ctrl+$letter"
      case Key.Chord(chord) => chord.label
      case other => other.toString
    val keyPart = Line.plain(name, Tone.Active)
    val caption = Line.plain(" " + label, Tone.Hint)
    def part(value: Line, role: Role) =
      theme.roles.get(role).fold(value)(s => value.paint(theme.normal ++ s))
    part(keyPart, Role.Hotkey) ++ part(caption, Role.Caption)
end Shortcut

object Shortcut:
  private[app] def row(keys: Seq[Shortcut[?]], theme: Theme, width: Columns): Line =
    val line = keys
      .distinctBy(_.key)
      .iterator
      .map(_.hint(theme))
      .reduceOption(_ ++ Line.plain("   ") ++ _)
      .getOrElse(Line.plain(""))
    theme.roles.get(Role.Caption) match
      case None => line.clip(width)
      case Some(style) =>
        line.pad(width).mapStyle { span =>
          if span.tone == Tone.Normal then theme.normal ++ style
          else span.styled(theme).style
        }
end Shortcut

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
    parts.reverseIterator.find(p => p.routing != Routing.Normal || p.portals.nonEmpty).getOrElse {
      def activePane(focus: Drawing): Option[Layout[M]] =
        parts
          .find(_.targets.exists(t => focus.pane.contains(t.id)))
          .orElse(parts.headOption)
      Layout(
        parts.flatMap(_.bindings),
        focus => activePane(focus).fold(Block.empty)(_.draw(focus)),
        Routing.Normal,
        focus => activePane(focus).fold(Vector.empty)(_.regionsFor(focus)),
        None,
        focus => activePane(focus).fold(Vector.empty)(_.anchorsFor(focus)),
        Vector.empty,
        focus => activePane(focus).fold(Vector.empty)(_.toastsFor(focus)),
        inspectFor = focus => activePane(focus).fold(Vector.empty)(_.inspectFor(focus)),
        activeBindingsFor =
          Some(focus => activePane(focus).fold(Vector.empty)(_.activeBindings(focus)))
      )
    }
  )
end Workspace
