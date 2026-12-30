package moonrockz.lander.tui

import java.nio.charset.Charset

private[tui] object TerminalStyle:
  private enum Layer(val base: Int):
    case Foreground extends Layer(30)
    case Background extends Layer(40)

  private def color(ink: Ink, layer: Layer): String = ink match
    case Ink.Rgb(rgb) =>
      (layer.base + 8).toString + ";2;" + rgb.red + ";" + rgb.green + ";" + rgb.blue
    case named => (layer.base + named.ordinal).toString

  private def attribute(value: Attribute): String = value match
    case Attribute.Bold => "1"
    case Attribute.Dim => "2"
    case Attribute.Italic => "3"
    case Attribute.Underline => "4"
    case Attribute.Reverse => "7"
    case Attribute.Strike => "9"

  private def ascii(c: Char): Char = c match
    case '─' | '━' | '═' => '-'
    case '│' | '┃' | '║' => '|'
    case c if c <= '~' => c
    case _ => '+'

  def write(span: TextRun, palette: Tui.Palette, charset: Charset, out: java.io.PrintWriter): Unit =
    val text = span.text.value
    val cells =
      if text.forall(_ <= '~') || charset.newEncoder().canEncode(text) then text
      else text.map(ascii)
    val style = span.style
    if cells.isEmpty || palette == Tui.Palette.Mono || style == Style.default then out.print(cells)
    else
      val codes = Attribute.values.iterator.filter(style.attributes).map(attribute) ++
        style.foreground.iterator.map(color(_, Layer.Foreground)) ++ style.background.iterator.map(
          color(_, Layer.Background)
        )
      if codes.hasNext then out.print("\u001b[" + codes.mkString(";") + "m" + cells + "\u001b[0m")
      else out.print(cells)
end TerminalStyle
