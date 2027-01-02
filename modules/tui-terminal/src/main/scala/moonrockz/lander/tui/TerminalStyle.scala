package moonrockz.lander.tui

import java.nio.charset.Charset
import moonrockz.lander.tui.app.{EffectiveStyle, TailErase}

/** Only the SGR encoder can turn a parameter into wire text. */
private[tui] object Sgr:
  opaque type Parameter = String

  val reset: Parameter = "0"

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

  private def encodeText(text: PrintableCells, charset: Charset): String =
    val raw = text.value
    if raw.forall(_ <= '~') || charset.newEncoder().canEncode(raw) then raw
    else
      val encoder = charset.newEncoder()
      text.clusters.iterator.map { cluster =>
        val value = cluster.value
        if encoder.canEncode(value) then value
        else if value.length == 1 && isBoxDrawing(value.charAt(0)) then
          ascii(value.charAt(0)).toString
        else "?" * cluster.width.count
      }.mkString

  def write(span: TextRun, palette: Tui.Palette, charset: Charset, out: java.io.PrintWriter): Unit =
    val cells = encodeText(span.text, charset)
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

  /** Write a contiguous sequence of runs with normalized `EffectiveStyle` SGR delta coalescing.
    * Skips empty runs without changing SGR, suppresses redundant resets across matching effective
    * styles (including `Emphasis.Off`), preserves charset fallback and `Palette.Mono`, and always
    * resets SGR before `\u001b[K` when `tail == TailErase.ClearToEol` (BCE-safe).
    */
  def writeSequence(
      spans: Vector[TextRun],
      palette: Tui.Palette,
      charset: Charset,
      out: java.io.PrintWriter,
      tail: TailErase = TailErase.KeepTail
  ): Unit =
    palette match
      case Tui.Palette.Mono =>
        var i = 0
        while i < spans.size do
          val cells = encodeText(spans(i).text, charset)
          if cells.nonEmpty then out.print(cells)
          i += 1
        if tail == TailErase.ClearToEol then out.print("\u001b[K")
      case Tui.Palette.Colorful =>
        var active = EffectiveStyle.default
        var i = 0
        while i < spans.size do
          val span = spans(i)
          val cells = encodeText(span.text, charset)
          if cells.nonEmpty then
            val next = EffectiveStyle.of(span.style)
            if next != active then
              if next.isDefault then out.print("\u001b[0m")
              else
                val removedAttr = active.attributes.exists(a => !next.attributes.contains(a))
                val clearedFg = active.foreground.isDefined && next.foreground.isEmpty
                val clearedBg = active.background.isDefined && next.background.isEmpty
                if removedAttr || clearedFg || clearedBg then
                  val codes: Iterator[Sgr.Parameter] =
                    Iterator.single(Sgr.reset) ++
                      Attribute.values.iterator.filter(next.attributes.contains).map(attribute) ++
                      next.foreground.iterator.map(color(_, Layer.Foreground)) ++
                      next.background.iterator.map(color(_, Layer.Background))
                  Sgr.start(codes, out)
                else
                  val codes: Iterator[Sgr.Parameter] =
                    Attribute.values.iterator
                      .filter(a => next.attributes.contains(a) && !active.attributes.contains(a))
                      .map(attribute) ++
                      next.foreground.iterator
                        .filter(_ => next.foreground != active.foreground)
                        .map(color(_, Layer.Foreground)) ++
                      next.background.iterator
                        .filter(_ => next.background != active.background)
                        .map(color(_, Layer.Background))
                  if codes.hasNext then Sgr.start(codes, out)
                end if
              end if
              active = next
            end if
            out.print(cells)
          end if
          i += 1
        end while
        tail match
          case TailErase.ClearToEol =>
            // Always emit SGR reset strictly before \u001b[K so BCE terminals never bleed background.
            out.print("\u001b[0m\u001b[K")
          case TailErase.KeepTail =>
            if !active.isDefault then out.print("\u001b[0m")
  end writeSequence
end TerminalStyle
