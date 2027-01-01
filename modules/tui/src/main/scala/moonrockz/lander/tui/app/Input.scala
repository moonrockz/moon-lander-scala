package moonrockz.lander.tui.app

import moonrockz.lander.tui.*

/** Single-line draft. Navigation and deletion step by grapheme cluster; `caret` is in display
  * columns.
  */
final case class Input private (
    private val clusters: Vector[Grapheme],
    private val index: Int,
    caret: Columns
):
  def text: String = PrintableCells.fromClusters(clusters).value

  private def at(nextIndex: Int): Input =
    val clamped = nextIndex.max(0).min(clusters.size)
    val col = Columns(clusters.iterator.take(clamped).map(_.width.count).sum)
    Input(clusters, clamped, col)

  def edit(key: Key): Input =
    key match
      case Key.Left => at(index - 1)
      case Key.Right => at(index + 1)
      case Key.Home | Key.Ctrl(Control.A) => at(0)
      case Key.End | Key.Ctrl(Control.E) => at(clusters.size)
      case Key.Ctrl(Control.U) => Input(clusters.drop(index), 0, Columns(0))
      case Key.Ctrl(Control.K) => Input(clusters.take(index), index, caret)
      case Key.Backspace if index > 0 => at(index - 1).edit(Key.Delete)
      case Key.Delete if index < clusters.size =>
        Input(clusters.take(index) ++ clusters.drop(index + 1), index, caret)
      case Key.Text(c) if Unicode.isKeyChar(c) =>
        insertClusters(PrintableCells.sanitize(c.toString).clusters)
      case Key.Cluster(kc) =>
        insertClusters(Vector(kc.cluster))
      case _ => this
  end edit

  /** Insert sanitized single-line paste clusters at the caret without triggering shortcuts. */
  def paste(text: PasteText): Input =
    val inserted = text.singleLine.clusters
    if inserted.isEmpty then this else insertClusters(inserted)

  private def insertClusters(inserted: Vector[Grapheme]): Input =
    val next = clusters.take(index) ++ inserted ++ clusters.drop(index)
    val nextIdx = index + inserted.size
    val nextCol = Columns(caret.count + inserted.iterator.map(_.width.count).sum)
    Input(next, nextIdx, nextCol)

  private[app] def draw(width: Columns, theme: Theme): Line =
    if width.count == 0 then Line.plain("")
    else
      val beforeBudget = Columns((width.count - 1).max(0))
      val before = PrintableCells.fromClusters(clusters.take(index)).takeRight(beforeBudget)
      val afterBudget = Columns((width.count - before.width.count - 1).max(0))
      val after = PrintableCells.fromClusters(clusters.drop(index)).take(afterBudget)
      Line.plain(before.value) ++
        Line.styled("|", theme.roles.getOrElse(Role.Caret, Style.bold.reverse)) ++
        Line.plain(after.value)
end Input

object Input:
  def apply(raw: String = ""): Input =
    val cells = PrintableCells.sanitize(raw)
    val items = cells.clusters
    new Input(items, items.size, cells.width)
