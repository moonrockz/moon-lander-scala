package moonrockz.lander.browser

import kyo.{Clock, Instant, Sync, <}
import moonrockz.lander.logging.*
import scala.scalajs.js

object BrowserConsole:
  private def emit(level: Level, payload: String): Unit < Sync = Sync.defer {
    val console = js.Dynamic.global.console
    val method = level match
      case Level.Trace | Level.Debug => "debug"
      case Level.Information => "info"
      case Level.Warning => "warn"
      case Level.Error | Level.Critical => "error"
    val (text, data) = ConsolePayload.split(payload)
    data match
      case None => console.applyDynamic(method)(text)
      case Some(json) => console.applyDynamic(method)(text, js.JSON.parse(json))
    ()
  }

  def logger(
      rules: FilterRules = FilterRules(),
      live: Option[FilterSwitch] = None,
      context: Boolean = false,
      now: () => Instant < Sync = () => Clock.now
  ): Logger =
    val direct = new Logger:
      def receive(event: LogEvent) = now().map { timestamp =>
        emit(event.level, ConsolePayload.render(LogRecord(0, timestamp, event), context))
      }
    live.fold(direct.filtered(rules))(direct.filtered(_))

  def destination(context: Boolean = false): Destination =
    Destination(
      SinkTarget.Custom(
        SinkName.parse("browser-console").getOrElse(sys.error("invalid sink name"))
      ),
      record => ConsolePayload.render(record, context),
      (record, line) => emit(record.event.level, line)
    )
end BrowserConsole
