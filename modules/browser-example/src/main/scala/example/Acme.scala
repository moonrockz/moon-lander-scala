package example

import moonrockz.lander.browser.BrowserRuntime
import scala.scalajs.js.annotation.JSExportTopLevel

object Acme:
  @JSExportTopLevel("ready")
  def ready() = BrowserRuntime.run("ready")
