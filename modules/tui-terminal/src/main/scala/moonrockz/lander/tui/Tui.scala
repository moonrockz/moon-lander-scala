package moonrockz.lander.tui

import java.io.IOException
import kyo.*
import moonrockz.lander.tui.app.{Action, App, Damage, Event, Osc52, Osc52Frame, Snapshot, TestApp}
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

/** SGR 1006 pointer tracking policy for interactive JVM terminal sessions. */
enum MouseTracking:
  case Off, Buttons, All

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
    runApp(ProgressView.application(initial, view), output, color, MouseTracking.Off)(
      poll.map(_.map(ProgressEvent.Report.apply))
    )

  /** Background messages and terminal input share one owner. The poll effect must return promptly.
    */
  def runApp[S, M](
      app: App[S, M],
      output: Output = Output.Auto,
      color: Color = Color.Auto,
      mouse: MouseTracking = MouseTracking.All
  )(
      poll: => Option[M] < Async
  ): S < Async = Sync.defer {
    val mode = policy(output, color, sys.env)
    drive(app, mode, open(), summary => printLines(summary, Palette.Mono), mouse)(poll)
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

  /** Single-owner lifecycle of acquired terminal modes so close restores only enabled modes. */
  private[tui] enum ScreenState:
    case Acquired
    case Entered(mouse: MouseTracking)
    case Closed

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
    drive(ProgressView.application(initial, view), mode, acquire, printSummary, MouseTracking.Off)(
      poll.map(_.map(ProgressEvent.Report.apply))
    )

  private[tui] def drive[S, M](
      app: App[S, M],
      mode: Mode,
      acquire: => Option[Device],
      printSummary: View => Unit,
      mouse: MouseTracking = MouseTracking.Off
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
              case Action.Copy(next, _, _) => batch(next)
              case Action.Exit(end) => finish(end)
        }
    }

    def flushCopies[A, B](screen: Screen, runtime: TestApp[A, B]): TestApp[A, B] =
      val (flushed, writes) = runtime.drainCopies
      writes.foreach(w => screen.writeOsc52(Osc52.encodeCopy(w)))
      flushed

    def loop(screen: Screen, runtime: TestApp[S, M], last: Option[Snapshot]): S < Async =
      Async.defer {
        val current = runtime.resize(screen.size)
        screen.draw(current.snapshot.diff(last))
        val events = screen.readBatch()
        val stepped =
          events.foldLeft(current)((acc, ev) => if acc.stopped then acc else acc.step(ev))
        val afterEvents = flushCopies(screen, stepped)
        if afterEvents.stopped then afterEvents.state
        else
          val advance: TestApp[S, M] < Async =
            if app.finished(afterEvents.state) then afterEvents
            else poll.map(_.fold(afterEvents)(afterEvents.send))
          advance.map { next =>
            val afterPoll = flushCopies(screen, next)
            if afterPoll.stopped then afterPoll.state
            else if screen.hasBufferedInput then loop(screen, afterPoll, Some(current.snapshot))
            else Async.sleep(40.millis).andThen(loop(screen, afterPoll, Some(current.snapshot)))
          }
      }

    mode match
      case Mode.Silent | Mode.Plain => batch(app.initial)
      case Mode.Interactive(palette) =>
        // Enter modes inside acquire and release synchronously on the owning fiber so partial
        // entry never emits disable sequences for unentered modes and interruptAwait sees cleanup.
        Sync.acquireReleaseWith(
          Sync.defer(
            acquire.map { dev =>
              val screen = new Screen(dev, palette, mouse)
              try
                screen.enter()
                screen
              catch
                case NonFatal(e) =>
                  try screen.close()
                  catch case NonFatal(suppressed) => e.addSuppressed(suppressed)
                  throw e
            }
          )
        )(screen => Sync.defer(screen.foreach(_.close()))) {
          case Some(screen) => loop(screen, TestApp(app, screen.size), None)
          case None => batch(app.initial)
        }
    end match
  end drive

  private[tui] object Screen:
    private[tui] object ModeFrames:
      opaque type EnableModes = String
      object EnableModes:
        def forMouse(mouse: MouseTracking): EnableModes =
          val mouseSeq = mouse match
            case MouseTracking.Off => ""
            case MouseTracking.Buttons => "\u001b[?1000h\u001b[?1002h\u001b[?1006h"
            case MouseTracking.All => "\u001b[?1000h\u001b[?1002h\u001b[?1003h\u001b[?1006h"
          "\u001b[?1049h\u001b[?2004h" + mouseSeq
        extension (modes: EnableModes) def raw: String = modes

      opaque type DisableModes = String
      object DisableModes:
        def forMouse(mouse: MouseTracking): DisableModes =
          val mouseSeq = mouse match
            case MouseTracking.Off => ""
            case MouseTracking.Buttons => "\u001b[?1006l\u001b[?1002l\u001b[?1000l"
            case MouseTracking.All => "\u001b[?1006l\u001b[?1003l\u001b[?1002l\u001b[?1000l"
          mouseSeq + "\u001b[?2004l\u001b[?1049l"
        extension (modes: DisableModes) def raw: String = modes
    end ModeFrames

    export ModeFrames.{EnableModes, DisableModes}

    private def decodeRead(code: Int): Read = code match
      case NonBlockingReader.EOF => Read.Eof
      case NonBlockingReader.READ_EXPIRED => Read.Expired
      case value if value >= 0 && value <= 0xffff => Read.CodeUnit(value.toChar)
      case _ => Read.Expired

    def charSource(reader: NonBlockingReader): CharSource = new CharSource:
      def read(wait: ReadWait): Read = decodeRead(reader.read(wait.millis))
      def peek(wait: ReadWait): Read = decodeRead(reader.peek(wait.millis))

    def enableSequences(mouse: MouseTracking): EnableModes = EnableModes.forMouse(mouse)
    def disableSequences(mouse: MouseTracking): DisableModes = DisableModes.forMouse(mouse)
  end Screen

  final private[tui] class Screen(device: Device, palette: Palette, mouse: MouseTracking):
    private val terminal = device.terminal
    private val source = Screen.charSource(terminal.reader())
    private val decoder = new TerminalInput.Decoder(source)
    private var lifecycle: ScreenState = ScreenState.Acquired

    def state: ScreenState = lifecycle

    def enter(): Unit = lifecycle match
      case ScreenState.Acquired =>
        val _ = terminal.enterRawMode()
        val raw = terminal.getAttributes
        raw.setLocalFlag(Attributes.LocalFlag.ISIG, false)
        terminal.setAttributes(raw)
        terminal.writer().print(Screen.enableSequences(mouse).raw)
        terminal.flush()
        lifecycle = ScreenState.Entered(mouse)
      case _ => ()

    def close(): Unit = lifecycle match
      case ScreenState.Closed => ()
      case ScreenState.Acquired =>
        lifecycle = ScreenState.Closed
        device.close()
      case ScreenState.Entered(activeMouse) =>
        lifecycle = ScreenState.Closed
        try
          terminal.writer().print(Screen.disableSequences(activeMouse).raw)
          terminal.flush()
        finally device.close()

    def size: Viewport =
      val current = terminal.getSize
      // Leave the last column unused to prevent auto-wrap on the bottom row.
      Viewport(Columns(current.getColumns.max(1) - 1), Rows(current.getRows))

    def readBatch(): Vector[Event[Nothing]] = decoder.decodeBatch()
    def hasBufferedInput: Boolean =
      decoder.isDrainingPaste || source.peek(ReadWait.Poll).isInstanceOf[Read.CodeUnit]

    private lazy val charset = terminal.encoding()

    private def write(span: TextRun): Unit =
      TerminalStyle.write(span, palette, charset, terminal.writer())

    def writeOsc52(frame: Osc52Frame): Unit = lifecycle match
      case ScreenState.Entered(_) =>
        val out = terminal.writer()
        out.print(frame.raw)
        terminal.flush()
        if out.checkError() then throw new IOException("clipboard write failed")
      case _ => ()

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
