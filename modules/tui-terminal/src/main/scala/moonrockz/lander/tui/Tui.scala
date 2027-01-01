package moonrockz.lander.tui

import java.io.IOException
import kyo.*
import moonrockz.lander.tui.app.{Action, App, Control, Damage, Key, Snapshot, TestApp}
import org.jline.nativ.CLibrary
import org.jline.terminal.{Attributes, Terminal, TerminalBuilder}
import org.jline.terminal.spi.{SystemStream, TerminalProvider}
import org.jline.utils.NonBlockingReader
import scala.util.control.NonFatal

/** Auto detects a usable terminal. Plain writes one summary to stderr. Machine writes nothing. */
enum Output:
  case Auto, Plain, Machine

/** Interaction only. Auto honors a nonempty NO_COLOR. */
enum Color:
  case Auto, Always, Never

/** Scoped JVM terminal driver. The caller owns the underlying work. */
object Tui:
  /** Poll must return promptly. None means idle. Stop polling once all entries finish. An
    * interactive session stays open for inspection until quit, Ctrl-C or EOF.
    */
  def run[A](
      initial: Board[A],
      view: ProgressView[A],
      output: Output = Output.Auto,
      color: Color = Color.Auto
  )(poll: => Option[Update[A]] < Async): Board[A] < Async =
    runApp(ProgressView.application(initial, view), output, color)(
      poll.map(_.map(ProgressEvent.Report.apply))
    )

  /** Background messages and key presses share one owner. The poll effect must return promptly. */
  def runApp[S, M](app: App[S, M], output: Output = Output.Auto, color: Color = Color.Auto)(
      poll: => Option[M] < Async
  ): S < Async = Sync.defer {
    val mode = policy(output, color, sys.env)
    drive(app, mode, open(), summary => printLines(summary, Palette.Mono))(poll)
  }

  /** One report on stderr. Probe dimensions without acquiring a raw terminal. */
  def printReport(
      output: Output = Output.Auto,
      color: Color = Color.Auto,
      fallback: Columns = Columns(120)
  )(
      render: Columns => View
  ): Unit < Sync = Sync.defer {
    policy(output, color, sys.env) match
      case Mode.Silent => ()
      case Mode.Plain => printLines(render(fallback), Palette.Mono)
      case Mode.Interactive(palette) =>
        val width = try
          if !classOf[CLibrary].getModule.isNativeAccessEnabled then None
          else
            val provider = TerminalProvider.load("jni")
            Option
              .when(SystemStream.values().forall(provider.isSystemStream))(
                CLibrary.getTerminalWidth(2)
              )
              .filter(_ > 0)
        catch case NonFatal(_) | _: LinkageError => None
        width match
          case Some(n) => printLines(render(Columns(n)), palette)
          case None => printLines(render(fallback), Palette.Mono)
  }

  private def printLines(view: View, palette: Palette): Unit =
    val out = System.err
    val writer = new java.io.PrintWriter(out, false, out.charset())
    view.lines.foreach { line =>
      line.spans.foreach(span => TerminalStyle.write(span, palette, out.charset(), writer))
      writer.println()
    }
    writer.flush()

  private[tui] enum Mode:
    case Silent, Plain
    case Interactive(palette: Palette)

  private[tui] enum Palette:
    case Mono, Colorful

  private[tui] def policy(output: Output, color: Color, env: Map[String, String]): Mode =
    val supported = env
      .get("TERM")
      .exists(term =>
        List("xterm", "tmux", "screen", "rxvt", "alacritty", "foot", "wezterm")
          .exists(term.startsWith)
      )
    output match
      case Output.Machine => Mode.Silent
      case Output.Plain => Mode.Plain
      case Output.Auto if !supported || env.contains("CI") => Mode.Plain
      case Output.Auto =>
        val palette = color match
          case Color.Never => Palette.Mono
          case Color.Auto if env.get("NO_COLOR").exists(_.nonEmpty) => Palette.Mono
          case _ => Palette.Colorful
        Mode.Interactive(palette)
  end policy

  final private[tui] class Device(val terminal: Terminal, restore: () => Unit):
    def close(): Unit =
      try terminal.close()
      finally restore()

  private def open(): Option[Device] =
    try
      // Loading JNI without the launcher's opt-in would add a JVM warning to plain output.
      if !classOf[CLibrary].getModule.isNativeAccessEnabled then return None
      val provider = TerminalProvider.load("jni")
      // JLine Attributes omits native fields (including macOS baud rates and spare control
      // characters). Take a complete snapshot before opening JLine and restore it after close.
      val saved = new CLibrary.Termios()
      Option.when(
        SystemStream.values().forall(provider.isSystemStream) &&
          CLibrary.getTerminalWidth(2) > 1 && CLibrary.tcgetattr(0, saved) == 0
      ) {
        val terminal = TerminalBuilder
          .builder()
          .system(true)
          .provider("jni")
          .dumb(false)
          .systemOutput(TerminalBuilder.SystemOutput.SysErr)
          .build()
        new Device(
          terminal,
          () =>
            if CLibrary.tcsetattr(0, CLibrary.TCSANOW, saved) != 0 then
              throw new IOException("cannot restore terminal settings")
        )
      }
    catch case NonFatal(_) | _: LinkageError => None

  private[tui] def session[A](
      initial: Board[A],
      view: ProgressView[A],
      mode: Mode,
      acquire: => Option[Device],
      printSummary: View => Unit
  )(
      poll: => Option[Update[A]] < Async
  ): Board[A] < Async =
    drive(ProgressView.application(initial, view), mode, acquire, printSummary)(
      poll.map(_.map(ProgressEvent.Report.apply))
    )

  private[tui] def drive[S, M](
      app: App[S, M],
      mode: Mode,
      acquire: => Option[Device],
      printSummary: View => Unit
  )(poll: => Option[M] < Async): S < Async =
    def finish(state: S): S < Sync = Sync.defer {
      if mode != Mode.Silent then printSummary(app.summary(state))
      state
    }
    def batch(state: S): S < Async = Async.defer {
      if app.finished(state) then finish(state)
      else
        poll.map {
          case None => Async.sleep(50.millis).andThen(batch(state))
          case Some(message) =>
            app.update(state, message) match
              case Action.Continue(next) => batch(next)
              case Action.Focus(next, _) => batch(next)
              case Action.Exit(end) => finish(end)
        }
    }

    def loop(screen: Screen, runtime: TestApp[S, M], last: Option[Snapshot]): S < Async =
      Async.defer {
        val current = runtime.resize(screen.size)
        screen.draw(current.snapshot.diff(last))
        val keyed = screen.read().fold(current)(current.press)
        if keyed.stopped then keyed.state
        else
          val advance: TestApp[S, M] < Async =
            if app.finished(keyed.state) then keyed
            else poll.map(_.fold(keyed)(keyed.send))
          advance.map { next =>
            if next.stopped then next.state
            else Async.sleep(40.millis).andThen(loop(screen, next, Some(current.snapshot)))
          }
      }

    mode match
      case Mode.Silent | Mode.Plain => batch(app.initial)
      case Mode.Interactive(palette) =>
        // Release synchronously on the owning fiber. A Scope finalizer may still be
        // restoring the device when a caller returns from interruptAwait.
        Sync.acquireReleaseWith(Sync.defer(acquire.map(new Screen(_, palette))))(screen =>
          Sync.defer(screen.foreach(_.close()))
        ) {
          case Some(screen) =>
            Sync.defer { screen.enter(); loop(screen, TestApp(app, screen.size), None) }
          case None => batch(app.initial)
        }
  end drive

  final private class Screen(device: Device, palette: Palette):
    private val terminal = device.terminal
    def enter(): Unit =
      val _ = terminal.enterRawMode()
      val raw = terminal.getAttributes
      raw.setLocalFlag(Attributes.LocalFlag.ISIG, false)
      terminal.setAttributes(raw)
      terminal.writer().print("\u001b[?1049h")
      terminal.flush()

    def close(): Unit =
      try
        terminal.writer().print("\u001b[?1049l")
        terminal.flush()
      finally device.close()

    def size: Viewport =
      val current = terminal.getSize
      // Leave the last column unused to prevent auto-wrap on the bottom row.
      Viewport(Columns(current.getColumns.max(1) - 1), Rows(current.getRows))

    def read(): Option[Key] = terminal.reader().read(1L) match
      case NonBlockingReader.EOF | 4 => Some(Key.Eof)
      case 3 => Some(Key.Interrupt)
      case 10 | 13 => Some(Key.Enter)
      case 9 => Some(Key.Tab)
      case 8 | 127 => Some(Key.Backspace)
      case value if value >= 1 && value <= 26 =>
        Control.values.find(_.toString.head == 'A' + value - 1).map(Key.Ctrl.apply)
      case 27 => escape()
      case value if value >= 32 && value <= 0xffff && Unicode.isKeyChar(value.toChar) =>
        Some(Key.Text(value.toChar))
      case _ => None

    private enum Sequence:
      case Bare, Csi, Two, Unsupported
      case Tilde(key: Key)

    private def escape(): Option[Key] =
      val reader = terminal.reader()
      // Consume the full CSI parameter sequence, including modifiers we don't map.
      // No input-sized buffer, and no suffix such as "~" left for a prompt to insert.
      @scala.annotation.tailrec
      def decode(sequence: Sequence): Option[Key] = reader.read(30L) match
        case NonBlockingReader.EOF | 4 => Some(Key.Eof)
        case 3 => Some(Key.Interrupt)
        case value if value >= 0x20 && value <= 0x3f =>
          val next = sequence match
            case Sequence.Csi if value == '2' => Sequence.Two
            case Sequence.Two if value == '0' => Sequence.Tilde(Key.F9)
            case Sequence.Bare | Sequence.Csi =>
              value match
                case '1' | '7' => Sequence.Tilde(Key.Home)
                case '4' | '8' => Sequence.Tilde(Key.End)
                case '3' => Sequence.Tilde(Key.Delete)
                case '5' => Sequence.Tilde(Key.PageUp)
                case '6' => Sequence.Tilde(Key.PageDown)
                case _ => Sequence.Unsupported
            case _ => Sequence.Unsupported
          decode(next)
        case value =>
          sequence match
            case Sequence.Tilde(key) if value == '~' => Some(key)
            case Sequence.Bare | Sequence.Csi =>
              value match
                case 'A' => Some(Key.Up)
                case 'B' => Some(Key.Down)
                case 'C' => Some(Key.Right)
                case 'D' => Some(Key.Left)
                case 'Z' => Some(Key.BackTab)
                case 'H' => Some(Key.Home)
                case 'F' => Some(Key.End)
                case _ => None
            case _ => None
      reader.peek(30L) match
        case prefix @ ('[' | 'O') =>
          val _ = reader.read()
          decode(if prefix == '[' then Sequence.Csi else Sequence.Bare)
        case _ => Some(Key.Escape)
    end escape

    private lazy val charset = terminal.encoding()

    private def write(span: TextRun): Unit =
      TerminalStyle.write(span, palette, charset, terminal.writer())

    def draw(damage: Damage): Unit =
      val out = terminal.writer()
      def paint(offset: Rows, line: Option[Line]): Unit =
        out.print(s"\u001b[${offset.count + 1};1H\u001b[2K")
        line.foreach(_.spans.foreach(write))
      damage match
        case Damage.Repaint(frame) =>
          out.print("\u001b[2J")
          frame.lines.zipWithIndex.foreach((line, i) => paint(Rows(i), Some(line)))
        case Damage.Changed(edits) =>
          if edits.isEmpty then return
          edits.foreach(edit => paint(edit.offset, edit.line))
      if out.checkError() then throw new IOException("terminal write failed")
  end Screen
end Tui
