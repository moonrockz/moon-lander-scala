package moonrockz.lander.tui

import java.nio.charset.Charset

/** Only the SGR encoder can turn a parameter into wire text. */
private[tui] object Sgr:
  opaque type Parameter = String

  enum Layer(val base: Int):
    case Foreground extends Layer(30)
    case Background extends Layer(40)

  def color(ink: Ink, layer: Layer): Parameter = ink match
    case Ink.Rgb(rgb) =>
      (layer.base + 8).toString + ";2;" + rgb.red + ";" + rgb.green + ";" + rgb.blue
    case named => (layer.base + named.ordinal).toString

  def attribute(value: Attribute): Parameter = value match
    case Attribute.Bold => "1"
    case Attribute.Dim => "2"
    case Attribute.Italic => "3"
    case Attribute.Underline => "4"
    case Attribute.Reverse => "7"
    case Attribute.Strike => "9"

  def start(parameters: Iterator[Parameter], out: java.io.PrintWriter): Unit =
    out.print("\u001b[" + parameters.mkString(";") + "m")
end Sgr

private[tui] object TerminalStyle:
  import Sgr.{Layer, attribute, color}

  private def ascii(c: Char): Char = c match
    case '─' | '━' | '═' => '-'
    case '│' | '┃' | '║' => '|'
    case '┆' => ':'
    case '┄' => '.'
    case c if c <= '~' => c
    case _ => '+'

  private def isBoxDrawing(c: Char): Boolean = c >= '─' && c <= '╿'

  def write(span: TextRun, palette: Tui.Palette, charset: Charset, out: java.io.PrintWriter): Unit =
    val text = span.text.value
    val cells =
      if text.forall(_ <= '~') || charset.newEncoder().canEncode(text) then text
      else
        val encoder = charset.newEncoder()
        span.text.clusters.iterator.map { cluster =>
          val value = cluster.value
          if encoder.canEncode(value) then value
          else if value.length == 1 && isBoxDrawing(value.charAt(0)) then
            ascii(value.charAt(0)).toString
          else "?" * cluster.width.count
        }.mkString
    val style = span.style
    if cells.isEmpty || palette == Tui.Palette.Mono || style == Style.default then out.print(cells)
    else
      val codes: Iterator[Sgr.Parameter] =
        Attribute.values.iterator.filter(style.attributes).map(attribute) ++
          style.foreground.iterator.map(color(_, Layer.Foreground)) ++ style.background.iterator
            .map(
              color(_, Layer.Background)
            )
      if codes.hasNext then
        Sgr.start(codes, out)
        out.print(cells)
        out.print("\u001b[0m")
      else out.print(cells)
  end write
end TerminalStyle
