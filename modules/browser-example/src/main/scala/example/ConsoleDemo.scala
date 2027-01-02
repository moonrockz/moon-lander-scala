package example

import kyo.{Instant, Result, Scope, Sync, <}
import moonrockz.lander.browser.{BrowserConsole, BrowserRuntime}
import moonrockz.lander.core.AbsolutePath
import moonrockz.lander.logging.*
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

object ConsoleDemo:
  /** An error whose text is exactly `text`. */
  final private class Fault(text: String) extends Exception(text):
    override def toString: String = text

  private val all = FilterRules(LevelFilter.AtLeast(Level.Trace))
  private def send(log: Logger): Unit < Sync =
    for
      _ <- log.trace("trace")
      _ <- log.debug("debug")
      _ <- log.info("🌙\u001b\r\n\t{Count}", Arg(2))
      _ <- log.warn("warn")
      _ <- log.receive(
        LogEvent.bind(Level.Error, None, "failure", Seq.empty, Some(Fault("first\nsecond")))
      )
      _ <- log.critical("stop")
      _ <- log
        .withProperty("Count", 1)
        .withProperty("Count", 2)
        .info("{Count} {duplicateProperties} {__proto__}", Arg(3), Arg("user"), Arg(true))
      _ <- log.info(
        "{Box} {Bad} {Items}",
        Arg(LogValue.encode(Map("ok" -> true))),
        Arg(Double.PositiveInfinity),
        Arg(LogValue.encode(Vector(1, 2)))
      )
    yield ()

  @JSExportTopLevel("logDirect")
  def direct(): Int =
    import kyo.AllowUnsafe.embrace.danger
    var reads = 0
    def now(): Instant < Sync = Sync.defer {
      reads += 1
      Instant.Epoch
    }
    Sync.Unsafe.evalOrThrow {
      for
        switch <- FilterSwitch.init(FilterRules())
        logger = BrowserConsole.logger(all, Some(switch), true, () => now())
        _ <- logger.category("app").debug("{hidden}", Arg.later(sys.error("disabled")))
        _ <- switch.set(all)
        _ <- send(logger)
      yield reads
    }
  end direct

  @JSExportTopLevel("logQueued")
  def queued() = BrowserRuntime.run {
    Scope.run {
      for
        session <- Session.open(Vector(BrowserConsole.destination(true)), all)
        _ <- send(session.logger)
        drained <- session.drain
        closed <- session.close
      yield js.Dynamic.literal(written = drained.written.toInt, success = closed.successful)
    }
  }

  private def valid[E, A](result: Result[E, A]): A = result.getOrElse(sys.error("invalid value"))

  private val file = FileSettings(
    SinkName.file(valid(SinkName.parse("app"))),
    valid(LogDirectory.fromAbsolute(valid(AbsolutePath.parse("/logs")))),
    FileSet(valid(Stem.parse("app")))
  )

  /** The texts of one record, a session with no destination, and a session with the destinations of
    * Node.js, which this page asks for by name.
    */
  @JSExportTopLevel("logRendered")
  def rendered() = BrowserRuntime.run {
    val record =
      LogRecord(
        1,
        Instant.Epoch,
        LogEvent.bind(Level.Information, None, "Loaded {Count}", Seq(Arg(3)))
      )
    val settings = valid(LoggingSettings.standard[LogDirectory].withFiles(Vector(file)))
    Scope.run {
      for
        silent <- Session.open(Vector.empty)
        _ <- silent.logger.info("nobody")
        none <- silent.close
        node <- Session.open(NodeLogging.outputs(settings))
        _ <- node.logger.info("nowhere")
        refused <- node.close
      yield js.Dynamic.literal(
        console = Format.console(record),
        text = Format.text(record),
        json = Format.json(record),
        accepted = none.accepted.toInt,
        written = refused.written.toInt,
        faults = js.Array(refused.messages*)
      )
    }
  }
end ConsoleDemo
