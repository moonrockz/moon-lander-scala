package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** Single-line draft. Only printable cells can be inserted. */
final case class Input private (private val cells: PrintableCells, caret: Columns):
  def text: String = cells.value

  def edit(key: Key): Input =
    val pos = caret.count
    def at(column: Columns) = copy(caret = Columns(column.count.min(text.length)))
    def splice(remove: Columns, insert: String) =
      Input(
        PrintableCells.sanitize(text.patch(pos, insert, remove.count)),
        Columns(pos + insert.length)
      )
    key match
      case Key.Left => at(Columns(pos - 1))
      case Key.Right => at(Columns(pos + 1))
      case Key.Home | Key.Ctrl(Control.A) => at(Columns(0))
      case Key.End | Key.Ctrl(Control.E) => at(cells.width)
      case Key.Ctrl(Control.U) => Input(cells.drop(caret), Columns(0))
      case Key.Ctrl(Control.K) => Input(cells.take(caret), caret)
      case Key.Backspace if pos > 0 => at(Columns(pos - 1)).edit(Key.Delete)
      case Key.Delete => splice(Columns(1), "")
      case Key.Text(c) if c >= ' ' && c <= '~' => splice(Columns(0), c.toString)
      case _ => this
  end edit

  private[app] def draw(width: Columns, theme: Theme): Line =
    val start = (caret.count - width.count + 1).max(0).min(caret.count)
    val before = text.slice(start, caret.count)
    Line.plain(before) ++ Line.styled("|", theme.roles.getOrElse(Role.Caret, Style.bold.reverse)) ++
      Line.plain(text.drop(caret.count).take(width.count))
end Input

object Input:
  def apply(raw: String = ""): Input =
    val cells = PrintableCells.sanitize(raw)
    new Input(cells, cells.width)
