package example

import kyo.{Abort, Clock, Scope, Sync}
import moonrockz.lander.browser.{BrowserRuntime, BrowserToml, SourcePosition}
import moonrockz.lander.config.Value
import moonrockz.lander.logging.*
import scala.scalajs.js
import scala.scalajs.js.annotation.JSExportTopLevel

object Feasibility:
  private def read(path: String) =
    BrowserRuntime.await(js.Dynamic.global.fetch(path).asInstanceOf[js.Promise[js.Dynamic]]).map {
      response =>
        BrowserRuntime.await(response.text().asInstanceOf[js.Promise[String]])
    }

  @JSExportTopLevel("direct")
  def direct(): Unit =
    import kyo.AllowUnsafe.embrace.danger
    val log = new Logger:
      def receive(event: LogEvent) = Sync.defer {
        js.Dynamic.global.console.info(event.message)
        ()
      }
    Sync.Unsafe.evalOrThrow(log.info("direct"))

  @JSExportTopLevel("qualify")
  def qualify() = BrowserRuntime.run {
    val destination = Destination(
      SinkTarget.Console(moonrockz.lander.logging.Stream.Stderr),
      _.event.message,
      (_, line) =>
        Sync.defer {
          js.Dynamic.global.console.info(line)
          ()
        }
    )
    Scope.run {
      for
        text <- read("/types.toml")
        bad <- read("/bad.toml")
        rejected <- Abort.run[Throwable](
          BrowserRuntime.attempt(js.Promise.reject("denied").asInstanceOf[js.Promise[String]])
        )
        controller <- Sync.defer(js.Dynamic.newInstance(js.Dynamic.global.AbortController)())
        stream <- BrowserRuntime.await(
          js.Dynamic.global
            .fetch("/slow", js.Dynamic.literal(signal = controller.signal))
            .asInstanceOf[js.Promise[js.Dynamic]]
        )
        cancelled <- Abort.run[Throwable](BrowserRuntime.attempt {
          val pending = stream.text().asInstanceOf[js.Promise[String]]
          controller.abort()
          pending
        })
        time <- Clock.now
        session <- Session.open(Vector(destination))
        _ <- session.logger.info("queued")
        drained <- session.drain
        closed <- session.close
      yield
        val expected = Map(
          "large" -> Value.Whole(9007199254740993L),
          "min" -> Value.Whole(Long.MinValue),
          "max" -> Value.Whole(Long.MaxValue),
          "a.b" -> Value.Whole(1),
          "a" -> Value.Table(Map("b" -> Value.Whole(2))),
          "profiles" -> Value.Table(Map("active" -> Value.Elements(Vector(Value.Text("metrics")))))
        )
        js.Dynamic.literal(
          exact = BrowserToml.document("/types.toml", text).contains(expected),
          overflow = BrowserToml.document("/large.toml", "x=9223372036854775808").isFailure,
          duplicate = BrowserToml.document("/duplicate.toml", "a=1\na=2").isFailure,
          position = BrowserToml
            .document("/bad.toml", bad)
            .foldOrThrow(_ => false, _.position.contains(SourcePosition(2, 8))),
          rejected = rejected.isFailure,
          cancelled = cancelled.isFailure,
          utc = time.toJava.toString,
          json = LogValue.encode(Vector(1, 2)).json,
          drained = drained.written == 1 && closed.successful
        )
    }
  }
end Feasibility
