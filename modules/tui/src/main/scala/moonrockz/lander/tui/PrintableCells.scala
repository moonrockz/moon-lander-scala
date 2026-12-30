package moonrockz.lander.tui

/** Printable ASCII only. Each character occupies exactly one terminal column. */
opaque type PrintableCells = String

object PrintableCells:
  def sanitize(raw: String): PrintableCells =
    raw.map(c => if c >= ' ' && c <= '~' then c else '?')

  private[tui] def spaces(width: Columns): PrintableCells = " " * width.count

  extension (cells: PrintableCells)
    def value: String = cells
    def width: Columns = Columns(cells.length)
    private[tui] def take(columns: Columns): PrintableCells =
      cells.substring(0, columns.count.min(cells.length))
    private[tui] def drop(columns: Columns): PrintableCells =
      cells.substring(columns.count.min(cells.length))
