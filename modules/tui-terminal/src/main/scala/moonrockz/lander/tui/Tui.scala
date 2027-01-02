package moonrockz.lander.tui

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kyo.*
import moonrockz.lander.tui.app.{
  Action,
  App,
  CellDamage,
  Damage,
  Event,
  Key,
  Osc52,
  Osc52Frame,
  Snapshot,
  TestApp
}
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

/** Positive finite tick cadence (`>= 1.millis`) for `RedrawSchedule.Periodic`. */
opaque type TickInterval = Duration

object TickInterval:
  val default: TickInterval = 100.millis

  def parse(duration: Duration): Option[TickInterval] =
    Option.when(duration >= 1.millis && duration < Duration.Infinity)(duration)

  extension (interval: TickInterval) def duration: Duration = interval

/** Redraw wakeup policy for event-driven interactive sessions (`Tui.runEventDriven`). */
enum RedrawSchedule[+M]:
  case OnDemand
  case Periodic(interval: TickInterval, onTick: M)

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

  /** Event-driven Kyo runtime fueled by a `Channel[M]` and optional `RedrawSchedule`. Wakes
    * immediately on input, messages, `SIGWINCH`, or periodic ticks without idle polling loops,
    * batches message bursts via `TestApp.sendBatch`, and renders cell-level patches with DEC Mode
    * 2026 synchronized output.
    */
  def runEventDriven[S, M](
      app: App[S, M],
      messages: Channel[M],
      output: Output = Output.Auto,
      color: Color = Color.Auto,
      mouse: MouseTracking = MouseTracking.All,
      schedule: RedrawSchedule[M] = RedrawSchedule.OnDemand
  ): S < Async = Sync.defer {
    val mode = policy(output, color, sys.env)
    driveEventDriven(
      app,
      messages,
      mode,
      open(),
      summary => printLines(summary, Palette.Mono),
      mouse,
      schedule
    )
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

  /** True when `output` and the host environment qualify for an interactive terminal session (using
    * the same policy and TTY checks as `Tui.runApp` / `Tui.runEventDriven` without entering raw
    * mode). Callers can use this to avoid acquiring optional native resources on non-interactive
    * runs.
    */
  def canRunInteractive(
      output: Output = Output.Auto,
      color: Color = Color.Auto,
      env: Map[String, String] = sys.env
  ): Boolean =
    policy(output, color, env) match
      case Mode.Interactive(_) =>
        try
          if !classOf[CLibrary].getModule.isNativeAccessEnabled then false
          else
            val provider = TerminalProvider.load("jni")
            SystemStream.values().forall(provider.isSystemStream) &&
            CLibrary.getTerminalWidth(2) > 1
        catch case NonFatal(_) | _: LinkageError => false
      case _ => false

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

  private[tui] enum ResizeSignal:
    case Idle, Pending

  /** Single-owner lifecycle for the optional periodic tick fiber so no live fiber handle is ever
    * removed from `tickRunner` before its interruption completes.
    */
  private[tui] enum TickRunner:
    case Disarmed
    case Armed(fiber: Fiber[Unit, Any])
    case Disarming(fiber: Fiber[Unit, Any])
    case Closed

  /** Single-owner lifecycle for blocking terminal input reads so teardown interrupts an active read
    * and stops bracketed-paste loops before `Screen.close()` runs.
    */
  private[tui] enum InputState:
    case Idle
    case Reading(thread: Thread)
    case Stopping

  private[tui] enum Wake[+M]:
    case Input(events: Vector[Event[Nothing]])
    case Msg(value: M)
    case Resize
    case Tick(value: M)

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

  private val maxBurstPerFrame: Int = 256
  private val wakeCapacity: Int = 1024

  private[tui] def driveEventDriven[S, M](
      app: App[S, M],
      messages: Channel[M],
      mode: Mode,
      acquire: => Option[Device],
      printSummary: View => Unit,
      mouse: MouseTracking = MouseTracking.All,
      schedule: RedrawSchedule[M] = RedrawSchedule.OnDemand
  ): S < Async =
    def finish(state: S): S < Sync = Sync.defer {
      if mode != Mode.Silent then printSummary(app.summary(state))
      state
    }

    def batch(state: S): S < Async = Async.defer {
      if app.finished(state) then finish(state)
      else
        Abort.run[Closed](messages.take).flatMap {
          case Result.Success(message) =>
            app.update(state, message) match
              case Action.Continue(next) => batch(next)
              case Action.Focus(next, _) => batch(next)
              case Action.Copy(next, _, _) => batch(next)
              case Action.Exit(end) => finish(end)
          case Result.Failure(_) => finish(state)
          case Result.Panic(ex) => Abort.panic(ex)
        }
    }

    def flushCopies(screen: Screen, runtime: TestApp[S, M]): TestApp[S, M] =
      val (flushed, writes) = runtime.drainCopies
      writes.foreach(w => screen.writeOsc52(Osc52.encodeCopy(w)))
      flushed

    def forwardMessages(wake: Channel[Wake[M]]): Unit < Async =
      Abort.run[Closed](messages.take).flatMap {
        case Result.Success(m) =>
          Abort.run[Closed](wake.put(Wake.Msg(m))).flatMap {
            case Result.Success(_) => forwardMessages(wake)
            case Result.Failure(_) => Kyo.unit
            case Result.Panic(ex) => Abort.panic(ex)
          }
        case Result.Failure(_) => Kyo.unit
        case Result.Panic(ex) => Abort.panic(ex)
      }

    def forwardInput(screen: Screen, wake: Channel[Wake[M]]): Unit < Async =
      Async.defer {
        Sync
          .defer {
            if screen.isInputStopping then Left(())
            else
              try Right(screen.waitBatch(ReadWait.Idle))
              catch
                case _: java.io.InterruptedIOException | _: InterruptedException => Left(())
                case NonFatal(_) => Right(Vector(Event.Press(Key.Eof)))
          }
          .flatMap {
            case Left(()) => Kyo.unit
            case Right(_) if screen.isInputStopping => Kyo.unit
            case Right(events) if events.isEmpty => forwardInput(screen, wake)
            case Right(events) =>
              val reachedEof = events.contains(Event.Press(Key.Eof))
              Abort.run[Closed](wake.put(Wake.Input(events))).flatMap {
                case Result.Success(_) =>
                  if reachedEof || screen.isInputStopping then Kyo.unit
                  else forwardInput(screen, wake)
                case Result.Failure(_) => Kyo.unit
                case Result.Panic(ex) => Abort.panic(ex)
              }
          }
      }

    def runTick(interval: TickInterval, onTick: M, wake: Channel[Wake[M]]): Unit < Async =
      Async.sleep(interval.duration).andThen {
        Abort.run[Closed](wake.offer(Wake.Tick(onTick))).flatMap {
          case Result.Success(_) => runTick(interval, onTick, wake)
          case Result.Failure(_) => Kyo.unit
          case Result.Panic(ex) => Abort.panic(ex)
        }
      }

    def syncTick(
        tickRunner: AtomicReference[TickRunner],
        wake: Channel[Wake[M]],
        state: S
    ): Unit < Async = schedule match
      case RedrawSchedule.OnDemand => Kyo.unit
      case RedrawSchedule.Periodic(interval, onTick) =>
        val shouldRun = !app.finished(state)
        if shouldRun then
          Sync.defer(tickRunner.get()).flatMap {
            case TickRunner.Disarmed =>
              Async.uninterruptible {
                Fiber.initUnscoped(runTick(interval, onTick, wake)).flatMap { f =>
                  Sync
                    .defer(tickRunner.compareAndSet(TickRunner.Disarmed, TickRunner.Armed(f)))
                    .flatMap {
                      case true => Kyo.unit
                      case false => f.interruptAwait.unit
                    }
                }
              }
            case _ => Kyo.unit
          }
        else
          Async.uninterruptible {
            Sync
              .defer {
                tickRunner.get() match
                  case armed @ TickRunner.Armed(f) =>
                    val disarming = TickRunner.Disarming(f)
                    if tickRunner.compareAndSet(armed, disarming) then Some((f, disarming))
                    else None
                  case _ => None
              }
              .flatMap {
                case Some((f, disarming)) =>
                  f.interruptAwait.unit.andThen(
                    Sync.defer {
                      val _ = tickRunner.compareAndSet(disarming, TickRunner.Disarmed)
                    }
                  )
                case None => Kyo.unit
              }
          }
        end if

    def drainBurst(
        wake: Channel[Wake[M]],
        first: Wake[M]
    ): Vector[Wake[M]] < Sync =
      def pull(acc: Vector[Wake[M]], remaining: Int): Vector[Wake[M]] < Sync =
        if remaining <= 0 then acc
        else
          Abort.run[Closed](wake.poll).flatMap {
            case Result.Success(Present(item)) => pull(acc :+ item, remaining - 1)
            case _ => acc
          }
      pull(Vector(first), maxBurstPerFrame - 1)

    def applyBurst(
        screen: Screen,
        resizeSignal: AtomicReference[ResizeSignal],
        initial: TestApp[S, M],
        burst: Vector[Wake[M]]
    ): TestApp[S, M] =
      var acc = initial
      val pendingMsgs = Vector.newBuilder[M]
      var pendingCount = 0

      def flushPending(): Unit =
        if pendingCount > 0 && !acc.stopped then
          acc = acc.sendBatch(pendingMsgs.result())
          pendingMsgs.clear()
          pendingCount = 0

      var i = 0
      while i < burst.size && !acc.stopped do
        burst(i) match
          case Wake.Msg(m) =>
            pendingMsgs += m
            pendingCount += 1
          case Wake.Tick(m) =>
            flushPending()
            if !acc.stopped && !app.finished(acc.state) then
              pendingMsgs += m
              pendingCount += 1
          case Wake.Resize =>
            flushPending()
            if !acc.stopped then
              resizeSignal.set(ResizeSignal.Idle)
              acc = acc.resize(screen.size)
          case Wake.Input(events) =>
            flushPending()
            var j = 0
            while j < events.size && !acc.stopped do
              acc = acc.step(events(j))
              j += 1
        end match
        i += 1
      end while
      flushPending()
      if !acc.stopped && resizeSignal.getAndSet(ResizeSignal.Idle) == ResizeSignal.Pending then
        acc = acc.resize(screen.size)
      flushCopies(screen, acc)
    end applyBurst

    def runLoop(
        screen: Screen,
        wake: Channel[Wake[M]],
        resizeSignal: AtomicReference[ResizeSignal],
        tickRunner: AtomicReference[TickRunner]
    ): S < Async =
      def step(
          runtime: TestApp[S, M],
          last: Option[Snapshot]
      ): S < Async =
        syncTick(tickRunner, wake, runtime.state).andThen {
          Abort.run[Closed](wake.take).flatMap {
            case Result.Failure(_) => Sync.defer(runtime.state)
            case Result.Panic(ex) => Abort.panic(ex)
            case Result.Success(first) =>
              drainBurst(wake, first).flatMap { burst =>
                val next = applyBurst(screen, resizeSignal, runtime, burst)
                if next.stopped then Sync.defer(next.state)
                else
                  Sync
                    .defer(screen.drawCells(next.snapshot.diffCells(last)))
                    .andThen(
                      step(next, Some(next.snapshot))
                    )
              }
          }
        }

      Sync
        .defer {
          val init = flushCopies(screen, TestApp(app, screen.size))
          screen.drawCells(init.snapshot.diffCells(None))
          init
        }
        .flatMap { init =>
          if init.stopped then Sync.defer(init.state)
          else step(init, Some(init.snapshot))
        }
    end runLoop

    def stopFiberAsync(fiber: Fiber[Unit, Any]): Unit < Async =
      fiber.interruptAwait.unit

    def stopFiberSync(fiber: Fiber[Unit, Any]): Unit < Sync =
      fiber.done.flatMap {
        case true => Kyo.unit
        case false => fiber.interrupt.andThen(fiber.block(2.seconds).unit)
      }

    def stopTickAsync(ref: AtomicReference[TickRunner]): Unit < Async =
      Async.uninterruptible {
        Sync.defer(ref.getAndSet(TickRunner.Closed)).flatMap {
          case TickRunner.Armed(f) => stopFiberAsync(f)
          case TickRunner.Disarming(f) => stopFiberAsync(f)
          case _ => Kyo.unit
        }
      }

    mode match
      case Mode.Silent | Mode.Plain => batch(app.initial)
      case Mode.Interactive(palette) =>
        // Acquire and release synchronously on the owning fiber in strict LIFO order so
        // fibers stop, WINCH restores, and screen.close() finishes before interruptAwait returns.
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
          case None => batch(app.initial)
          case Some(screen) =>
            val resizeSignal = new AtomicReference[ResizeSignal](ResizeSignal.Idle)
            val tickRunner = new AtomicReference[TickRunner](TickRunner.Disarmed)
            Sync.acquireReleaseWith(Channel.initUnscoped[Wake[M]](wakeCapacity))(_.closeDiscard) {
              wake =>
                Sync.acquireReleaseWith(
                  Sync.defer {
                    import kyo.AllowUnsafe.embrace.danger
                    screen.handleWinch { () =>
                      if resizeSignal.compareAndSet(ResizeSignal.Idle, ResizeSignal.Pending) then
                        val _ = wake.unsafe.offer(Wake.Resize)
                    }
                  }
                )(prev => Sync.defer(screen.restoreWinch(prev))) { _ =>
                  Sync.acquireReleaseWith(Sync.defer(tickRunner)) { ref =>
                    Sync.defer(ref.getAndSet(TickRunner.Closed)).flatMap {
                      case TickRunner.Armed(f) => stopFiberSync(f)
                      case TickRunner.Disarming(f) => stopFiberSync(f)
                      case _ => Kyo.unit
                    }
                  } { _ =>
                    Sync.acquireReleaseWith(Fiber.initUnscoped(forwardMessages(wake)))(
                      stopFiberSync
                    ) { msgFiber =>
                      Sync.acquireReleaseWith(Fiber.initUnscoped(forwardInput(screen, wake))) {
                        inputFiber =>
                          Sync.defer(screen.stopInput()).andThen(stopFiberSync(inputFiber))
                      } { inputFiber =>
                        runLoop(screen, wake, resizeSignal, tickRunner).flatMap { end =>
                          // Non-blocking async stop on normal exit so sync finalizers see done == true
                          Sync
                            .defer(screen.stopInput())
                            .andThen(stopFiberAsync(inputFiber))
                            .andThen(stopFiberAsync(msgFiber))
                            .andThen(stopTickAsync(tickRunner))
                            .map(_ => end)
                        }
                      }
                    }
                  }
                }
            }
        }
    end match
  end driveEventDriven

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

    def charSource(
        reader: NonBlockingReader,
        inputState: AtomicReference[InputState] = new AtomicReference(InputState.Idle)
    ): CharSource = new CharSource:
      private def guarded(op: => Int): Read =
        val reading = InputState.Reading(Thread.currentThread())
        if !inputState.compareAndSet(InputState.Idle, reading) then Read.Eof
        else
          try decodeRead(op)
          catch
            case _: java.io.InterruptedIOException | _: InterruptedException =>
              val _ = Thread.interrupted()
              Read.Eof
          finally
            val _ = inputState.compareAndSet(reading, InputState.Idle)
            // Clear any late interrupt delivered right as op returned so worker threads stay clean.
            if inputState.get() == InputState.Stopping then
              val _ = Thread.interrupted()

      def read(wait: ReadWait): Read = guarded(reader.read(wait.millis))
      def peek(wait: ReadWait): Read = guarded(reader.peek(wait.millis))

    def enableSequences(mouse: MouseTracking): EnableModes = EnableModes.forMouse(mouse)
    def disableSequences(mouse: MouseTracking): DisableModes = DisableModes.forMouse(mouse)
  end Screen

  final private[tui] class Screen(device: Device, palette: Palette, mouse: MouseTracking):
    private val terminal = device.terminal
    private val inputState = new AtomicReference[InputState](InputState.Idle)
    private val source = Screen.charSource(terminal.reader(), inputState)
    private val decoder = new TerminalInput.Decoder(source)
    private var lifecycle: ScreenState = ScreenState.Acquired

    def state: ScreenState = lifecycle
    def isInputStopping: Boolean = inputState.get() == InputState.Stopping

    /** Signal any in-flight or future input read to abort immediately before `close()` runs. */
    def stopInput(): Unit =
      inputState.getAndSet(InputState.Stopping) match
        case InputState.Reading(thread) => thread.interrupt()
        case _ => ()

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
    def waitBatch(firstWait: ReadWait): Vector[Event[Nothing]] = decoder.decodeBatch(firstWait)
    def hasBufferedInput: Boolean =
      decoder.isDrainingPaste || source.peek(ReadWait.Poll).isInstanceOf[Read.CodeUnit]

    def handleWinch(onResize: () => Unit): Terminal.SignalHandler =
      val handler: Terminal.SignalHandler = _ => onResize()
      Option(terminal.handle(Terminal.Signal.WINCH, handler))
        .getOrElse(Terminal.SignalHandler.SIG_DFL)

    def restoreWinch(previous: Terminal.SignalHandler): Unit =
      val _ = terminal.handle(Terminal.Signal.WINCH, previous)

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

    /** Paint cell-granularity damage with normalized SGR coalescing, BCE-safe `\u001b[0m\u001b[K`
      * tail erasure, and DEC Mode 2026 synchronized output on `Repaint` and multi-patch updates.
      */
    def drawCells(damage: CellDamage): Unit =
      val out = terminal.writer()
      damage match
        case CellDamage.Repaint(frame) =>
          out.print("\u001b[?2026h\u001b[2J")
          var i = 0
          while i < frame.lines.size do
            out.print(s"\u001b[${i + 1};1H\u001b[2K")
            TerminalStyle.writeSequence(frame.lines(i).spans, palette, charset, out)
            i += 1
          out.print("\u001b[?2026l")
          terminal.flush()
        case CellDamage.Patches(patches) =>
          if patches.isEmpty then return
          val sync = patches.size > 1
          if sync then out.print("\u001b[?2026h")
          var i = 0
          while i < patches.size do
            val p = patches(i)
            out.print(s"\u001b[${p.row.count + 1};${p.column.count + 1}H")
            TerminalStyle.writeSequence(p.spans, palette, charset, out, p.tail)
            i += 1
          if sync then out.print("\u001b[?2026l")
          terminal.flush()
      end match
      if out.checkError() then throw new IOException("terminal write failed")
    end drawCells
  end Screen
end Tui
